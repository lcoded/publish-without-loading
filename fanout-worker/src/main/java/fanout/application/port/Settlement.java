package fanout.application.port;

import java.time.Duration;

/** How a delivery ends. A delivery that is never settled is delivered again. */
public sealed interface Settlement {

    record Done() implements Settlement {
    }

    /** The worker could not try. Deliver again later, without counting a failed attempt. */
    record Postponed(Duration delay) implements Settlement {
    }

    /** The attempt failed. Count it and deliver again later. */
    record Failed(Duration retryAfter) implements Settlement {
    }

    /** The task cannot succeed. Park it for a human. */
    record DeadLettered(String reason) implements Settlement {
    }

    static Settlement done() {
        return new Done();
    }

    static Settlement postponed(Duration delay) {
        return new Postponed(delay);
    }

    static Settlement failed(Duration retryAfter) {
        return new Failed(retryAfter);
    }

    static Settlement deadLettered(String reason) {
        return new DeadLettered(reason);
    }
}
