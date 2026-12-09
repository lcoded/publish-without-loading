package fanout.application;

import fanout.application.port.Delivery;
import fanout.application.port.Settlement;

/**
 * Business operation: find out which template version an engagement is on and record it
 * in the index, loading the engagement only when the index does not already know.
 */
public interface IndexEngagementUseCase {

    /**
     * @return how the task ended; the caller settles it with the queue
     * @throws InterruptedException the worker was stopped mid-load; leave the task unsettled
     */
    Settlement indexEngagement(Delivery delivery) throws InterruptedException;
}
