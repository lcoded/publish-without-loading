package fanout.application;

import fanout.application.RetryPolicy.Decision;
import fanout.application.port.Delivery;
import fanout.application.port.EngagementIndex;
import fanout.application.port.EngagementLoader;
import fanout.application.port.LoadResult;
import fanout.application.port.Metric;
import fanout.application.port.Settlement;
import fanout.application.port.WorkerMetrics;
import fanout.domain.IndexEntry;
import fanout.domain.Task;
import fanout.domain.TemplateState;
import fanout.domain.WriteResult;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads the engagement and writes its template version to the index.
 * <ul>
 *   <li>An engagement that is already indexed is not loaded again.</li>
 *   <li>A result that arrives late never replaces a newer one.</li>
 *   <li>A failed attempt is counted only when the load itself failed, never when the
 *       service was throttling or down.</li>
 * </ul>
 */
public final class IndexEngagementService implements IndexEngagementUseCase {

    private static final Logger LOG = System.getLogger(IndexEngagementService.class.getName());

    private final EngagementIndex index;
    private final EngagementLoader loader;
    private final RetryPolicy retryPolicy;
    private final WorkerConfig config;
    private final WorkerMetrics metrics;

    /** Engagements this worker is loading right now. */
    private final Set<String> beingLoaded = ConcurrentHashMap.newKeySet();

    public IndexEngagementService(EngagementIndex index, EngagementLoader loader, RetryPolicy retryPolicy,
                                  WorkerConfig config, WorkerMetrics metrics) {
        this.index = index;
        this.loader = loader;
        this.retryPolicy = retryPolicy;
        this.config = config;
        this.metrics = metrics;
    }

    @Override
    public Settlement indexEngagement(Delivery delivery) throws InterruptedException {
        String engagementId = delivery.task().engagementId();

        boolean anotherTaskIsLoadingIt = !beingLoaded.add(engagementId);
        if (anotherTaskIsLoadingIt) {
            metrics.increment(Metric.POSTPONED_ALREADY_LOADING);
            return Settlement.postponed(config.alreadyLoadingDelay());
        }
        try {
            return loadAndIndex(delivery);
        } finally {
            beingLoaded.remove(engagementId);
        }
    }

    private Settlement loadAndIndex(Delivery delivery) throws InterruptedException {
        Task task = delivery.task();
        if (isAlreadyIndexed(task)) {
            metrics.increment(Metric.SKIPPED_ALREADY_INDEXED);
            return Settlement.done();
        }
        LoadResult result = loader.loadEngagement(task.engagementId());
        return decideSettlement(result, delivery);
    }

    private boolean isAlreadyIndexed(Task task) {
        boolean mayUseTheIndex = !task.lane().shouldReloadIndexedEngagements();
        return mayUseTheIndex && index.findByEngagementId(task.engagementId()).isPresent();
    }

    private Settlement decideSettlement(LoadResult result, Delivery delivery) {
        return switch (result) {
            case LoadResult.Loaded loaded ->
                    writeToIndex(delivery, loaded.template());

            case LoadResult.Unavailable serviceDown -> {
                metrics.increment(Metric.POSTPONED_SERVICE_UNAVAILABLE);
                yield Settlement.postponed(serviceDown.retryAfter());
            }
            case LoadResult.Throttled throttled ->
                    Settlement.postponed(computeWaitAfterThrottling(delivery, throttled));

            case LoadResult.TransientFailure failure ->
                    retryOrDeadLetter(delivery, "transient: " + failure.reason());

            case LoadResult.TimedOut timedOut ->
                    retryOrDeadLetter(delivery, "timeout after " + timedOut.waited());

            case LoadResult.PermanentFailure failure ->
                    deadLetter(delivery, "permanent: " + failure.reason());
        };
    }

    private Settlement writeToIndex(Delivery delivery, TemplateState loaded) {
        Task task = delivery.task();
        var entry = new IndexEntry(task.engagementId(), task.firmId(), loaded);

        try {
            return countWrite(index.putIfNewer(entry));
        } catch (RuntimeException error) {
            return retryAfterIndexFailure(delivery, error);
        }
    }

    private Settlement retryAfterIndexFailure(Delivery delivery, RuntimeException error) {
        LOG.log(Level.WARNING, () -> "index write failed: " + delivery.task(), error);
        return retryOrDeadLetter(delivery, "index write failed: " + error.getMessage());
    }

    private Settlement countWrite(WriteResult written) {
        getMetricFor(written).ifPresent(metrics::increment);
        metrics.increment(Metric.LOADS_SUCCEEDED);
        return Settlement.done();
    }

    private static Optional<Metric> getMetricFor(WriteResult written) {
        return switch (written) {
            case STALE_IGNORED -> Optional.of(Metric.STALE_RESULTS_IGNORED);
            case DRIFT_CORRECTED -> Optional.of(Metric.DRIFT_CORRECTED);
            case WRITTEN, UNCHANGED -> Optional.empty();
        };
    }

    /** The service may say how long to wait. If it does not, wait as after a failure. */
    private Duration computeWaitAfterThrottling(Delivery delivery, LoadResult.Throttled throttled) {
        return throttled.retryAfter()
                .orElseGet(() -> retryPolicy.computeWaitAfter(delivery.failedAttempts() + 1));
    }

    private Settlement retryOrDeadLetter(Delivery delivery, String reason) {
        return switch (retryPolicy.decideAfterFailure(delivery.failedAttempts())) {
            case Decision.RetryAfter retry -> {
                metrics.increment(Metric.RETRIES_SCHEDULED);
                LOG.log(Level.WARNING, "retry scheduled: {0} failedAttempts={1} retryIn={2} reason={3}",
                        delivery.task(), delivery.failedAttempts() + 1, retry.delay(), reason);
                yield Settlement.failed(retry.delay());
            }
            case Decision.GiveUp tooMany -> deadLetter(delivery, reason + " (after " + tooMany.attempts() + " attempts)");
        };
    }

    private Settlement deadLetter(Delivery delivery, String reason) {
        metrics.increment(Metric.DEAD_LETTERED);
        LOG.log(Level.ERROR, "dead-lettered: {0} reason={1}", delivery.task(), reason);
        return Settlement.deadLettered(reason);
    }
}
