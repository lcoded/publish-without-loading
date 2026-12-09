package fanout.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("The worker configuration")
class WorkerConfigTest {

    private static final Duration ONE_SECOND = Duration.ofSeconds(1);

    @Test
    @Order(1)
    @DisplayName("must accept the production values")
    void acceptsTheProductionValues() {
        assertDoesNotThrow(WorkerConfig::production);
    }

    @Test
    @Order(2)
    @DisplayName("must reject a call timeout of zero: the worker would give up on every load")
    void rejectsACallTimeoutOfZero() {
        assertThrows(IllegalArgumentException.class,
                () -> new WorkerConfig(Duration.ZERO, ONE_SECOND, ONE_SECOND, ONE_SECOND, ONE_SECOND));
    }

    @Test
    @Order(3)
    @DisplayName("must reject a negative time to hold a slot after a timeout")
    void rejectsANegativeSlotHold() {
        assertThrows(IllegalArgumentException.class,
                () -> new WorkerConfig(ONE_SECOND, ONE_SECOND, ONE_SECOND, ONE_SECOND, Duration.ofSeconds(-1)));
    }
}
