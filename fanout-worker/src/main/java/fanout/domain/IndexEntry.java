package fanout.domain;

import java.util.Objects;

/** One row of the engagement index: what we believe about one engagement. */
public record IndexEntry(String engagementId, String firmId, TemplateState template) {

    public IndexEntry {
        Objects.requireNonNull(engagementId, "engagementId");
        Objects.requireNonNull(firmId, "firmId");
        Objects.requireNonNull(template, "template");
    }

    public long getRevision() {
        return template.revision();
    }

    /** The rule of the index: the highest revision wins. {@code stored} is what the index holds now. */
    public WriteResult resolveAgainst(IndexEntry stored) {
        if (stored.getRevision() < getRevision()) {
            return WriteResult.WRITTEN;
        }
        if (stored.getRevision() > getRevision()) {
            return WriteResult.STALE_IGNORED;
        }
        boolean sameContent = stored.template().equals(template);
        return sameContent ? WriteResult.UNCHANGED : WriteResult.DRIFT_CORRECTED;
    }
}
