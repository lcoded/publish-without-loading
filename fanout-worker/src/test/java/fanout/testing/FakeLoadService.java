package fanout.testing;

import fanout.application.port.EngagementLoader;
import fanout.application.port.LoadResult;
import fanout.domain.TemplateState;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Stands in for the slow load service of the other team.
 *
 * Unless a test says otherwise, every load takes {@code loadTime} and answers that the
 * engagement is on {@link #USUAL_ANSWER}. A test changes that with setters such as
 * {@code setAnswers("e1", throttled(), throttled())} or {@code setServiceDown()}.
 */
public final class FakeLoadService implements EngagementLoader {

    /** What the service answers when the test has prepared nothing else. */
    public static final TemplateState USUAL_ANSWER = new TemplateState("tpl", "v1", 1);

    private final Duration loadTime;

    private final Map<String, Queue<LoadResult>> preparedAnswers = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> loadsByEngagement = new ConcurrentHashMap<>();
    private final AtomicInteger totalLoads = new AtomicInteger();
    private final AtomicInteger loadsWaitedOn = new AtomicInteger();
    private final AtomicInteger mostLoadsWaitedOn = new AtomicInteger();
    private final AtomicInteger callsBeingWorkedOn = new AtomicInteger();
    private final AtomicInteger mostCallsBeingWorkedOn = new AtomicInteger();

    private volatile Optional<LoadResult> answerWhileDown = Optional.empty();
    private volatile Optional<Duration> workTimePerCall = Optional.empty();
    private volatile Optional<String> engagementThatNeverAnswers = Optional.empty();
    private volatile Consumer<String> actionInTheMiddleOfALoad = engagementId -> { };

    public FakeLoadService(Duration loadTime) {
        this.loadTime = loadTime;
    }

    // --- what a test can tell the service to do --------------------------------------------

    /** The next loads of this engagement get these answers, in order. After that, the usual one. */
    public void setAnswers(String engagementId, LoadResult... results) {
        Queue<LoadResult> answers = preparedAnswers.computeIfAbsent(engagementId, id -> new ArrayDeque<>());
        synchronized (answers) {
            answers.addAll(List.of(results));
        }
    }

    /** The next load of this engagement gets no answer. The loads after it do. */
    public void setNextLoadToNeverAnswer(String engagementId) {
        engagementThatNeverAnswers = Optional.of(engagementId);
    }

    /** From now on every load fails with a transient error, whatever was prepared. */
    public void setServiceDown() {
        answerWhileDown = Optional.of(LoadResult.transientFailure("service down"));
    }

    public void setServiceRecovered() {
        answerWhileDown = Optional.empty();
    }

    /**
     * Every call keeps the service busy for this long, even if the caller has stopped
     * waiting: giving up on a call does not stop the work on the other side.
     */
    public void setWorkTimePerCall(Duration workTime) {
        workTimePerCall = Optional.of(workTime);
    }

    /** Runs while a load is in progress, before the service answers. */
    public void setActionInTheMiddleOfALoad(Consumer<String> action) {
        actionInTheMiddleOfALoad = action;
    }

    // --- the service -----------------------------------------------------------------------

    @Override
    public LoadResult loadEngagement(String engagementId) throws InterruptedException {
        totalLoads.incrementAndGet();
        loadsByEngagement.computeIfAbsent(engagementId, id -> new AtomicInteger()).incrementAndGet();
        mostLoadsWaitedOn.accumulateAndGet(loadsWaitedOn.incrementAndGet(), Math::max);
        try {
            if (workTimePerCall.isPresent()) {
                Duration workTime = workTimePerCall.get();
                keepWorkingEvenIfTheCallerLeaves(workTime);
                Thread.sleep(workTime);
            }
            Thread.sleep(loadTime);
            actionInTheMiddleOfALoad.accept(engagementId);

            if (answerWhileDown.isPresent()) {
                return answerWhileDown.get();
            }
            if (engagementThatNeverAnswers.equals(Optional.of(engagementId))) {
                engagementThatNeverAnswers = Optional.empty();
                Thread.sleep(Duration.ofMinutes(10));
            }
            return nextPreparedAnswer(engagementId).orElse(LoadResult.loaded(USUAL_ANSWER));
        } finally {
            loadsWaitedOn.decrementAndGet();
        }
    }

    private void keepWorkingEvenIfTheCallerLeaves(Duration workTime) {
        mostCallsBeingWorkedOn.accumulateAndGet(callsBeingWorkedOn.incrementAndGet(), Math::max);
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(workTime);
            } catch (InterruptedException ignored) {
                // the service cannot be interrupted by its callers
            } finally {
                callsBeingWorkedOn.decrementAndGet();
            }
        });
    }

    private Optional<LoadResult> nextPreparedAnswer(String engagementId) {
        Queue<LoadResult> answers = preparedAnswers.get(engagementId);
        if (answers == null) {
            return Optional.empty();
        }
        synchronized (answers) {
            return Optional.ofNullable(answers.poll());
        }
    }

    // --- what a test can ask afterwards ------------------------------------------------------

    public int getTotalLoads() {
        return totalLoads.get();
    }

    public int getLoadsOf(String engagementId) {
        AtomicInteger loads = loadsByEngagement.get(engagementId);
        return loads == null ? 0 : loads.get();
    }

    /** The most loads the worker was waiting on at the same moment. */
    public int getMostLoadsAtOnce() {
        return mostLoadsWaitedOn.get();
    }

    /** The most calls the service was working on at the same moment, abandoned ones included. */
    public int getMostCallsBeingWorkedOnAtOnce() {
        return mostCallsBeingWorkedOn.get();
    }
}
