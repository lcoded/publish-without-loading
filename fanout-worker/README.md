# Template-publish fan-out worker

Part 2 of the exercise. Java 21, Maven, JUnit 5, no framework. Two small libraries: Resilience4j (circuit breaker, backoff) and Micrometer (metrics).

```
mvn test        # 83 tests, about 4 seconds, no network
```

## What it does

For each task, the worker loads one engagement through the slow downstream service (~1 minute, owned by another team) and records the engagement's template version in the index.

The exercise asks for a fan-out from a publish. In the design ([`../docs/design.md`](../docs/design.md)) that fan-out is deliberately small: a publish never loads an engagement that is already indexed, so after the migration most publishes enqueue little or nothing. What a publish does make urgent is the set of engagements of the affected firms that nobody has loaded yet. `PlanPublishFanOutService` turns a publish event into tasks for exactly those, and `FanOutWorker` processes them ahead of the general backfill. The same worker runs the one-time backfill and, on lower-priority lanes, the sampled loads that check the index against reality.

## Layout

The code follows a hexagonal layout: the business operations in the middle, and everything that talks to the outside behind interfaces around them.

| Package | What is in it |
|---|---|
| `fanout.domain` | `Task`, `Lane`, `TemplateState`, `IndexEntry`, `WriteResult`. Holds the one business rule: the highest revision wins (`IndexEntry.resolveAgainst`). No dependencies. |
| `fanout.application` | The business operations, one interface and one implementation each: `IndexEngagementUseCase` / `IndexEngagementService` and `PlanPublishFanOutUseCase` / `PlanPublishFanOutService`, with the `RetryPolicy` they decide with. |
| `fanout.application.port` | What those operations need from the outside: `TaskQueue`, `TaskEnqueuer`, `EngagementIndex`, `EngagementCatalog`, `EngagementLoader`, `LoadServiceAccess`, `WorkerMetrics`. |
| `fanout.adapter.loadservice` | `GuardedLoadService`: the load service behind its limiter (`ConcurrencyLimiter`, `AdaptiveLimiter`), a Resilience4j circuit breaker set up in `LoadServiceCircuitBreaker`, a call timeout, and the slot kept for a while after a timeout. |
| `fanout.adapter.worker` | `FanOutWorker`, the loop that takes tasks from the queue and calls the use case. |
| `fanout.adapter.metrics` | `MicrometerWorkerMetrics`: one Micrometer counter per `Metric`, and gauges for the current limit, the calls in flight and whether the breaker is open. |
| `fanout.adapter.memory` | In-memory task queue and engagement index. They are what the tests run against. |

Dependencies point inwards: adapters know the application, the application knows the domain, and nothing in `application` or `domain` imports an adapter.

The limiter, the breaker and the timeout are not spread over the worker. They sit behind one port, `LoadServiceAccess`, which says what the business needs from the load service: is it available, reserve one call, load the engagement, release the call. How that is kept true is the adapter's concern.

```java
LoadServiceAccess guarded = new GuardedLoadService(loadService, limiter, breaker, config, metrics);
IndexEngagementUseCase indexEngagement = new IndexEngagementService(index, guarded, retryPolicy, config, metrics);
var worker = new FanOutWorker(queue, indexEngagement, guarded, config);
```

- `GuardedLoadService` does not call while the service is known to be down, stops waiting after the call timeout, and tells the breaker and the limiter how each call went.
- `IndexEngagementService` does the work of one task and answers with how it ended (a `Settlement`). It never touches the queue, so every decision can be tested without one.
- `FanOutWorker` is the loop: reserve a call, take a task, run the use case on a virtual thread, settle the task, release the call.

Outcomes are values, not exceptions. `LoadResult` (loaded, throttled, unavailable, transient failure, timed out, permanent failure) and `Settlement` (done, postponed, failed, dead-lettered) are sealed interfaces, and each `switch` over them is exhaustive: adding a new outcome does not compile until every place that decides has handled it.

Every collaborator that could be replaced is passed in through an interface: the queue, the index, the load service, the limiter, the retry policy, the use case and the metrics.

## Contracts

| Interface | Contract | In production |
|---|---|---|
| `TaskQueue` | At-least-once delivery. A delivery not settled within the visibility timeout comes back. `settle` takes one of four settlements: done, postponed (not counted), failed (counted), dead-lettered. | SQS, one queue per lane, plus a dead-letter queue. The adapter counts failed attempts itself and sets the visibility timeout (see Tradeoffs) |
| `TaskEnqueuer` | `enqueue` answers `ADDED`, or `DUPLICATE` when a task with the same `(jobId, engagementId)` is still in the queue. | SQS send, with the key as deduplication id where available |
| `EngagementLoader` | Blocking, read-only, slow. Answers with one `LoadResult`. | HTTP client of the load service |
| `EngagementIndex` | `putIfNewer` applies the domain rule atomically and says what happened: written, unchanged, stale ignored, drift corrected. | DynamoDB conditional write, in the transaction that moves the cohort counters |
| `EngagementCatalog` | Lists firms using a template and a firm's unindexed engagement ids, paged, without loading anything. | Two assumptions stated in the design |

## How the four concerns are handled

