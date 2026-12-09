package fanout.application;

import fanout.adapter.memory.InMemoryTaskQueue;
import fanout.application.PlanPublishFanOutUseCase.PlanResult;
import fanout.application.PlanPublishFanOutUseCase.PublishEvent;
import fanout.application.port.EngagementCatalog;
import fanout.domain.Lane;
import fanout.domain.Task;
import fanout.testing.MutableClock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("The publish planner")
class PlanPublishFanOutServiceTest {

    private static final PublishEvent TEMPLATE_PUBLISHED = new PublishEvent("publish-9", "tpl");
    private static final int PAGE_SIZE = 1_000;

    private final InMemoryTaskQueue queue = new InMemoryTaskQueue(new MutableClock(), Duration.ofMinutes(3));

    /** A catalog that knows, per firm, which engagements are not in the index yet. */
    private static final class FakeCatalog implements EngagementCatalog {
        private final Map<String, List<String>> unindexedByFirm;
        int pagesRead;

        FakeCatalog(Map<String, List<String>> unindexedByFirm) {
            this.unindexedByFirm = unindexedByFirm;
        }

        @Override
        public List<String> listFirmsUsingTemplate(String templateId) {
            return List.copyOf(unindexedByFirm.keySet());
        }

        @Override
        public Page listUnindexedEngagements(String firmId, String cursor, int pageSize) {
            pagesRead++;
            List<String> all = unindexedByFirm.get(firmId);
            int from = cursor.equals(FIRST_PAGE) ? 0 : Integer.parseInt(cursor);
            int to = Math.min(all.size(), from + pageSize);
            boolean lastPage = to == all.size();
            return new Page(all.subList(from, to), lastPage ? Optional.empty() : Optional.of(String.valueOf(to)));
        }
    }

    private static List<String> engagements(int howMany, String namePrefix) {
        return IntStream.range(0, howMany).mapToObj(i -> namePrefix + i).toList();
    }

    @Nested
    @Order(1)
    @DisplayName("when a template is published and two firms use it")
    class WhenATemplateIsPublished {

        private final FakeCatalog catalog = new FakeCatalog(Map.of(
                "big-firm", engagements(2_500, "big-"),
                "small-firm", engagements(3, "small-")));
        private final PlanPublishFanOutUseCase planner = new PlanPublishFanOutService(catalog, queue, PAGE_SIZE);

        @Test
        @Order(1)
        @DisplayName("must enqueue one task for every engagement of those firms that is not indexed yet")
        void oneTaskPerUnindexedEngagement() {
            PlanResult result = planner.planFanOut(TEMPLATE_PUBLISHED);

            assertEquals(new PlanResult(2, 2_503, 0), result);
            assertEquals(2_503, queue.getPendingCount());
        }

        @Test
        @Order(2)
        @DisplayName("must put those tasks on the publish lane, named after the publish")
        void tasksGoOnThePublishLane() {
            planner.planFanOut(TEMPLATE_PUBLISHED);

            Task anyTask = queue.pollNextDelivery().orElseThrow().task();
            assertEquals(Lane.PUBLISH, anyTask.lane());
            assertEquals("publish-9", anyTask.jobId());
        }

        @Test
        @Order(3)
        @DisplayName("must read each firm's engagements page by page, never all at once")
        void readsPageByPage() {
            planner.planFanOut(TEMPLATE_PUBLISHED);

            assertEquals(4, catalog.pagesRead, "3 pages of 1,000 for the big firm, 1 for the small one");
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when the same publish event arrives a second time")
    class WhenThePublishArrivesTwice {

        @Test
        @Order(1)
        @DisplayName("must add nothing, because every task is already in the queue")
        void planningTwiceAddsNothing() {
            var catalog = new FakeCatalog(Map.of("firm", engagements(50, "e")));
            var planner = new PlanPublishFanOutService(catalog, queue, 20);
            planner.planFanOut(TEMPLATE_PUBLISHED);

            PlanResult second = planner.planFanOut(TEMPLATE_PUBLISHED);

            assertEquals(new PlanResult(1, 0, 50), second);
            assertEquals(50, queue.getPendingCount());
        }
    }
}
