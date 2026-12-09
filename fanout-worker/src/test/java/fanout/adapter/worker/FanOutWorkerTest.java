package fanout.adapter.worker;

import fanout.adapter.loadservice.AdaptiveLimiter;
import fanout.adapter.loadservice.GuardedLoadService;
import fanout.adapter.loadservice.LoadServiceCircuitBreaker;
import fanout.adapter.memory.InMemoryEngagementIndex;
import fanout.adapter.memory.InMemoryTaskQueue;
import fanout.adapter.metrics.MicrometerWorkerMetrics;
import fanout.application.ExponentialBackoffRetryPolicy;
import fanout.application.IndexEngagementService;
import fanout.application.IndexEngagementUseCase;
import fanout.application.WorkerConfig;
import fanout.application.port.Delivery;
import fanout.application.port.LoadResult;
import fanout.application.port.Metric;
import fanout.application.port.Settlement;
import fanout.domain.IndexEntry;
import fanout.domain.Lane;
import fanout.domain.Task;
import fanout.domain.TemplateState;
import fanout.testing.Await;
import fanout.testing.FakeLoadService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole worker, from the queue to the index. Only the load service is a fake, and a
 * load takes a few milliseconds instead of a minute. Everything else is the real code.
 *
 * The tests are in the order of the story: the normal day first, then the ways of not
 * paying for a load twice, then what happens when the load service suffers, fails or
 * goes down, and finally stopping the worker.
 */
@DisplayName("The fan-out worker")
class FanOutWorkerTest {

    private final Clock clock = Clock.systemUTC();
    private final InMemoryTaskQueue queue = new InMemoryTaskQueue(clock, Duration.ofSeconds(30));
    private final InMemoryEngagementIndex index = new InMemoryEngagementIndex();
    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final MicrometerWorkerMetrics metrics = new MicrometerWorkerMetrics(meterRegistry);
    private FakeLoadService loadService = new FakeLoadService(Duration.ofMillis(5));

    // What a test may change before it starts the worker.
    private int agreedCeiling = 8;
    private int maxAttempts = 3;
    private int failuresThatOpenTheBreaker = 1_000;
    private Duration breakerStaysOpenFor = Duration.ofMillis(300);
    private Duration callTimeout = Duration.ofSeconds(2);
    private Duration slowCallThreshold = Duration.ofSeconds(1);
    private Duration slotHoldAfterTimeout = Duration.ZERO;

    private WorkerConfig config;
    private AdaptiveLimiter limiter;
    private CircuitBreaker breaker;
    private GuardedLoadService guardedLoadService;
    private FanOutWorker worker;

    // --- putting the worker together, as production would ------------------------------------

    private IndexEngagementUseCase newUseCase() {
        config = new WorkerConfig(callTimeout, slowCallThreshold, Duration.ofMillis(2), Duration.ofMillis(5),
                slotHoldAfterTimeout);
        limiter = new AdaptiveLimiter(1, Math.min(4, agreedCeiling), agreedCeiling, Duration.ofMillis(50), clock);
        breaker = LoadServiceCircuitBreaker.create(failuresThatOpenTheBreaker, breakerStaysOpenFor);
        guardedLoadService = new GuardedLoadService(loadService, limiter, breaker, config, metrics);
        var retryPolicy = ExponentialBackoffRetryPolicy.of(maxAttempts, Duration.ofMillis(2), Duration.ofMillis(10));
        return new IndexEngagementService(index, guardedLoadService, retryPolicy, config, metrics);
    }

    private void createTheWorker() {
        IndexEngagementUseCase indexEngagement = newUseCase();
        worker = new FanOutWorker(queue, indexEngagement, guardedLoadService, config);
    }

    private void startTheWorker() {
        createTheWorker();
        worker.start();
    }

    @AfterEach
    void stopTheWorker() throws InterruptedException {
        if (worker != null) {
            worker.stop(Duration.ofSeconds(2));
        }
    }

