package fanout.application.port;

import fanout.domain.TemplateState;

import java.time.Duration;
import java.util.Optional;

/** Every way a load can end. Values, not exceptions, so the compiler checks each one is handled. */
public sealed interface LoadResult {

    record Loaded(TemplateState template) implements LoadResult {
    }

    /** The service is at capacity and refused the call. It may say how long to wait. */
    record Throttled(Optional<Duration> retryAfter) implements LoadResult {
    }

    /** The service is known to be down, so it was not called. */
    record Unavailable(Duration retryAfter) implements LoadResult {
    }

    /** A failure that may pass. */
    record TransientFailure(String reason) implements LoadResult {
    }

    /** We stopped waiting. The service may still be working on the call. */
    record TimedOut(Duration waited) implements LoadResult {
    }

    /** The engagement will never load (deleted, corrupt). */
    record PermanentFailure(String reason) implements LoadResult {
    }

    static LoadResult loaded(TemplateState template) {
        return new Loaded(template);
    }

    static LoadResult throttled() {
        return new Throttled(Optional.empty());
    }

    static LoadResult throttled(Duration retryAfter) {
        return new Throttled(Optional.of(retryAfter));
    }

    static LoadResult unavailable(Duration retryAfter) {
        return new Unavailable(retryAfter);
    }

    static LoadResult transientFailure(String reason) {
        return new TransientFailure(reason);
    }

    static LoadResult timedOut(Duration waited) {
        return new TimedOut(waited);
    }

    static LoadResult permanentFailure(String reason) {
        return new PermanentFailure(reason);
    }
}
