package fanout.adapter.memory;

import fanout.application.port.Delivery;
import fanout.application.port.Settlement;
import fanout.application.port.TaskEnqueuer;
import fanout.application.port.TaskQueue;
import fanout.domain.Lane;
import fanout.domain.Task;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Task queue for tests, with the behaviour the worker depends on: lane priority, firms
 * taking turns inside a lane, redelivery after the visibility timeout, delayed
 * redelivery, dead letters and no duplicate tasks.
 */
public final class InMemoryTaskQueue implements TaskQueue, TaskEnqueuer {

    /** A task given up and parked for a human. */
    public record DeadLetter(Task task, String reason, int failedAttempts) {
    }

    /** A task and what the queue remembers about it. */
    private static final class QueuedTask {
        final Task task;
        int failedAttempts;
        Instant readyAt;
        Instant hiddenUntil;

        QueuedTask(Task task) {
            this.task = task;
        }
    }

    private final Clock clock;
    private final Duration visibilityTimeout;

    /** Per lane, the firms with tasks ready. The first firm is the next to be served. */
    private final Map<Lane, LinkedHashMap<String, Deque<QueuedTask>>> ready = new EnumMap<>(Lane.class);
    /** Tasks waiting for their delay to pass, soonest first. */
    private final PriorityQueue<QueuedTask> waiting = new PriorityQueue<>(Comparator.comparing(t -> t.readyAt));
    /** Tasks delivered to a worker and not settled yet, by receipt. */
    private final Map<String, QueuedTask> delivered = new HashMap<>();
    /** Keys of every task that is ready, waiting or delivered. */
    private final Set<String> keysInQueue = new HashSet<>();
    private final List<DeadLetter> deadLetters = new ArrayList<>();
    private long deliveries;

    public InMemoryTaskQueue(Clock clock, Duration visibilityTimeout) {
        this.clock = clock;
        this.visibilityTimeout = visibilityTimeout;
        for (Lane lane : Lane.values()) {
            ready.put(lane, new LinkedHashMap<>());
        }
    }

    @Override
    public synchronized Enqueued enqueue(Task task) {
        boolean alreadyInQueue = !keysInQueue.add(task.deduplicationKey());
        if (alreadyInQueue) {
            return Enqueued.DUPLICATE;
        }
        makeReady(new QueuedTask(task));
        return Enqueued.ADDED;
    }

    @Override
    public synchronized Optional<Delivery> pollNextDelivery() {
        Instant now = clock.instant();
        makeReadyTheTasksWhoseDelayHasPassed(now);
        takeBackTheTasksNotSettledInTime(now);

        return ready.values().stream()
                .filter(firmsWithWork -> !firmsWithWork.isEmpty())
                .findFirst()
                .map(firmsOfHighestLane -> deliver(takeNextTaskByTurn(firmsOfHighestLane), now));
    }

    @Override
    public synchronized void settle(Delivery delivery, Settlement settlement) {
        QueuedTask queued = delivered.remove(delivery.receipt());
        if (queued == null) {
            return; // not settled in time: the task is already back in the queue
        }
        switch (settlement) {
            case Settlement.Done done -> keysInQueue.remove(queued.task.deduplicationKey());
            case Settlement.Postponed postponed -> deliverAgainAfter(postponed.delay(), queued);
            case Settlement.Failed failed -> {
                queued.failedAttempts++;
                deliverAgainAfter(failed.retryAfter(), queued);
            }
            case Settlement.DeadLettered deadLettered -> {
                keysInQueue.remove(queued.task.deduplicationKey());
                deadLetters.add(new DeadLetter(queued.task, deadLettered.reason(), queued.failedAttempts + 1));
            }
        }
    }

    /** Tasks not finished yet: ready, waiting for a delay, or being worked on. */
    public synchronized int getPendingCount() {
        return keysInQueue.size();
    }

    public synchronized List<DeadLetter> getDeadLetters() {
        return List.copyOf(deadLetters);
    }

    /** Takes one task of the first firm and sends that firm to the back of the line. */
    private static QueuedTask takeNextTaskByTurn(LinkedHashMap<String, Deque<QueuedTask>> firms) {
        Map.Entry<String, Deque<QueuedTask>> firstFirm = firms.pollFirstEntry();
        Deque<QueuedTask> itsTasks = firstFirm.getValue();
        QueuedTask next = itsTasks.poll();
        if (!itsTasks.isEmpty()) {
            firms.put(firstFirm.getKey(), itsTasks);
        }
        return next;
    }

    private Delivery deliver(QueuedTask queued, Instant now) {
        queued.hiddenUntil = now.plus(visibilityTimeout);
        String receipt = "delivery-" + (++deliveries);
        delivered.put(receipt, queued);
        return new Delivery(queued.task, queued.failedAttempts, receipt);
    }

    private void deliverAgainAfter(Duration delay, QueuedTask queued) {
        queued.readyAt = clock.instant().plus(delay);
        waiting.add(queued);
    }

    private void makeReady(QueuedTask queued) {
        ready.get(queued.task.lane())
                .computeIfAbsent(queued.task.firmId(), firm -> new ArrayDeque<>())
                .add(queued);
    }

    private void makeReadyTheTasksWhoseDelayHasPassed(Instant now) {
        while (!waiting.isEmpty() && !waiting.peek().readyAt.isAfter(now)) {
            makeReady(waiting.poll());
        }
    }

    /** A worker that did not settle in time is taken for dead: its task goes back, counted as failed. */
    private void takeBackTheTasksNotSettledInTime(Instant now) {
        Iterator<QueuedTask> it = delivered.values().iterator();
        while (it.hasNext()) {
            QueuedTask queued = it.next();
            if (!queued.hiddenUntil.isAfter(now)) {
                it.remove();
                queued.failedAttempts++;
                makeReady(queued);
            }
        }
    }
}
