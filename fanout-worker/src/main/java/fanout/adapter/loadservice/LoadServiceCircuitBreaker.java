package fanout.adapter.loadservice;

import fanout.application.port.LoadResult;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;

/**
 * How the Resilience4j circuit breaker is set up for the load service: it opens after
 * {@code failures} failed calls in a row, stays open for {@code openFor}, then lets one
 * probe call decide.
 */
public final class LoadServiceCircuitBreaker {

    private static final Logger LOG = System.getLogger(LoadServiceCircuitBreaker.class.getName());

    /** A load takes about a minute. Slow calls are the limiter's business, not the breaker's. */
    private static final Duration NEVER_SLOW = Duration.ofDays(1);

    private LoadServiceCircuitBreaker() {
    }

    public static CircuitBreaker create(int failures, Duration openFor) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                // A window of N calls that must all fail: N failures in a row.
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(failures)
                .minimumNumberOfCalls(failures)
                .failureRateThreshold(100)
                .waitDurationInOpenState(openFor)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .permittedNumberOfCallsInHalfOpenState(1)
                .slowCallDurationThreshold(NEVER_SLOW)
                .recordResult(result -> isServiceFailure((LoadResult) result))
                .build();

        CircuitBreaker breaker = CircuitBreaker.of("load-service", config);
        breaker.getEventPublisher().onStateTransition(event ->
                LOG.log(Level.WARNING, "load service circuit: {0}", event.getStateTransition()));
        return breaker;
    }

    /** Is the service failing? A permanent failure is about the engagement: the service answered. */
    static boolean isServiceFailure(LoadResult result) {
        return switch (result) {
            case LoadResult.Loaded ok -> false;
            case LoadResult.PermanentFailure engagementIsBroken -> false;
            case LoadResult.Throttled throttled -> true;
            case LoadResult.TransientFailure failure -> true;
            case LoadResult.TimedOut timedOut -> true;
            case LoadResult.Unavailable unavailable -> true;
        };
    }
}
