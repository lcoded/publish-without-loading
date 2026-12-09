package fanout.application.port;

import fanout.domain.IndexEntry;
import fanout.domain.WriteResult;

import java.util.Optional;

/**
 * For each engagement, the template version it is on. The worker is not its only writer:
 * event consumers write the same rows, so every write goes through the revision rule.
 *
 * In production: a DynamoDB table per region, {@link #putIfNewer} as a conditional write.
 */
public interface EngagementIndex {

    Optional<IndexEntry> findByEngagementId(String engagementId);

    /** Applies {@link IndexEntry#resolveAgainst} and writes when the rule says so. Atomic per engagement. */
    WriteResult putIfNewer(IndexEntry entry);
}
