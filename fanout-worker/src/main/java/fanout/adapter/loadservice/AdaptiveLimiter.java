package fanout.adapter.loadservice;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Moves the limit to what the service can take, between a floor and the ceiling agreed
 * with the owning team. It grows by one after a full round of healthy calls and halves
 * on overload, at most once per cooldown: calls that fail together are one signal.
 *
 * Uses a lock, not {@code synchronized}, so a waiting virtual thread does not pin its carrier.
 */
public final class AdaptiveLimiter implements ConcurrencyLimiter {

    private static final Logger LOG = System.getLogger(AdaptiveLimiter.class.getName());

    private final int floor;
    private final int ceiling;
    private final Duration cooldown;
    private final Clock clock;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition slotFreed = lock.newCondition();

    private int limit;
    private int slotsTaken;
    private int healthyCallsInARow;
    private Instant lastHalved = Instant.MIN;

    public AdaptiveLimiter(int floor, int initial, int ceiling, Duration cooldown, Clock clock) {
        if (floor < 1 || initial < floor || ceiling < initial) {
            throw new IllegalArgumentException("need 1 <= floor <= initial <= ceiling");
        }
        this.floor = floor;
        this.ceiling = ceiling;
        this.limit = initial;
        this.cooldown = cooldown;
        this.clock = clock;
    }

    @Override
    public boolean acquireSlot(Duration maxWait) throws InterruptedException {
        long nanosLeft = maxWait.toNanos();
        lock.lockInterruptibly();
        try {
            while (slotsTaken >= limit) {
                if (nanosLeft <= 0) {
                    return false;
                }
                nanosLeft = slotFreed.awaitNanos(nanosLeft);
            }
            slotsTaken++;
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void releaseSlot() {
        runLocked(() -> {
            slotsTaken--;
            slotFreed.signalAll();
        });
    }

    @Override
    public void recordHealthyCall() {
        runLocked(() -> {
            healthyCallsInARow++;
            if (healthyCallsInARow >= limit && limit < ceiling) {
                limit++;
                healthyCallsInARow = 0;
                slotFreed.signalAll();
            }
        });
    }

    @Override
    public void recordOverload() {
        runLocked(() -> {
            Instant now = clock.instant();
            boolean halvedRecently = now.isBefore(lastHalved.plus(cooldown));
            if (!halvedRecently) {
                int before = limit;
                limit = Math.max(floor, limit / 2);
                if (limit < before) {
                    LOG.log(Level.INFO, "load service overloaded: limit {0} -> {1}", before, limit);
                }
                healthyCallsInARow = 0;
                lastHalved = now;
            }
        });
    }

    @Override
    public int getLimit() {
        return readLocked(() -> limit);
    }

    @Override
    public int getSlotsTaken() {
        return readLocked(() -> slotsTaken);
    }

    private void runLocked(Runnable change) {
        readLocked(() -> {
            change.run();
            return true;
        });
    }

    private <T> T readLocked(Supplier<T> read) {
        lock.lock();
        try {
            return read.get();
        } finally {
            lock.unlock();
        }
    }
}
