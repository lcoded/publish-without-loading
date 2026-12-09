package fanout.application.port;

/** Where the worker reports what happens. Each {@link Metric} is one counter. */
public interface WorkerMetrics {

    void increment(Metric metric);
}
