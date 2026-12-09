package fanout.application;

/**
 * Business operation: when a template is published, ask for the engagements of the
 * affected firms that are not indexed yet to be loaded. Indexed engagements need nothing.
 */
public interface PlanPublishFanOutUseCase {

    record PublishEvent(String publishId, String templateId) {
    }

    /**
     * @param firms      firms that use the published template
     * @param enqueued   tasks added to the queue
     * @param duplicates tasks the queue already had
     */
    record PlanResult(int firms, long enqueued, long duplicates) {
    }

    PlanResult planFanOut(PublishEvent publish);
}
