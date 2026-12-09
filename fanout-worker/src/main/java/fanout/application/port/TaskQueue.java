package fanout.application.port;

import java.util.Optional;

/**
 * Where the worker gets its tasks. A delivery that is not settled within the visibility
 * timeout is delivered again, which recovers the work of a crashed worker. So the worker
 * must make a repeated delivery harmless.
 *
 * In production: one SQS queue per lane plus a dead-letter queue.
 */
public interface TaskQueue {

    /** Empty when nothing is ready. Never blocks. */
    Optional<Delivery> pollNextDelivery();

    /** Settling a delivery that already timed out does nothing. */
    void settle(Delivery delivery, Settlement settlement);
}
