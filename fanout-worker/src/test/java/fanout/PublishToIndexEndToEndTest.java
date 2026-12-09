package fanout;

import fanout.adapter.loadservice.AdaptiveLimiter;
import fanout.adapter.loadservice.GuardedLoadService;
import fanout.adapter.loadservice.LoadServiceCircuitBreaker;
import fanout.adapter.memory.InMemoryEngagementIndex;
import fanout.adapter.memory.InMemoryTaskQueue;
import fanout.adapter.metrics.MicrometerWorkerMetrics;
import fanout.adapter.worker.FanOutWorker;
import fanout.application.ExponentialBackoffRetryPolicy;
import fanout.application.IndexEngagementService;
import fanout.application.PlanPublishFanOutService;
import fanout.application.PlanPublishFanOutUseCase;
import fanout.application.PlanPublishFanOutUseCase.PlanResult;
import fanout.application.PlanPublishFanOutUseCase.PublishEvent;
import fanout.application.WorkerConfig;
import fanout.application.port.EngagementCatalog;
import fanout.domain.IndexEntry;
import fanout.domain.Lane;
import fanout.domain.Task;
import fanout.testing.Await;
import fanout.testing.FakeLoadService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Both business operations together: a publish event goes in, the planner fills the
 * queue, the worker loads, and the index holds the answer. Only the load service and the
 * catalog are fakes. The catalog reads the real index to know what is not indexed yet.
 */
@DisplayName("The system, from a publish to the index")
class PublishToIndexEndToEndTest {

    private static final PublishEvent TEMPLATE_PUBLISHED = new PublishEvent("publish-1", "tpl");

    /** Two firms use the template. One engagement of the first firm was indexed earlier. */
    private static final Map<String, List<String>> ENGAGEMENTS_BY_FIRM = Map.of(
            "firm-a", List.of("a1", "a2", "a3"),
            "firm-b", List.of("b1", "b2"));
    private static final String INDEXED_EARLIER = "a1";
    private static final List<String> NEVER_LOADED = List.of("a2", "a3", "b1", "b2");

    private final Clock clock = Clock.systemUTC();
    private final InMemoryTaskQueue queue = new InMemoryTaskQueue(clock, Duration.ofSeconds(30));
    private final InMemoryEngagementIndex index = new InMemoryEngagementIndex();
    private final FakeLoadService loadService = new FakeLoadService(Duration.ofMillis(5));
    private final PlanPublishFanOutUseCase planner =
            new PlanPublishFanOutService(new CatalogOverTheIndex(), queue, 100);
    private FanOutWorker worker;

    /** Knows the engagements of each firm, and asks the index which ones are missing. */
    private final class CatalogOverTheIndex implements EngagementCatalog {

        @Override
        public List<String> listFirmsUsingTemplate(String templateId) {
            return ENGAGEMENTS_BY_FIRM.keySet().stream().sorted().toList();
        }

        /** Few engagements here, so everything fits in the first page. */
        @Override
        public Page listUnindexedEngagements(String firmId, String cursor, int pageSize) {
            List<String> unindexed = ENGAGEMENTS_BY_FIRM.get(firmId).stream()
                    .filter(engagementId -> index.findByEngagementId(engagementId).isEmpty())
                    .toList();
            return new Page(unindexed, Optional.empty());
        }
    }

    // --- putting the system together, as production would ------------------------------------

    private void startTheWorker(int agreedCeiling) {
        var metrics = new MicrometerWorkerMetrics(new SimpleMeterRegistry());
        var config = new WorkerConfig(Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofMillis(2),
                Duration.ofMillis(5), Duration.ZERO);
        var limiter = new AdaptiveLimiter(1, agreedCeiling, agreedCeiling, Duration.ofMillis(50), clock);
        var breaker = LoadServiceCircuitBreaker.create(1_000, Duration.ofMillis(300));
        var guarded = new GuardedLoadService(loadService, limiter, breaker, config, metrics);
        var retryPolicy = ExponentialBackoffRetryPolicy.of(3, Duration.ofMillis(2), Duration.ofMillis(10));
        var indexEngagement = new IndexEngagementService(index, guarded, retryPolicy, config, metrics);

        worker = new FanOutWorker(queue, indexEngagement, guarded, config);
        worker.start();
    }

