package fanout.adapter.loadservice;

import java.time.Duration;

/** Limits how many calls to the load service run at the same time. One slot per call. */
public interface ConcurrencyLimiter {

    /** Waits up to {@code maxWait} for a free slot. False if none became free. */
    boolean acquireSlot(Duration maxWait) throws InterruptedException;

    void releaseSlot();

    /** A call finished in good time. */
    void recordHealthyCall();

    /** A call was throttled, timed out or slow. */
    void recordOverload();

    /** Calls allowed at the same time right now. */
    int getLimit();

    int getSlotsTaken();
}
