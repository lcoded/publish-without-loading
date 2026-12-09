package fanout.application.port;

/**
 * The load service of the other team: about one minute per engagement, limited capacity.
 * Read-only, so repeating a call is safe. It is only expensive.
 */
@FunctionalInterface
public interface EngagementLoader {

    /** Blocks until the service answers. */
    LoadResult loadEngagement(String engagementId) throws InterruptedException;
}
