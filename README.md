# Publish without loading

Architecture design exercise: show customers which engagement files have a pending template update, with a human-readable summary of the change, within seconds of a publish.

**Decision.** Publishing a template never loads an engagement. Each region keeps an *index* of the template version every engagement is on, fed by events from the engagement management system and grouped into *cohorts* (same firm, template, version, declined versions). Publishing moves one pointer; "pending" is derived when the customer reads. No model-written text is shown before it has passed verification.

The full design, with its four figures: [`docs/design.md`](docs/design.md).

| Deliverable | Where |
|---|---|
| Part 1: design document | [`docs/design.md`](docs/design.md) |
| Diagrams (SVG, with text sources) | [`docs/diagrams/`](docs/diagrams/) |
| Part 2: fan-out worker (Java 21) and its README | [`fanout-worker/`](fanout-worker/README.md) |
| Harness for coding agents that change this code | [`AGENTS.md`](AGENTS.md), [`agents/`](agents/), [`scripts/verify.sh`](scripts/verify.sh) |

## Reading guide

Ten minutes are enough for the argument; the rest is evidence.

1. [`docs/design.md`](docs/design.md), sections 1 and 5: the design and what it trades.
2. [`fanout-worker/README.md`](fanout-worker/README.md), "How the four concerns are handled" and "Tradeoffs".
3. Three classes hold the logic of the worker: `IndexEngagementService` (what happens to one task), `GuardedLoadService` (how the other team's service is protected) and `AdaptiveLimiter`. The other classes are contracts, values and in-memory stand-ins.
4. `PublishToIndexEndToEndTest`: the whole path, from a publish event to the index.

## How this was built

The code and the documents were written with coding agents; the decisions are mine. I chose each tradeoff and cut what was out of proportion. That is why the scope is larger than four hours of typing would give, and why the repository carries its own harness ([`AGENTS.md`](AGENTS.md), [`scripts/verify.sh`](scripts/verify.sh)): it is how I would let agents keep changing this system.

## Run the code

```
cd fanout-worker
mvn test        # Java 21, Maven. 83 tests, about 4 seconds, no network
```

## Changing the code with coding agents

[`AGENTS.md`](AGENTS.md) holds the rules for any coding agent and for the engineer who directs it: the definition of done, the invariants a change must not break, and where an agent must not be trusted in this domain. What a command can check is not left to the rules:

```
scripts/verify.sh                        # import rules of the layout, plain-ASCII and key scan, tests
git config core.hooksPath .githooks      # once per clone: no commit unless verify passes
```

The same script runs on every push and pull request (`.github/workflows/verify.yml`).

## Where each point of the brief is answered

| Brief | Section of `docs/design.md` |
|---|---|
| Architecture and data ownership | Section 1 |
| Data residency | Section 1, "Residency" |
| Correctness; version branches, withdrawal, what "declined" pins, accumulated updates | Section 2, "Version rules" |
| Unreliable event delivery | Section 2 |
| Migration and backfill, no maintenance window | Section 2 |
| Failure recovery | Section 2; worker failures in `fanout-worker/README.md` |
| Scale and cost arithmetic against the given numbers | Section 3 |
| Observability and SLOs | Section 3 |
| Generation and evaluation of summaries; defending a summary months later | Section 4 |
| Tradeoffs and assumptions | Section 5 |
| The requirement I would challenge | Section 5 |
| Riskiest part; what was left out | Section 5 |
| Concurrency, failure, idempotency, downstream capacity (Part 2) | `fanout-worker/README.md` |

The monthly budget was not given in the brief. The design assumes USD 1,000 and shows the arithmetic, so it can be re-read against any other figure.
