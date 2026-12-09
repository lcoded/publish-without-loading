package fanout.testing;

import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** Waits for something the worker does on its own threads. */
public final class Await {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private Await() {
    }

    /** Returns as soon as {@code condition} holds; fails the test if it never does. */
    public static void until(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("waited " + PATIENCE.toSeconds() + " s for: " + what);
            }
            pause(Duration.ofMillis(2));
        }
    }

    public static void pause(Duration howLong) {
        try {
            Thread.sleep(howLong);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting");
        }
    }
}
