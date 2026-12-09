package fanout.adapter.metrics;

import fanout.adapter.loadservice.AdaptiveLimiter;
import fanout.adapter.loadservice.LoadServiceCircuitBreaker;
import fanout.application.port.Metric;
import fanout.testing.MutableClock;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("The worker metrics")
class MicrometerWorkerMetricsTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerWorkerMetrics metrics = new MicrometerWorkerMetrics(registry);

    private double valueOf(String gauge) {
        return registry.get(gauge).gauge().value();
    }

    @Nested
    @Order(1)
    @DisplayName("when something is counted")
    class WhenSomethingIsCounted {

        @Test
        @Order(1)
        @DisplayName("must add one to the counter named after the metric")
        void countsUnderTheMetricName() {
            metrics.increment(Metric.LOADS_STARTED);
            metrics.increment(Metric.LOADS_STARTED);

            assertEquals(2, registry.counter("fanout.loads.started").count());
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when the gauges of the load service are registered")
    class WhenTheGaugesAreRegistered {

        private final AdaptiveLimiter limiter =
                new AdaptiveLimiter(1, 4, 8, Duration.ofSeconds(1), new MutableClock());
        private final CircuitBreaker breaker = LoadServiceCircuitBreaker.create(3, Duration.ofMinutes(1));

        @Test
        @Order(1)
        @DisplayName("must report the limit and the calls in flight as they are now")
        void reportsTheLimiterAsItIsNow() throws InterruptedException {
            metrics.registerLoadServiceGauges(limiter, breaker);

            limiter.acquireSlot(Duration.ZERO);
            limiter.recordOverload();

            assertEquals(2, valueOf(MicrometerWorkerMetrics.LIMIT));
            assertEquals(1, valueOf(MicrometerWorkerMetrics.SLOTS_TAKEN));
        }

        @Test
        @Order(2)
        @DisplayName("must report whether the breaker is open")
        void reportsWhetherTheBreakerIsOpen() {
            metrics.registerLoadServiceGauges(limiter, breaker);
            assertEquals(0, valueOf(MicrometerWorkerMetrics.BREAKER_OPEN));

            breaker.transitionToOpenState();

            assertEquals(1, valueOf(MicrometerWorkerMetrics.BREAKER_OPEN));
        }
    }
}
