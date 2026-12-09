package fanout.application;

import fanout.application.RetryPolicy.Decision;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("The retry policy (3 attempts, first wait up to 2 s, never more than 60 s)")
class ExponentialBackoffRetryPolicyTest {

    private static final int MAX_ATTEMPTS = 3;
    private static final Duration FIRST_WAIT = Duration.ofSeconds(2);
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(60);

    @Nested
    @Order(1)
    @DisplayName("when a task has just failed")
    class WhenATaskHasFailed {

        private final RetryPolicy policy = ExponentialBackoffRetryPolicy.of(MAX_ATTEMPTS, FIRST_WAIT, LONGEST_WAIT);

        @Test
        @Order(1)
        @DisplayName("must retry after the first and the second failure")
        void retriesWhileAttemptsRemain() {
            assertInstanceOf(Decision.RetryAfter.class, policy.decideAfterFailure(0));
            assertInstanceOf(Decision.RetryAfter.class, policy.decideAfterFailure(1));
        }

        @Test
        @Order(2)
        @DisplayName("must give up on the third failure and say how many attempts were made")
        void givesUpOnTheLastAttempt() {
            assertEquals(new Decision.GiveUp(3), policy.decideAfterFailure(2));
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when it chooses how long to wait before the next try")
    class WhenItChoosesTheWait {

        private final RetryPolicy policy = ExponentialBackoffRetryPolicy.of(MAX_ATTEMPTS, FIRST_WAIT, LONGEST_WAIT);

        @ParameterizedTest(name = "after failure number {0}, around {1} ms")
        @Order(1)
        @DisplayName("must double the wait with every failure, give or take half of it")
        @CsvSource({"1, 2000", "2, 4000", "3, 8000", "4, 16000"})
        void theWaitDoubles(int failures, long expectedMillis) {
            long waited = policy.computeWaitAfter(failures).toMillis();

            assertTrue(waited >= expectedMillis / 2 && waited <= expectedMillis * 3 / 2,
                    "waited " + waited + " ms");
        }

        @ParameterizedTest(name = "after failure number {0}")
        @Order(2)
        @DisplayName("must never wait more than 60 s")
        @CsvSource({"6", "10", "20"})
        void theWaitHasALimit(int failures) {
            long waited = policy.computeWaitAfter(failures).toMillis();

            assertTrue(waited <= LONGEST_WAIT.toMillis(), "waited " + waited + " ms");
        }

        @Test
        @Order(3)
        @DisplayName("must not give every failed task the same wait, so they do not all come back together")
        void theWaitIsSpread() {
            long differentWaits = IntStream.range(0, 50)
                    .mapToLong(i -> policy.computeWaitAfter(3).toMillis())
                    .distinct()
                    .count();

            assertTrue(differentWaits > 1, "50 tasks got " + differentWaits + " different waits");
        }
    }

    @Nested
    @Order(3)
    @DisplayName("when it is created")
    class WhenItIsCreated {

        @Test
        @Order(1)
        @DisplayName("must reject a policy that allows no attempt at all")
        void needsAtLeastOneAttempt() {
            assertThrows(IllegalArgumentException.class, () -> ExponentialBackoffRetryPolicy.of(0, FIRST_WAIT, LONGEST_WAIT));
        }
    }
}