**Concurrency.** One virtual thread per load: a thread that waits a minute on I/O costs almost nothing, so the code stays blocking and readable. The worker takes a slot from the limiter *before* it takes a task from the queue, so it never holds a task it cannot start.

**Downstream capacity.** `AdaptiveLimiter` keeps calls in flight between a floor and a ceiling agreed with the owning team. It adds one after a full round of healthy calls and halves on throttling, timeouts or slow responses, at most once per cooldown (with one-minute calls, dozens fail together; that is one signal, not dozens). A Resilience4j circuit breaker stops all calls after a number of failures in a row and lets one probe through after a wait.

**Failure.** Each outcome has one path: a throttled call is postponed and not counted; a transient error or timeout is counted and retried with exponential backoff, spread at random by half of the wait up or down; a permanent error, or attempts used up, goes to the dead-letter queue with the reason. Throttling and an open breaker never count against a task, so an outage of the other team's service cannot dead-letter the backlog. A worker that dies mid-load settles nothing; the queue delivers the task again.

**Idempotency.** Three layers, each covering what the previous one cannot:
1. Enqueue dedupes by `(jobId, engagementId)`: a publish event delivered twice adds nothing.
2. Before loading, the worker checks the index. An engagement indexed by an earlier task, a duplicate delivery or an event from the engagement system is settled as done without a load. The slow call is paid once per engagement, not once per task.
3. The write is conditional on the revision, so a result that arrives late never overwrites a newer one written by the event consumer.

The result is stored before the task is settled. A crash between the two repeats the cheap check, not the expensive load.

## Logs

Metrics say how often something happened; logs say to which engagement and why. The code logs through `System.Logger` (part of the JDK, routed in production to whatever backend the service uses), and only what someone would act on: a retry scheduled, a failed index write or an unexpected error (WARNING, with the task and the stack trace), a dead-lettered task (ERROR, with the reason), the circuit changing state, the limit being halved, a publish planned. The job id is on every task line, so one publish can be followed from the plan to each load.

## Tradeoffs

- **No lease per engagement.** Two worker processes can load the same engagement at the same time if a task is delivered twice within one minute. It wastes one load and cannot corrupt anything, because the load is read-only and the write is conditional. A lease would add a second store round-trip and a lock-expiry problem to save a rare duplicate. Inside one process, the worker already refuses to load an engagement twice at once.
- **One worker instance per region.** The limiter lives in the memory of one process, so the ceiling agreed with the owning team holds only if one process makes the calls. One instance is enough: the work is waiting on I/O, and virtual threads make hundreds of waits cheap. If it dies, the tasks come back after the visibility timeout and its replacement continues. More instances would need a shared limit, which is a store and a failure mode this volume does not justify.
- **The worker counts failed attempts, not SQS.** SQS counts every receive, so its redrive policy would also count the tasks postponed because the load service was throttling or down, and a long outage would dead-letter the backlog. The adapter therefore keeps the failed attempts in a message attribute and moves a task to the dead-letter queue itself. The SQS redrive stays as a safety net with a high receive count.
- **A fixed visibility timeout of 5 minutes.** It has to be longer than the call timeout (150 s) plus the index write, or a task would be delivered again while it is still loading and the slow call would be paid twice. The cost: a task whose worker died waits up to 5 minutes before another try. Extending the timeout while a load is in flight would shorten that, for more moving parts.
- **The limiter is hand-written.** The breaker, the backoff waits and the counters come from libraries. For the limiter none fits: Resilience4j offers a fixed bulkhead, not an adaptive one, and the AIMD limit of Netflix concurrency-limits shrinks once per failed call. With one-minute calls, thirty that fail together would take the limit to the floor, where this one halves once.
- **Timeout cancels our wait, not their work.** After a timeout the service may still be loading the engagement. So a timeout lowers the limit, and the call keeps its slot for `slotHoldAfterTimeout` (60 s in the production values) before another call may start. Without that, the service could be working on up to twice the agreed ceiling. The cost is a slower restart after a burst of timeouts. The hold is a guess at how long the service keeps working; a cancel endpoint on their side would replace it.

## What the tests show

The tests are written to be read. Each class names its subject, each group names a situation, and each test says what must happen:

```
The fan-out worker
  when the load service goes down
    must stop calling it, lose no task, and finish the work once it is back
```

They run in the order they are written (`junit-platform.properties`), so a report reads top to bottom: the normal day first, then the ways of not paying for a load twice, then pressure, failures, an outage, and stopping. The worker tests run the real worker against the in-memory queue and index; only the load service is a fake, with loads of a few milliseconds instead of a minute. `PublishToIndexEndToEndTest` joins both operations: a publish event goes in, the planner fills the queue, the worker loads, and the index holds the answer.

## Not done

- AWS adapters, configuration loading, metrics export, a `main`. The queue and the index are in memory, which lets the tests simulate crashes, duplicates, outages and reordering in seconds; the contracts table says what each one maps to.
- Checkpointing in the planner. It restarts from the first firm after a crash, which is safe because enqueue is idempotent, but repeats catalog reads.
- Per-firm fairness on real SQS. The in-memory queue implements it; in production it needs fair queues or a scheduling table, to be decided with the platform team.
