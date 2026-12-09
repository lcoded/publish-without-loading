package fanout.adapter.loadservice;

import fanout.application.WorkerConfig;
import fanout.application.port.EngagementLoader;
import fanout.application.port.LoadResult;
import fanout.application.port.LoadServiceAccess;
import fanout.application.port.Metric;
import fanout.application.port.WorkerMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The load service behind its protections: a limit on calls at the same time, a circuit
 * breaker and a call timeout. Every result is reported to the limiter and the breaker.
 */
public final class GuardedLoadService implements LoadServiceAccess {

    private static final Logger LOG = System.getLogger(GuardedLoadService.class.getName());

    private final EngagementLoader loadService;
    private final ConcurrencyLimiter limiter;
    private final CircuitBreaker breaker;
    private final WorkerConfig config;
    private final WorkerMetrics metrics;
    private final AtomicInteger permittedCallsInFlight = new AtomicInteger();

    /** Calls that timed out and whose slot is still to be released. */
    private final AtomicInteger slotsToHold = new AtomicInteger();

    public GuardedLoadService(EngagementLoader loadService, ConcurrencyLimiter limiter, CircuitBreaker breaker,
                              WorkerConfig config, WorkerMetrics metrics) {
        this.loadService = loadService;
        this.limiter = limiter;
        this.breaker = breaker;
        this.config = config;
        this.metrics = metrics;
    }

    /** Half open: one probe call at a time, so wait while a call is on its way. */
    @Override
    public boolean isAvailable() {
        return switch (breaker.getState()) {
            case CLOSED, DISABLED, METRICS_ONLY -> true;
            case HALF_OPEN -> permittedCallsInFlight.get() == 0;
            case OPEN, FORCED_OPEN -> false;
        };
    }

    @Override
    public boolean reserveCall(Duration maxWait) throws InterruptedException {
        return limiter.acquireSlot(maxWait);
    }

    /**
     * After a timeout the service may still be working on the call, so one slot is kept
     * for a while for each call that timed out.
     */
    @Override
    public void releaseCall() {
        boolean aCallTimedOut = slotsToHold.getAndUpdate(waiting -> Math.max(0, waiting - 1)) > 0;
        if (aCallTimedOut) {
            releaseSlotAfter(config.slotHoldAfterTimeout());
        } else {
            limiter.releaseSlot();
        }
    }

    private void releaseSlotAfter(Duration hold) {
        metrics.increment(Metric.SLOTS_HELD_AFTER_TIMEOUT);
        Thread.ofVirtual().name("slot-hold").start(() -> {
            try {
                Thread.sleep(hold);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                limiter.releaseSlot();
            }
        });
    }

    @Override
    public LoadResult loadEngagement(String engagementId) throws InterruptedException {
        if (!breaker.tryAcquirePermission()) {
            return LoadResult.unavailable(getOpenWait());
        }
        permittedCallsInFlight.incrementAndGet();
        try {
            return callAndReport(engagementId);
        } finally {
            permittedCallsInFlight.decrementAndGet();
        }
    }

    private LoadResult callAndReport(String engagementId) throws InterruptedException {
        metrics.increment(Metric.LOADS_STARTED);
        long startedAt = System.nanoTime();
        LoadResult result;
        try {
            result = callWithTimeout(engagementId);
        } catch (InterruptedException e) {
            breaker.releasePermission();
            throw e;
        }
        long tookNanos = System.nanoTime() - startedAt;

        breaker.onResult(tookNanos, TimeUnit.NANOSECONDS, result);
        reportToLimiter(result, Duration.ofNanos(tookNanos));
        return result;
    }

    /** How long the breaker stays open: what a refused task is told to wait. */
    private Duration getOpenWait() {
        long millis = breaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1);
        return Duration.ofMillis(millis);
    }

    /** For the limiter: are we pushing the service too hard? */
    private void reportToLimiter(LoadResult result, Duration took) {
        switch (result) {
            case LoadResult.Loaded ok -> {
                boolean slow = took.compareTo(config.slowCallThreshold()) > 0;
                if (slow) {
                    limiter.recordOverload();
                } else {
                    limiter.recordHealthyCall();
                }
            }
            case LoadResult.Throttled throttled -> {
                metrics.increment(Metric.THROTTLED);
                limiter.recordOverload();
            }
            case LoadResult.TimedOut timedOut -> {
                metrics.increment(Metric.TIMEOUTS);
                limiter.recordOverload();
                if (config.slotHoldAfterTimeout().isPositive()) {
                    slotsToHold.incrementAndGet();
                }
            }
            // Errors say the service is broken, not that we are sending too much.
            case LoadResult.TransientFailure failure -> { }
            case LoadResult.PermanentFailure failure -> { }
            case LoadResult.Unavailable unavailable -> { }
        }
    }

    /** The call runs on its own virtual thread, so the wait can end before the call does. */
    private LoadResult callWithTimeout(String engagementId) throws InterruptedException {
        var call = new FutureTask<>(() -> loadService.loadEngagement(engagementId));
        Thread.ofVirtual().name("load-" + engagementId).start(call);
        try {
            return call.get(config.callTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            return LoadResult.timedOut(config.callTimeout());
        } catch (InterruptedException e) {
            call.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof InterruptedException) {
                throw new InterruptedException("load interrupted");
            }
            // An unexpected error is treated as a failure that may pass.
            LOG.log(Level.WARNING, () -> "unexpected error loading engagement " + engagementId, e.getCause());
            return LoadResult.transientFailure("unexpected: " + e.getCause());
        }
    }
}
