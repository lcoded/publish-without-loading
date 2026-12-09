package fanout.application.port;

/** What the worker counts. */
public enum Metric {
    /** Calls made to the load service. */
    LOADS_STARTED,
    /** Loads whose result reached the index. */
    LOADS_SUCCEEDED,
    /** Tasks finished without a load because the engagement was already indexed. */
    SKIPPED_ALREADY_INDEXED,
    /** Results discarded because the index had a newer revision. */
    STALE_RESULTS_IGNORED,
    /** Index entries that did not match the engagement and were corrected. */
    DRIFT_CORRECTED,
    /** Failed attempts that will be tried again. */
    RETRIES_SCHEDULED,
    /** Calls the load service refused because it was at capacity. */
    THROTTLED,
    /** Calls the worker stopped waiting for. */
    TIMEOUTS,
    /** Slots kept taken after a timeout. */
    SLOTS_HELD_AFTER_TIMEOUT,
    /** Tasks given up and parked for a human. */
    DEAD_LETTERED,
    /** Tasks postponed because the load service was known to be down. */
    POSTPONED_SERVICE_UNAVAILABLE,
    /** Tasks postponed because this worker was already loading the same engagement. */
    POSTPONED_ALREADY_LOADING
}
