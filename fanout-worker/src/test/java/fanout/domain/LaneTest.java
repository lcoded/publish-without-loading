package fanout.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("A lane")
class LaneTest {

    @ParameterizedTest(name = "{0}")
    @Order(1)
    @DisplayName("must not load again an engagement that is already indexed, when it is a lane for new work")
    @EnumSource(value = Lane.class, names = {"INTERACTIVE", "PUBLISH", "BACKFILL"})
    void lanesForNewWorkSkipIndexedEngagements(Lane lane) {
        assertFalse(lane.shouldReloadIndexedEngagements());
    }

    @Test
    @Order(2)
    @DisplayName("must load an indexed engagement again when it is the verify lane, because comparing is its purpose")
    void theVerifyLaneLoadsAgain() {
        assertTrue(Lane.VERIFY.shouldReloadIndexedEngagements());
    }
}
