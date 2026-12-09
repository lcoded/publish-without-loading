package fanout.application.port;

import fanout.domain.Task;

/** The side of the task queue that adds work. Used by the planner. */
@FunctionalInterface
public interface TaskEnqueuer {

    /** Adds the task, unless one with the same {@link Task#deduplicationKey()} is still in the queue. */
    Enqueued enqueue(Task task);

    enum Enqueued {
        ADDED,
        DUPLICATE
    }
}
