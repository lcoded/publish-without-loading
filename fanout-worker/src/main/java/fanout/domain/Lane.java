package fanout.domain;

/** Priority lanes, highest first. A lower lane is served only when the higher ones are empty. */
public enum Lane {
    /** A user is looking at this engagement right now. */
    INTERACTIVE,
    /** The engagement belongs to a firm affected by a recent publish. */
    PUBLISH,
    /** Every other engagement that still has to be loaded once. */
    BACKFILL,
    /** Sampled re-check of an indexed engagement, to measure drift. */
    VERIFY;

    /** Only VERIFY loads an engagement that is already indexed. */
    public boolean shouldReloadIndexedEngagements() {
        return this == VERIFY;
    }
}
