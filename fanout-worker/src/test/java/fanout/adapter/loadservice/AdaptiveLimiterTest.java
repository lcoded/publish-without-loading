package fanout.adapter.loadservice;

import fanout.testing.Await;
import fanout.testing.MutableClock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("The limiter of calls to the load service")
class AdaptiveLimiterTest {

    private static final Duration WITHOUT_WAITING = Duration.ZERO;
    private static final Duration COOLDOWN = Duration.ofSeconds(60);

    private final MutableClock clock = new MutableClock();

    private AdaptiveLimiter limiterAllowing(int callsNow, int floor, int ceiling) {
        return new AdaptiveLimiter(floor, callsNow, ceiling, COOLDOWN, clock);
    }

    private static void reportHealthyCalls(AdaptiveLimiter limiter, int howMany) {
        for (int i = 0; i < howMany; i++) {
            limiter.recordHealthyCall();
        }
    }

    @Nested
    @Order(1)
    @DisplayName("when every slot is taken")
    class WhenEverySlotIsTaken {

        private final AdaptiveLimiter limiter = limiterAllowing(2, 1, 10);

        private void takeEverySlot() throws InterruptedException {
            assertTrue(limiter.acquireSlot(WITHOUT_WAITING));
            assertTrue(limiter.acquireSlot(WITHOUT_WAITING));
        }

        @Test
        @Order(1)
        @DisplayName("must refuse one more call")
        void refusesOneMoreCall() throws InterruptedException {
            takeEverySlot();

            assertFalse(limiter.acquireSlot(WITHOUT_WAITING));
            assertEquals(2, limiter.getSlotsTaken());
        }

        @Test
        @Order(2)
        @DisplayName("must allow a call again as soon as a slot is given back")
        void allowsACallAfterARelease() throws InterruptedException {
            takeEverySlot();

            limiter.releaseSlot();

            assertTrue(limiter.acquireSlot(WITHOUT_WAITING));
        }

        @Test
        @Order(3)
        @DisplayName("must give a caller that is waiting the slot another caller gives back")
        void aWaitingCallerGetsTheFreedSlot() throws InterruptedException {
            takeEverySlot();
            Thread.ofVirtual().start(() -> {
                Await.pause(Duration.ofMillis(30));
                limiter.releaseSlot();
            });

            boolean gotASlot = limiter.acquireSlot(Duration.ofSeconds(5));

            assertTrue(gotASlot);
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when the calls are healthy")
    class WhenTheCallsAreHealthy {

        @Test
        @Order(1)
        @DisplayName("must allow one more call at a time after a full round of healthy calls")
        void growsByOneAfterAFullRound() {
            AdaptiveLimiter limiter = limiterAllowing(2, 1, 10);

            limiter.recordHealthyCall();
            assertEquals(2, limiter.getLimit(), "one healthy call out of two is not a full round");

            limiter.recordHealthyCall();
            assertEquals(3, limiter.getLimit());
        }

        @Test
        @Order(2)
        @DisplayName("must never allow more calls than the ceiling agreed with the owning team")
        void neverAboveTheCeiling() {
            AdaptiveLimiter limiter = limiterAllowing(2, 1, 3);

            reportHealthyCalls(limiter, 100);

            assertEquals(3, limiter.getLimit());
        }
    }

    @Nested
    @Order(3)
    @DisplayName("when the service shows overload")
    class WhenTheServiceIsOverloaded {

        @Test
        @Order(1)
        @DisplayName("must halve the number of calls allowed")
        void halvesTheLimit() {
            AdaptiveLimiter limiter = limiterAllowing(40, 1, 50);

            limiter.recordOverload();

            assertEquals(20, limiter.getLimit());
        }

        @Test
        @Order(2)
        @DisplayName("must halve only once when forty calls fail together, because that is one piece of news")
        void aBurstCountsOnce() {
            AdaptiveLimiter limiter = limiterAllowing(40, 1, 50);

            for (int failedCall = 1; failedCall <= 40; failedCall++) {
                limiter.recordOverload();
            }

            assertEquals(20, limiter.getLimit());
        }

        @Test
        @Order(3)
        @DisplayName("must halve again if the overload is still there after the cooldown")
        void halvesAgainAfterTheCooldown() {
            AdaptiveLimiter limiter = limiterAllowing(40, 1, 50);
            limiter.recordOverload();

            clock.advance(COOLDOWN.plusSeconds(1));
            limiter.recordOverload();

            assertEquals(10, limiter.getLimit());
        }

        @Test
        @Order(4)
        @DisplayName("must never go below the floor, so the worker notices when the service recovers")
        void neverBelowTheFloor() {
            AdaptiveLimiter limiter = limiterAllowing(4, 2, 50);

            for (int time = 1; time <= 10; time++) {
                limiter.recordOverload();
                clock.advance(COOLDOWN.plusSeconds(1));
            }

            assertEquals(2, limiter.getLimit());
        }
    }

    @Nested
    @Order(4)
    @DisplayName("when it is created")
    class WhenItIsCreated {

        @ParameterizedTest(name = "floor {0}, starting at {1}, ceiling {2}")
        @Order(1)
        @DisplayName("must reject limits that do not satisfy 1 <= floor <= start <= ceiling")
        @CsvSource({"0, 1, 10", "5, 4, 10", "1, 11, 10"})
        void rejectsInconsistentLimits(int floor, int start, int ceiling) {
            assertThrows(IllegalArgumentException.class, () -> limiterAllowing(start, floor, ceiling));
        }
    }
}