    // --- the words the tests are written in ---------------------------------------------------

    private void anEngagementToIndex(String engagementId) {
        queue.enqueue(new Task("backfill", "firm-1", engagementId, Lane.BACKFILL));
    }

    private void engagementsToIndex(int howMany, int firms) {
        for (int i = 0; i < howMany; i++) {
            queue.enqueue(new Task("backfill", "firm-" + (i % firms), "e" + i, Lane.BACKFILL));
        }
    }

    private void theIndexAlreadySays(String engagementId, TemplateState template) {
        index.putIfNewer(new IndexEntry(engagementId, "firm-1", template));
    }

    private TemplateState whatTheIndexSaysAbout(String engagementId) {
        return index.findByEngagementId(engagementId).orElseThrow().template();
    }

    private boolean isIndexed(String engagementId) {
        return index.findByEngagementId(engagementId).isPresent();
    }

    private long countOf(Metric metric) {
        return (long) meterRegistry.counter(MicrometerWorkerMetrics.getMeterName(metric)).count();
    }

    private void waitUntilNoTaskIsLeft() {
        Await.until("no task left in the queue", () -> queue.getPendingCount() == 0);
    }

    // ============================================================================================

    @Nested
    @Order(1)
    @DisplayName("when there are 300 engagements to index")
    class WhenThereAreManyEngagementsToIndex {

        @BeforeEach
        void theWorkerIndexesThemAll() {
            engagementsToIndex(300, 7);

            startTheWorker();
            waitUntilNoTaskIsLeft();
        }

        @Test
        @Order(1)
        @DisplayName("must index every one of them with exactly one load each")
        void oneLoadPerEngagement() {
            assertEquals(300, index.getEntryCount());
            assertEquals(300, loadService.getTotalLoads());
            assertTrue(queue.getDeadLetters().isEmpty());
        }

