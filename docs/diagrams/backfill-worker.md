# Fan-out worker

![Fan-out worker](backfill-worker.svg)

The same content as Mermaid source, with more detail:

## What happens to one task

```mermaid
flowchart TD
  POLL["Take a slot from the limiter,<br/>then poll the highest lane with work"] --> DUP{"Same engagement already<br/>loading in this worker?"}
  DUP -->|yes| LATER1["Put back, short delay, not counted"]
  DUP -->|no| KNOWN{"Already in the index?<br/>(skipped for verify tasks)"}
  KNOWN -->|yes| ACK1["Acknowledge. No load."]
  KNOWN -->|no| BRK{"Circuit breaker<br/>allows a call?"}
  BRK -->|no| LATER2["Put back until it may close, not counted"]
  BRK -->|yes| LOAD["Load engagement (~60 s, with timeout)"]
  LOAD -->|ok| WRITE["Write index if revision is not older"]
  WRITE --> ACK2["Acknowledge"]
  LOAD -->|throttled| T["Halve the limit.<br/>Put back, not counted"]
  LOAD -->|timeout| TO["Halve the limit.<br/>Keep the slot for a while:<br/>the service may still be working.<br/>Counted failure"]
  LOAD -->|transient error| TR["Counted failure"]
  LOAD -->|permanent error| DLQ["Dead-letter with reason"]
  TO --> MAX{"Attempts used up?"}
  TR --> MAX
  MAX -->|no| RETRY["Put back with exponential backoff and jitter"]
  MAX -->|yes| DLQ
```

## Circuit breaker

```mermaid
stateDiagram-v2
  [*] --> CLOSED
  CLOSED --> OPEN: N failures in a row
  OPEN --> HALF_OPEN: wait elapsed, one probe allowed
  HALF_OPEN --> CLOSED: probe succeeds
  HALF_OPEN --> OPEN: probe fails
```

## Lanes

| Lane | Filled by | Why it is urgent |
|---|---|---|
| INTERACTIVE | A user opening a list that contains unindexed engagements | Someone is waiting |
| PUBLISH | The planner, on each publish, for firms that use that product | A decision is now due |
| BACKFILL | The initial migration | Has to happen once |
| VERIFY | Weekly sample of indexed engagements | Measures drift |

Inside a lane, firms take turns: one task per firm per round.
