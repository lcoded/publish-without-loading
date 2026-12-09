package fanout.domain;

/** What happens when an entry arrives for an engagement the index may already know. */
public enum WriteResult {
    /** Nothing stored, or a lower revision stored. The entry is written. */
    WRITTEN,
    /** The stored entry is identical. Nothing changes. */
    UNCHANGED,
    /** The stored revision is higher. The incoming entry is discarded. */
    STALE_IGNORED,
    /** Same revision, different content: the index had drifted. The incoming entry wins. */
    DRIFT_CORRECTED;

    /** True when the incoming entry replaces what was stored. */
    public boolean shouldStoreIncoming() {
        return this == WRITTEN || this == DRIFT_CORRECTED;
    }
}
