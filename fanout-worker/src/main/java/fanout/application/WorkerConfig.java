package fanout.application;

import java.time.Duration;

/**
 * @param callTimeout          longest wait for one load; shorter than the queue's visibility timeout
 * @param slowCallThreshold    a successful load slower than this counts as overload
 * @param idleWait             wait when there is nothing to do
 * @param alreadyLoadingDelay  postponement of a task whose engagement is being loaded right now
 * @param slotHoldAfterTimeout how long a slot stays taken after its call timed out
 */
public record WorkerConfig(Duration callTimeout, Duration slowCallThreshold, Duration idleWait,
                           Duration alreadyLoadingDelay, Duration slotHoldAfterTimeout) {

    public WorkerConfig {
        requirePositive(callTimeout, "callTimeout");
        requirePositive(slowCallThreshold, "slowCallThreshold");
        requirePositive(idleWait, "idleWait");
        requirePositive(alreadyLoadingDelay, "alreadyLoadingDelay");
        if (slotHoldAfterTimeout.isNegative()) {
            throw new IllegalArgumentException("slotHoldAfterTimeout must not be negative");
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (!value.isPositive()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    /** Values for a load that normally takes about one minute. */
    public static WorkerConfig production() {
        return new WorkerConfig(Duration.ofSeconds(150), Duration.ofSeconds(90),
                Duration.ofMillis(500), Duration.ofSeconds(30), Duration.ofSeconds(60));
    }
}
