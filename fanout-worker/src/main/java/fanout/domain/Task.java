package fanout.domain;

import java.util.Objects;

/**
 * One unit of work: find out which template version an engagement is on.
 *
 * @param jobId  the publish or backfill batch that caused this task
 * @param firmId owner of the engagement; used for fairness between firms
 */
public record Task(String jobId, String firmId, String engagementId, Lane lane) {

    public Task {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(firmId, "firmId");
        Objects.requireNonNull(engagementId, "engagementId");
        Objects.requireNonNull(lane, "lane");
    }

    /** The same (job, engagement) is never enqueued twice. */
    public String deduplicationKey() {
        return jobId + "/" + engagementId;
    }
}
