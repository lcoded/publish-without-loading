package fanout.application;

import io.github.resilience4j.core.IntervalFunction;

import java.time.Duration;

/**
 * The wait doubles with every failure, up to a longest wait, and is spread at random
 * around that value so tasks that failed together do not come back together. The waits
 * come from the Resilience4j {@link IntervalFunction}.
 *
 * @param maxAttempts failed attempts after which a task is given up
 * @param waits       failures so far -> milliseconds to wait
 */
public record ExponentialBackoffRetryPolicy(int maxAttempts, IntervalFunction waits) implements RetryPolicy {

    private static final double DOUBLE_EACH_TIME = 2.0;
    /** Half of the wait, up or down. */
    private static final double SPREAD = 0.5;

    public ExponentialBackoffRetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
    }

    public static ExponentialBackoffRetryPolicy of(int maxAttempts, Duration firstWait, Duration longestWait) {
        IntervalFunction waits = IntervalFunction.ofExponentialRandomBackoff(
                firstWait, DOUBLE_EACH_TIME, SPREAD, longestWait);
        return new ExponentialBackoffRetryPolicy(maxAttempts, waits);
    }

    @Override
    public Decision decideAfterFailure(int earlierFailures) {
        int failures = earlierFailures + 1;
        return failures >= maxAttempts
                ? new Decision.GiveUp(failures)
                : new Decision.RetryAfter(computeWaitAfter(failures));
    }

    @Override
    public Duration computeWaitAfter(int failures) {
        return Duration.ofMillis(waits.apply(Math.max(1, failures)));
    }
}