        @Test
        @Order(2)
        @DisplayName("must load several at once, but never more than the ceiling agreed with the owning team")
        void neverMoreLoadsAtOnceThanAgreed() {
            int mostAtOnce = loadService.getMostLoadsAtOnce();
            assertTrue(mostAtOnce > 1, "expected loads in parallel, saw " + mostAtOnce + " at once");
            assertTrue(mostAtOnce <= agreedCeiling, "saw " + mostAtOnce + " loads at once, agreed " + agreedCeiling);
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when the engagement is already in the index")
    class WhenTheEngagementIsAlreadyIndexed {

        @Test
        @Order(1)
        @DisplayName("must finish the task without calling the load service")
        void doesNotLoadItAgain() {
            theIndexAlreadySays("e1", new TemplateState("tpl", "v3", 9));
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(0, loadService.getTotalLoads());
            assertEquals(1, countOf(Metric.SKIPPED_ALREADY_INDEXED));
            assertEquals("v3", whatTheIndexSaysAbout("e1").version());
        }

        @Test
        @Order(2)
        @DisplayName("must load it again for a verify task, and correct the index if it had drifted")
        void aVerifyTaskLoadsAgainAndCorrectsDrift() {
            // The index says v1. The engagement is really on v2, at the same revision:
            // an event was lost or applied wrongly.
            theIndexAlreadySays("e1", new TemplateState("tpl", "v1", 4));
            loadService.setAnswers("e1", LoadResult.loaded(new TemplateState("tpl", "v2", Set.of("v1b"), 4)));
            queue.enqueue(new Task("verify-week-1", "firm-1", "e1", Lane.VERIFY));

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(1, loadService.getLoadsOf("e1"));
            assertEquals("v2", whatTheIndexSaysAbout("e1").version());
            assertEquals(1, countOf(Metric.DRIFT_CORRECTED));
        }
    }

    @Nested
    @Order(3)
    @DisplayName("when the same engagement is asked for twice")
    class WhenTheSameEngagementIsAskedForTwice {

        @Test
        @Order(1)
        @DisplayName("must load it once when two publishes want it")
        void twoPublishesOneLoad() {
            queue.enqueue(new Task("publish-1", "firm-1", "e1", Lane.PUBLISH));
            queue.enqueue(new Task("publish-2", "firm-1", "e1", Lane.PUBLISH));

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(1, loadService.getLoadsOf("e1"));
            assertEquals(1, index.getEntryCount());
        }

        @Test
        @Order(2)
        @DisplayName("must not load it again when a worker wrote the result and died before settling the task")
        void aRepeatedDeliveryCostsNoLoad() throws InterruptedException {
            anEngagementToIndex("e1");
            IndexEngagementUseCase useCase = newUseCase();
            Delivery deliveredAgain = queue.pollNextDelivery().orElseThrow();
            theIndexAlreadySays("e1", FakeLoadService.USUAL_ANSWER); // what the dead worker wrote

            Settlement settlement = useCase.indexEngagement(deliveredAgain);

            assertEquals(Settlement.done(), settlement);
            assertEquals(0, loadService.getTotalLoads());
        }
    }

    @Nested
    @Order(4)
    @DisplayName("when the engagement changes while it is being loaded")
    class WhenTheEngagementChangesDuringTheLoad {

        @Test
        @Order(1)
        @DisplayName("must keep the newer state and ignore the result that arrives late")
        void theLateResultLoses() {
            TemplateState seenByTheLoad = new TemplateState("tpl", "v1", 3);
            TemplateState afterTheUserAccepted = new TemplateState("tpl", "v2", 7);
            loadService.setAnswers("e1", LoadResult.loaded(seenByTheLoad));
            loadService.setActionInTheMiddleOfALoad(engagementId -> theIndexAlreadySays(engagementId, afterTheUserAccepted));
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(afterTheUserAccepted, whatTheIndexSaysAbout("e1"));
            assertEquals(1, countOf(Metric.STALE_RESULTS_IGNORED));
        }
    }

    @Nested
    @Order(5)
    @DisplayName("when the load service is under pressure")
    class WhenTheLoadServiceIsUnderPressure {

        @Test
        @Order(1)
        @DisplayName("must postpone a throttled task as often as needed, without counting it as a failure of the task")
        void throttlingIsNotTheTasksFault() {
            // Throttled five times in a row: more than the three attempts a task is allowed.
            LoadResult comeBackIn3Ms = LoadResult.throttled(Duration.ofMillis(3));
            loadService.setAnswers("e1", comeBackIn3Ms, comeBackIn3Ms, comeBackIn3Ms, comeBackIn3Ms, comeBackIn3Ms);
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertTrue(isIndexed("e1"));
            assertEquals(6, loadService.getLoadsOf("e1"));
            assertTrue(queue.getDeadLetters().isEmpty());
        }

        @Test
        @Order(2)
        @DisplayName("must make fewer calls at once after being throttled")
        void throttlingLowersTheLimit() {
            agreedCeiling = 16;
            loadService.setAnswers("e1", LoadResult.throttled(Duration.ofMillis(3)));
            anEngagementToIndex("e1");
            createTheWorker();
            int limitBefore = limiter.getLimit();

            worker.start();
            waitUntilNoTaskIsLeft();

            assertTrue(limiter.getLimit() < limitBefore, "limit went from " + limitBefore + " to " + limiter.getLimit());
        }

        @Test
        @Order(3)
        @DisplayName("must index a slow answer and still make fewer calls at once afterwards")
        void aSlowAnswerLowersTheLimit() {
            slowCallThreshold = Duration.ofMillis(1); // every load takes 5 ms, so every load is slow
            anEngagementToIndex("e1");
            createTheWorker();
            int limitBefore = limiter.getLimit();

            worker.start();
            waitUntilNoTaskIsLeft();

            assertTrue(isIndexed("e1"));
            assertTrue(limiter.getLimit() < limitBefore, "limit went from " + limitBefore + " to " + limiter.getLimit());
        }
    }

    @Nested
    @Order(6)
    @DisplayName("when a load gets no answer")
    class WhenALoadGetsNoAnswer {

        @Test
        @Order(1)
        @DisplayName("must stop waiting at the call timeout and try the task again")
        void cutsTheCallOffAndRetries() {
            callTimeout = Duration.ofMillis(40);
            loadService.setNextLoadToNeverAnswer("e1");
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(1, countOf(Metric.TIMEOUTS));
            assertEquals(2, loadService.getLoadsOf("e1"));
            assertTrue(isIndexed("e1"));
        }

        @Test
        @Order(2)
        @DisplayName("must not start another call in its place while the service may still be working on it")
        void theAbandonedCallStillCountsAgainstTheCeiling() {
            agreedCeiling = 4;
            maxAttempts = 50;
            callTimeout = Duration.ofMillis(30);
            slotHoldAfterTimeout = Duration.ofMillis(250);
            // The service needs 150 ms per call and keeps working after the worker gives up at 30 ms.
            loadService.setWorkTimePerCall(Duration.ofMillis(150));
            engagementsToIndex(12, 1);

            startTheWorker();
            Await.until("the first calls time out", () -> countOf(Metric.TIMEOUTS) >= 4);
            Await.until("their slots stay taken", () -> countOf(Metric.SLOTS_HELD_AFTER_TIMEOUT) >= 4);
            loadService.setWorkTimePerCall(Duration.ofMillis(5)); // the service is fast again
            waitUntilNoTaskIsLeft();

            int mostAtOnce = loadService.getMostCallsBeingWorkedOnAtOnce();
            assertEquals(12, index.getEntryCount());
            assertTrue(mostAtOnce <= agreedCeiling,
                    "the service was working on " + mostAtOnce + " calls at once, agreed " + agreedCeiling);
        }
    }

    @Nested
    @Order(7)
    @DisplayName("when a load fails")
    class WhenALoadFails {

        @Test
        @Order(1)
        @DisplayName("must try again after a failure that may pass, until the load succeeds")
        void retriesAFailureThatMayPass() {
            loadService.setAnswers("e1", LoadResult.transientFailure("503"), LoadResult.transientFailure("503"));
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(3, loadService.getLoadsOf("e1"));
            assertTrue(isIndexed("e1"));
            assertTrue(queue.getDeadLetters().isEmpty());
            assertEquals(2, countOf(Metric.RETRIES_SCHEDULED));
        }

        @Test
        @Order(2)
        @DisplayName("must give up after 3 failed attempts and park the task for a human")
        void givesUpAfterTheAllowedAttempts() {
            LoadResult failure = LoadResult.transientFailure("boom");
            loadService.setAnswers("e1", failure, failure, failure);
            anEngagementToIndex("e1");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(3, loadService.getLoadsOf("e1"));
            assertEquals(1, queue.getDeadLetters().size());
            assertEquals(3, queue.getDeadLetters().getFirst().failedAttempts());
            assertFalse(isIndexed("e1"));
        }

        @Test
        @Order(3)
        @DisplayName("must park the task at once, without retrying, when the failure will never pass")
        void doesNotRetryAFailureThatWillNeverPass() {
            loadService.setAnswers("deleted", LoadResult.permanentFailure("engagement deleted"));
            anEngagementToIndex("deleted");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(1, loadService.getLoadsOf("deleted"));
            assertEquals(1, queue.getDeadLetters().size());
            assertTrue(queue.getDeadLetters().getFirst().reason().contains("engagement deleted"));
        }

        @Test
        @Order(4)
        @DisplayName("must keep indexing the other engagements, because one broken engagement is not a broken service")
        void oneBrokenEngagementDoesNotStopTheRest() {
            loadService.setAnswers("deleted", LoadResult.permanentFailure("engagement deleted"));
            anEngagementToIndex("deleted");
            anEngagementToIndex("e2");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertTrue(isIndexed("e2"));
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
        }
    }

    @Nested
    @Order(8)
    @DisplayName("when the load service goes down")
    class WhenTheLoadServiceGoesDown {

        @Test
        @Order(1)
        @DisplayName("must stop calling it, lose no task, and finish the work once it is back")
        void staysSilentAndResumesOnRecovery() {
            failuresThatOpenTheBreaker = 5;
            breakerStaysOpenFor = Duration.ofMillis(400);
            maxAttempts = 4;
            loadService.setServiceDown();
            engagementsToIndex(60, 3);

            startTheWorker();
            Await.until("the worker notices the outage", () -> breaker.getState() == CircuitBreaker.State.OPEN);

            // Calls that had already started may still come back. After that, silence.
            Await.pause(Duration.ofMillis(40));
            int loadsWhenTheOutageWasNoticed = loadService.getTotalLoads();
            Await.pause(Duration.ofMillis(150));
            assertEquals(loadsWhenTheOutageWasNoticed, loadService.getTotalLoads(),
                    "no call may reach the service while it is known to be down");
            assertTrue(loadsWhenTheOutageWasNoticed <= failuresThatOpenTheBreaker + agreedCeiling,
                    loadsWhenTheOutageWasNoticed + " calls reached the failing service");

            loadService.setServiceRecovered();
            waitUntilNoTaskIsLeft();

            assertEquals(60, index.getEntryCount());
            assertTrue(queue.getDeadLetters().isEmpty(), "an outage must not use up the attempts of the tasks");
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
        }
    }

    @Nested
    @Order(9)
    @DisplayName("when it is stopped in the middle of the work")
    class WhenItIsStoppedMidway {

        @Test
        @Order(1)
        @DisplayName("must lose no task, so that a second worker can finish the job")
        void losesNothing() throws InterruptedException {
            loadService = new FakeLoadService(Duration.ofMillis(20));
            engagementsToIndex(80, 4);
            startTheWorker();
            Await.until("some engagements are indexed", () -> index.getEntryCount() >= 10);

            worker.stop(Duration.ofSeconds(2));

            assertTrue(queue.getPendingCount() > 0, "the worker was meant to be stopped before it finished");
            assertEquals(80, index.getEntryCount() + queue.getPendingCount(), "every engagement is either indexed or still queued");

            startTheWorker();
            waitUntilNoTaskIsLeft();

            assertEquals(80, index.getEntryCount());
        }
    }

    @Nested
    @Order(10)
    @DisplayName("when a task fails in a way nobody expected")
    class WhenATaskFailsUnexpectedly {

        private final Set<String> indexed = ConcurrentHashMap.newKeySet();

        private Settlement failOnTheBrokenOne(Delivery delivery) {
            String engagementId = delivery.task().engagementId();
            if (engagementId.equals("broken")) {
                throw new IllegalStateException("a bug nobody planned for");
            }
            indexed.add(engagementId);
            return Settlement.done();
        }

        @Test
        @Order(1)
        @DisplayName("must leave that task in the queue and carry on with the others")
        void keepsTheTaskAndCarriesOn() {
            agreedCeiling = 1;
            anEngagementToIndex("broken");
            anEngagementToIndex("e1");
            anEngagementToIndex("e2");
            newUseCase();
            worker = new FanOutWorker(queue, this::failOnTheBrokenOne, guardedLoadService, config);

            worker.start();
            Await.until("the other engagements are indexed", () -> indexed.containsAll(Set.of("e1", "e2")));

            assertEquals(1, queue.getPendingCount(), "the broken task is still in the queue, to be delivered again");
            assertTrue(queue.getDeadLetters().isEmpty());
        }
    }
}