    @AfterEach
    void stopTheWorker() throws InterruptedException {
        if (worker != null) {
            worker.stop(Duration.ofSeconds(2));
        }
    }

    // --- the words the tests are written in ---------------------------------------------------

    private void oneEngagementWasIndexedEarlier() {
        index.putIfNewer(new IndexEntry(INDEXED_EARLIER, "firm-a", FakeLoadService.USUAL_ANSWER));
    }

    private void waitUntilNoTaskIsLeft() {
        Await.until("no task left in the queue", () -> queue.getPendingCount() == 0);
    }

    private boolean isIndexed(String engagementId) {
        return index.findByEngagementId(engagementId).isPresent();
    }

    @Nested
    @Order(1)
    @DisplayName("when a template is published")
    class WhenATemplateIsPublished {

        @Test
        @Order(1)
        @DisplayName("must index every engagement nobody had loaded, with one load each, and not load the indexed one")
        void aPublishEndsWithEveryEngagementIndexed() {
            oneEngagementWasIndexedEarlier();

            PlanResult plan = planner.planFanOut(TEMPLATE_PUBLISHED);
            startTheWorker(4);
            waitUntilNoTaskIsLeft();

            assertEquals(new PlanResult(2, 4, 0), plan);
            assertTrue(NEVER_LOADED.stream().allMatch(PublishToIndexEndToEndTest.this::isIndexed));
            NEVER_LOADED.forEach(engagementId -> assertEquals(1, loadService.getLoadsOf(engagementId)));
            assertEquals(0, loadService.getLoadsOf(INDEXED_EARLIER));
            assertTrue(queue.getDeadLetters().isEmpty());
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when the same publish event arrives again")
    class WhenThePublishArrivesAgain {

        @Test
        @Order(1)
        @DisplayName("must add no task twice when it arrives before the work has started")
        void aRepeatedEventBeforeTheWorkAddsNothing() {
            planner.planFanOut(TEMPLATE_PUBLISHED);

            PlanResult second = planner.planFanOut(TEMPLATE_PUBLISHED);
            startTheWorker(4);
            waitUntilNoTaskIsLeft();

            assertEquals(new PlanResult(2, 0, 5), second);
            assertEquals(5, loadService.getTotalLoads());
        }

        @Test
        @Order(2)
        @DisplayName("must enqueue and load nothing when it arrives after the work is done")
        void aRepeatedEventAfterTheWorkCostsNothing() {
            planner.planFanOut(TEMPLATE_PUBLISHED);
            startTheWorker(4);
            waitUntilNoTaskIsLeft();

            PlanResult second = planner.planFanOut(TEMPLATE_PUBLISHED);

            assertEquals(new PlanResult(2, 0, 0), second);
            assertEquals(5, loadService.getTotalLoads());
        }
    }

    @Nested
    @Order(3)
    @DisplayName("when a publish arrives while the backfill is waiting")
    class WhenTheBackfillIsWaiting {

        @Test
        @Order(1)
        @DisplayName("must load the engagements of the publish before any of the backfill")
        void thePublishGoesFirst() {
            List<String> loadedInOrder = new CopyOnWriteArrayList<>();
            loadService.setActionInTheMiddleOfALoad(loadedInOrder::add);
            List.of("old-1", "old-2", "old-3").forEach(engagementId ->
                    queue.enqueue(new Task("backfill", "firm-z", engagementId, Lane.BACKFILL)));

            planner.planFanOut(TEMPLATE_PUBLISHED);
            startTheWorker(1); // one load at a time, so the order is the order of the queue
            waitUntilNoTaskIsLeft();

            assertEquals(8, loadedInOrder.size());
            assertTrue(loadedInOrder.subList(5, 8).containsAll(List.of("old-1", "old-2", "old-3")),
                    "the backfill must come last, but the order was " + loadedInOrder);
        }
    }
}
