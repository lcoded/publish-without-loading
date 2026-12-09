package fanout.adapter.metrics;

import fanout.adapter.loadservice.ConcurrencyLimiter;
import fanout.application.port.Metric;
import fanout.application.port.WorkerMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Arrays;
import java.util.Map;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toUnmodifiableMap;

/**
 * One Micrometer counter per {@link Metric}, and gauges for the state of the load service
 * protections. The registry decides where they go (CloudWatch in production).
 */
public final class MicrometerWorkerMetrics implements WorkerMetrics {

    public static final String LIMIT = "fanout.limiter.limit";
    public static final String SLOTS_TAKEN = "fanout.limiter.slots.taken";
    public static final String BREAKER_OPEN = "fanout.breaker.open";

    private final MeterRegistry registry;
    private final Map<Metric, Counter> counters;

    public MicrometerWorkerMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.counters = Arrays.stream(Metric.values())
                .collect(toUnmodifiableMap(identity(), metric -> registry.counter(getMeterName(metric))));
    }

    @Override
    public void increment(Metric metric) {
        counters.get(metric).increment();
    }

    /** Counters say how often; these say what it is now: the limit, the calls in flight, the breaker. */
    public void registerLoadServiceGauges(ConcurrencyLimiter limiter, CircuitBreaker breaker) {
        Gauge.builder(LIMIT, limiter, ConcurrencyLimiter::getLimit).register(registry);
        Gauge.builder(SLOTS_TAKEN, limiter, ConcurrencyLimiter::getSlotsTaken).register(registry);
        Gauge.builder(BREAKER_OPEN, breaker, MicrometerWorkerMetrics::getOneIfOpen).register(registry);
    }

    private static int getOneIfOpen(CircuitBreaker breaker) {
        State state = breaker.getState();
        return state == State.OPEN || state == State.FORCED_OPEN ? 1 : 0;
    }

    /** LOADS_STARTED -> fanout.loads.started */
    public static String getMeterName(Metric metric) {
        return "fanout." + metric.name().toLowerCase().replace('_', '.');
    }
}
