package fanout.adapter.worker;

import fanout.application.IndexEngagementUseCase;
import fanout.application.WorkerConfig;
import fanout.application.port.Delivery;
import fanout.application.port.LoadServiceAccess;
import fanout.application.port.TaskQueue;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Takes tasks from the queue and hands each one to the use case on its own virtual
 * thread. It reserves a call to the load service before it takes a task, settles a task
 * only when the use case has answered, and takes no task while the load service is down.
 */
public final class FanOutWorker {

    private static final Logger LOG = System.getLogger(FanOutWorker.class.getName());

    private final TaskQueue queue;
    private final IndexEngagementUseCase useCase;
    private final LoadServiceAccess loadService;
    private final WorkerConfig config;

    private final ExecutorService tasksInProgress = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean running;
    private Thread mainLoop;

    public FanOutWorker(TaskQueue queue, IndexEngagementUseCase useCase, LoadServiceAccess loadService,
                        WorkerConfig config) {
        this.queue = queue;
        this.useCase = useCase;
        this.loadService = loadService;
        this.config = config;
    }

    public synchronized void start() {
        if (mainLoop != null) {
            throw new IllegalStateException("already started");
        }
        running = true;
        LOG.log(Level.INFO, "worker started");
        mainLoop = Thread.ofVirtual().name("fanout-worker").start(this::runUntilStopped);
    }

    /** Waits up to {@code grace} for the tasks in progress. The rest are delivered again. */
    public synchronized void stop(Duration grace) throws InterruptedException {
        running = false;
        if (mainLoop != null) {
            mainLoop.join();
        }
        tasksInProgress.shutdown();
        if (!tasksInProgress.awaitTermination(grace.toMillis(), TimeUnit.MILLISECONDS)) {
            tasksInProgress.shutdownNow();
            tasksInProgress.awaitTermination(1, TimeUnit.SECONDS);
            LOG.log(Level.WARNING, "worker stopped with tasks in progress; they will be delivered again");
        }
        LOG.log(Level.INFO, "worker stopped");
    }

    private void runUntilStopped() {
        try {
            while (running) {
                if (loadService.isAvailable()) {
                    startNextTask();
                } else {
                    waitBecauseTheLoadServiceIsDown();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reservation first, task second: the worker never holds a task it cannot start. */
    private void startNextTask() throws InterruptedException {
        boolean reserved = loadService.reserveCall(config.idleWait());
        if (!reserved) {
            return;
        }
        Optional<Delivery> next = queue.pollNextDelivery();
        next.ifPresent(delivery -> tasksInProgress.submit(() -> indexAndSettle(delivery)));
        if (next.isEmpty()) {
            loadService.releaseCall();
            waitBecauseTheQueueIsEmpty();
        }
    }

    private void indexAndSettle(Delivery delivery) {
        try {
            queue.settle(delivery, useCase.indexEngagement(delivery));
        } catch (InterruptedException e) {
            // Stopping: the task stays unsettled and is delivered again.
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // Unsettled, so the queue delivers it again. Without this the error would vanish.
            LOG.log(Level.ERROR, () -> "task failed unexpectedly: " + delivery.task(), e);
        } finally {
            loadService.releaseCall();
        }
    }

    private void waitBecauseTheLoadServiceIsDown() throws InterruptedException {
        Thread.sleep(config.idleWait());
    }

    private void waitBecauseTheQueueIsEmpty() throws InterruptedException {
        Thread.sleep(config.idleWait());
    }
}
