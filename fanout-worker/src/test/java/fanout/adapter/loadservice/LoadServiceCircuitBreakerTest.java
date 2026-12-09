package fanout.adapter.loadservice;

import fanout.application.port.LoadResult;
import fanout.domain.TemplateState;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@DisplayName("The circuit breaker of the load service (opens after 3 failures in a row)")
class LoadServiceCircuitBreakerTest {

    private static final LoadResult FAILED = LoadResult.transientFailure("service error");
    private static final LoadResult LOADED = LoadResult.loaded(new TemplateState("tpl", "v1", Set.of(), 1));

    private final CircuitBreaker breaker = LoadServiceCircuitBreaker.create(3, Duration.ofMinutes(1));

    private void theLoadServiceAnswers(LoadResult... results) {
        Stream.of(results).forEach(result -> breaker.onResult(1, TimeUnit.MILLISECONDS, result));
    }

    @Test
    @Order(1)
    @DisplayName("must stop the calls after 3 failures in a row")
    void opensAfterFailuresInARow() {
        theLoadServiceAnswers(FAILED, FAILED, FAILED);

        assertEquals(State.OPEN, breaker.getState());
        assertFalse(breaker.tryAcquirePermission());
    }

    @Test
    @Order(2)
    @DisplayName("must keep the calls going when a success comes between the failures")
    void aSuccessBreaksTheRow() {
        theLoadServiceAnswers(FAILED, FAILED, LOADED, FAILED, FAILED);

        assertEquals(State.CLOSED, breaker.getState());
    }

    @Test
    @Order(3)
    @DisplayName("must count throttling and timeouts as failures of the service")
    void throttlingAndTimeoutsAreFailures() {
        theLoadServiceAnswers(LoadResult.throttled(), LoadResult.timedOut(Duration.ofSeconds(90)), FAILED);

        assertEquals(State.OPEN, breaker.getState());
    }

    @Test
    @Order(4)
    @DisplayName("must not count an engagement that can never load: the service did answer")
    void aBrokenEngagementIsNotAServiceFailure() {
        LoadResult deleted = LoadResult.permanentFailure("engagement deleted");

        theLoadServiceAnswers(deleted, deleted, deleted);

        assertEquals(State.CLOSED, breaker.getState());
    }
}
