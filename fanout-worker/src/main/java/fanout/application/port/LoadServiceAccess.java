package fanout.application.port;

import java.time.Duration;

/**
 * The load service of the other team, used within what was agreed with them. One call
 * needs one reservation, and no call is made while the service is down.
 */
public interface LoadServiceAccess extends EngagementLoader {

    /** False while the service is known to be down. */
    boolean isAvailable();

    /** Waits up to {@code maxWait} for room for one more call. False if there was none. */
    boolean reserveCall(Duration maxWait) throws InterruptedException;

    /** Gives back what {@link #reserveCall} took. */
    void releaseCall();
}
