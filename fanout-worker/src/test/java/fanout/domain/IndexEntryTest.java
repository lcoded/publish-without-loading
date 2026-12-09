package fanout.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("An index entry that arrives when the index already has one for the same engagement")
class IndexEntryTest {

    private static IndexEntry entry(String version, long revision) {
        return new IndexEntry("e1", "firm", new TemplateState("tpl", version, revision));
    }

    @Test
    @Order(1)
    @DisplayName("must replace the stored entry when its revision is higher")
    void higherGetRevisionReplaces() {
        IndexEntry stored = entry("v3", 3);
        IndexEntry arriving = entry("v5", 5);

        WriteResult result = arriving.resolveAgainst(stored);

        assertEquals(WriteResult.WRITTEN, result);
        assertTrue(result.shouldStoreIncoming());
    }

    @Test
    @Order(2)
    @DisplayName("must be discarded when its revision is lower, because it is old news")
    void lowerGetRevisionIsDiscarded() {
        IndexEntry stored = entry("v5", 5);
        IndexEntry arriving = entry("v3", 3);

        WriteResult result = arriving.resolveAgainst(stored);

        assertEquals(WriteResult.STALE_IGNORED, result);
        assertFalse(result.shouldStoreIncoming());
    }

    @Test
    @Order(3)
    @DisplayName("must change nothing when it is identical to the stored entry")
    void identicalEntryChangesNothing() {
        IndexEntry stored = entry("v5", 5);
        IndexEntry arriving = entry("v5", 5);

        WriteResult result = arriving.resolveAgainst(stored);

        assertEquals(WriteResult.UNCHANGED, result);
        assertFalse(result.shouldStoreIncoming());
    }

    @Test
    @Order(4)
    @DisplayName("must replace the stored entry and report drift when the revision is the same but the content differs")
    void sameGetRevisionDifferentContentIsDrift() {
        IndexEntry stored = entry("v5", 5);
        IndexEntry arriving = entry("v6", 5);

        WriteResult result = arriving.resolveAgainst(stored);

        assertEquals(WriteResult.DRIFT_CORRECTED, result);
        assertTrue(result.shouldStoreIncoming());
    }
}
