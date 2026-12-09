package fanout.application;

import java.time.Duration;

/** How many times a task may fail, and how long to wait before each new try. */
public interface RetryPolicy {

    sealed interface Decision {

        record RetryAfter(Duration delay) implements Decision {
        }

        /** @param attempts how many times the task failed in total */
        record GiveUp(int attempts) implements Decision {
        }
    }

    /** @param earlierFailures failed attempts the task had before this one */
    Decision decideAfterFailure(int earlierFailures);

    /** @param failures failed attempts so far, this one included */
    Duration computeWaitAfter(int failures);
}
