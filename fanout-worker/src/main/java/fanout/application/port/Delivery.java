package fanout.application.port;

import fanout.domain.Task;

/**
 * A task handed to the worker by the {@link TaskQueue}.
 *
 * @param failedAttempts failures already counted against this task
 * @param receipt        identifies this delivery when it is settled
 */
public record Delivery(Task task, int failedAttempts, String receipt) {
}
