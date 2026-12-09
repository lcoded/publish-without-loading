package fanout.adapter.memory;

import fanout.application.port.EngagementIndex;
import fanout.domain.IndexEntry;
import fanout.domain.WriteResult;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Engagement index for tests. Synchronized, so the revision rule is applied atomically. */
public final class InMemoryEngagementIndex implements EngagementIndex {

    private final Map<String, IndexEntry> entries = new HashMap<>();

    @Override
    public synchronized Optional<IndexEntry> findByEngagementId(String engagementId) {
        return Optional.ofNullable(entries.get(engagementId));
    }

    @Override
    public synchronized WriteResult putIfNewer(IndexEntry incoming) {
        WriteResult result = findByEngagementId(incoming.engagementId())
                .map(incoming::resolveAgainst)
                .orElse(WriteResult.WRITTEN);
        if (result.shouldStoreIncoming()) {
            entries.put(incoming.engagementId(), incoming);
        }
        return result;
    }

    public synchronized int getEntryCount() {
        return entries.size();
    }
}
