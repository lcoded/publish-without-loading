package fanout.adapter.memory;

import fanout.application.port.Delivery;
import fanout.application.port.Settlement;
import fanout.application.port.TaskEnqueuer.Enqueued;
import fanout.domain.Lane;
import fanout.domain.Task;
import fanout.testing.MutableClock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("The task queue")
class InMemoryTaskQueueTest {

    private static final Duration VISIBILITY_TIMEOUT = Duration.ofMinutes(3);

    private final MutableClock clock = new MutableClock();
    private final InMemoryTaskQueue queue = new InMemoryTaskQueue(clock, VISIBILITY_TIMEOUT);

    private static Task backfillTask(String firm, String engagement) {
        return new Task("backfill-1", firm, engagement, Lane.BACKFILL);
    }

    private Delivery takeNextTask() {
        return queue.pollNextDelivery().orElseThrow(() -> new AssertionError("expected a task to be ready"));
    }

    private boolean nothingIsReady() {
        return queue.pollNextDelivery().isEmpty();
    }

    /** Takes and finishes every task; answers the engagements in the order they came out. */
    private List<String> orderInWhichTasksComeOut() {
        List<String> order = new ArrayList<>();
        for (Optional<Delivery> next = queue.pollNextDelivery(); next.isPresent(); next = queue.pollNextDelivery()) {
            order.add(next.get().task().engagementId());
            queue.settle(next.get(), Settlement.done());
        }
        return order;
    }

    @Nested
    @Order(1)
    @DisplayName("when a task is enqueued")
    class WhenATaskIsEnqueued {

        @Test
        @Order(1)
        @DisplayName("must add it and hand it to the next worker that asks")
        void addsTheTask() {
            Enqueued result = queue.enqueue(backfillTask("firm", "e1"));

            assertEquals(Enqueued.ADDED, result);
            assertEquals("e1", takeNextTask().task().engagementId());
        }

        @Test
        @Order(2)
        @DisplayName("must not add it a second time while the first is still in the queue")
        void dropsADuplicate() {
            Task task = new Task("publish-9", "firm", "e1", Lane.PUBLISH);
            queue.enqueue(task);

            Enqueued second = queue.enqueue(task);

            assertEquals(Enqueued.DUPLICATE, second);
            assertEquals(1, queue.getPendingCount());
        }
    }

    @Nested
    @Order(2)
    @DisplayName("when it chooses the next task")
    class WhenItChoosesTheNextTask {

        @Test
        @Order(1)
        @DisplayName("must serve the lanes in order: a user waiting, then a publish, then the backfill, then verification")
        void higherLanesFirst() {
            queue.enqueue(new Task("backfill-1", "firm", "never-loaded", Lane.BACKFILL));
            queue.enqueue(new Task("verify-week-1", "firm", "sampled-check", Lane.VERIFY));
            queue.enqueue(new Task("publish-9", "firm", "hit-by-publish", Lane.PUBLISH));
            queue.enqueue(new Task("view-123", "firm", "on-a-user-screen", Lane.INTERACTIVE));

            assertEquals(
                    List.of("on-a-user-screen", "hit-by-publish", "never-loaded", "sampled-check"),
                    orderInWhichTasksComeOut());
        }

        @Test
        @Order(2)
        @DisplayName("must let firms take turns, so a firm with 1,000 tasks does not hold back a firm with 2")
        void firmsTakeTurns() {
            for (int i = 0; i < 1_000; i++) {
                queue.enqueue(backfillTask("big-firm", "big-" + i));
            }
            queue.enqueue(backfillTask("small-firm", "small-0"));
            queue.enqueue(backfillTask("small-firm", "small-1"));

            List<String> order = orderInWhichTasksComeOut();

            assertEquals(List.of("big-0", "small-0", "big-1", "small-1"), order.subList(0, 4));
            assertEquals(1_002, order.size());
        }
    }

    @Nested
    @Order(3)
    @DisplayName("when a worker reports how a task ended")
    class WhenAWorkerSettlesATask {

        @Test
        @Order(1)
        @DisplayName("must forget the task when it is done")
        void doneTasksLeave() {
            queue.enqueue(backfillTask("firm", "e1"));

            queue.settle(takeNextTask(), Settlement.done());

            assertEquals(0, queue.getPendingCount());
            assertTrue(nothingIsReady());
        }

        @Test
        @Order(2)
        @DisplayName("must hold back a failed task until its delay has passed, and count the failed attempt")
        void failedTasksWaitAndCount() {
            queue.enqueue(backfillTask("firm", "e1"));

            queue.settle(takeNextTask(), Settlement.failed(Duration.ofSeconds(30)));

            assertTrue(nothingIsReady(), "the delay has not passed yet");
            clock.advance(Duration.ofSeconds(31));
            assertEquals(1, takeNextTask().failedAttempts());
        }

        @Test
        @Order(3)
        @DisplayName("must never count a failed attempt for a postponed task, however often it is postponed")
        void postponedTasksAreNotCounted() {
            queue.enqueue(backfillTask("firm", "e1"));

            for (int time = 1; time <= 20; time++) {
                queue.settle(takeNextTask(), Settlement.postponed(Duration.ZERO));
            }

            assertEquals(0, takeNextTask().failedAttempts());
        }

        @Test
        @Order(4)
        @DisplayName("must park a dead-lettered task for a human, with the reason")
        void deadLettersKeepTheReason() {
            queue.enqueue(backfillTask("firm", "e1"));

            queue.settle(takeNextTask(), Settlement.deadLettered("engagement deleted"));

            assertEquals(0, queue.getPendingCount());
            assertEquals("engagement deleted", queue.getDeadLetters().getFirst().reason());
        }
    }

    @Nested
    @Order(4)
    @DisplayName("when a worker dies and never reports back")
    class WhenAWorkerDies {

        @Test
        @Order(1)
        @DisplayName("must keep the task hidden from other workers until the visibility timeout is over")
        void hiddenDuringTheTimeout() {
            queue.enqueue(backfillTask("firm", "e1"));
            takeNextTask(); // and the worker dies

            clock.advance(VISIBILITY_TIMEOUT.minusSeconds(1));

            assertTrue(nothingIsReady());
        }

        @Test
        @Order(2)
        @DisplayName("must hand the task to another worker after the timeout, counted as one failed attempt")
        void deliveredAgainAfterTheTimeout() {
            queue.enqueue(backfillTask("firm", "e1"));
            takeNextTask(); // and the worker dies

            clock.advance(VISIBILITY_TIMEOUT.plusSeconds(1));
            Delivery toAnotherWorker = takeNextTask();

            assertEquals("e1", toAnotherWorker.task().engagementId());
            assertEquals(1, toAnotherWorker.failedAttempts());
        }

        @Test
        @Order(3)
        @DisplayName("must ignore the first worker if it turns out to be alive and reports late")
        void lateReportOfTheFirstWorkerIsIgnored() {
            queue.enqueue(backfillTask("firm", "e1"));
            Delivery toTheSlowWorker = takeNextTask();
            clock.advance(VISIBILITY_TIMEOUT.plusSeconds(1));
            Delivery toAnotherWorker = takeNextTask();

            queue.settle(toTheSlowWorker, Settlement.done());

            assertEquals(1, queue.getPendingCount(), "the task now belongs to the other worker");
            queue.settle(toAnotherWorker, Settlement.done());
            assertEquals(0, queue.getPendingCount());
        }
    }
}
