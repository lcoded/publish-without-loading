package fanout.adapter.memory;

import fanout.domain.IndexEntry;
import fanout.domain.TemplateState;
import fanout.domain.WriteResult;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("The engagement index")
class InMemoryEngagementIndexTest {

    private final InMemoryEngagementIndex index = new InMemoryEngagementIndex();

    private static IndexEntry entry(String version, long revision) {
        return new IndexEntry("e1", "firm", new TemplateState("tpl", version, revision));
    }

    private String versionInTheIndex() {
        return index.findByEngagementId("e1").orElseThrow().template().version();
    }

    @Test
    @Order(1)
    @DisplayName("must know nothing about an engagement nobody has written")
    void unknownEngagementIsAbsent() {
        assertTrue(index.findByEngagementId("e1").isEmpty());
    }

    @Test
    @Order(2)
    @DisplayName("must write the first entry that arrives for an engagement")
    void firstEntryIsWritten() {
        WriteResult result = index.putIfNewer(entry("v3", 3));

        assertEquals(WriteResult.WRITTEN, result);
        assertEquals("v3", versionInTheIndex());
    }

    @Test
    @Order(3)
    @DisplayName("must keep the newer entry when an older one arrives late")
    void olderEntryDoesNotReplaceNewer() {
        index.putIfNewer(entry("v5", 5));

        WriteResult result = index.putIfNewer(entry("v3", 3));

        assertEquals(WriteResult.STALE_IGNORED, result);
        assertEquals("v5", versionInTheIndex());
    }

    @Test
    @Order(4)
    @DisplayName("must take the arriving entry when the stored one has drifted from it")
    void driftIsCorrected() {
        index.putIfNewer(entry("v5", 5));

        WriteResult result = index.putIfNewer(entry("v6", 5));

        assertEquals(WriteResult.DRIFT_CORRECTED, result);
        assertEquals("v6", versionInTheIndex());
    }
}
