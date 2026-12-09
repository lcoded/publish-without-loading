package fanout.application;

import fanout.application.port.EngagementCatalog;
import fanout.application.port.TaskEnqueuer.Enqueued;
import fanout.application.port.TaskEnqueuer;
import fanout.domain.Lane;
import fanout.domain.Task;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;

/** Planning the same publish twice is safe, because the queue drops a task it already has. */
public final class PlanPublishFanOutService implements PlanPublishFanOutUseCase {

    private static final Logger LOG = System.getLogger(PlanPublishFanOutService.class.getName());

    private final EngagementCatalog catalog;
    private final TaskEnqueuer queue;
    private final int pageSize;

    public PlanPublishFanOutService(EngagementCatalog catalog, TaskEnqueuer queue, int pageSize) {
        this.catalog = catalog;
        this.queue = queue;
        this.pageSize = pageSize;
    }

    @Override
    public PlanResult planFanOut(PublishEvent publish) {
        List<String> affectedFirms = catalog.listFirmsUsingTemplate(publish.templateId());

        Map<Enqueued, Long> count = affectedFirms.stream()
                .flatMap(firmId -> tasksForUnindexedEngagements(publish, firmId))
                .map(queue::enqueue)
                .collect(groupingBy(identity(), counting()));

        var plan = new PlanResult(affectedFirms.size(),
                count.getOrDefault(Enqueued.ADDED, 0L),
                count.getOrDefault(Enqueued.DUPLICATE, 0L));
        LOG.log(Level.INFO, "publish planned: {0} {1}", publish, plan);
        return plan;
    }

    private Stream<Task> tasksForUnindexedEngagements(PublishEvent publish, String firmId) {
        return catalog.streamUnindexedEngagementIds(firmId, pageSize)
                .map(engagementId -> new Task(publish.publishId(), firmId, engagementId, Lane.PUBLISH));
    }
}
