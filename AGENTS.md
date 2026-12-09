# Working on this repository with coding agents

These rules apply to any coding agent, and to the engineer who directs it. They are short on purpose: what can be checked by a command is in `scripts/verify.sh`, not here.

## What this is

A design (`docs/design.md`) and a Java 21 worker (`fanout-worker/`) that record which template version each engagement is on, without loading engagements again. Read `fanout-worker/README.md` before changing code.

## Commands

| For | Command |
|---|---|
| Verify everything (about 6 seconds) | `scripts/verify.sh` |
| Turn on the commit gate, once per clone | `git config core.hooksPath .githooks` |

## Structure

- `fanout.domain`: values and the one business rule. Imports nothing else from the project.
- `fanout.application`: one interface and one implementation per business operation. `fanout.application.port`: what they need from outside.
- `fanout.adapter.*`: everything that talks to the outside. Nothing in `domain` or `application` imports an adapter.

`scripts/verify.sh` fails if these import rules are broken. It runs before every commit and on every push (`.github/workflows/verify.yml`).

## Definition of done

A task is done only when all of this is true, with the command output shown:

1. `scripts/verify.sh` passes.
2. Every new behaviour has a test named "must ... when ...", and it failed before the change.
3. The diff touches only what the task asked for.
4. The READMEs still describe the code: test count, package table, tradeoffs.

Never say "it works" without the output of a command that shows it.

## Working rules

- **Do not assume.** If a request can be read two ways, ask before writing code. Keep apart what the brief says, what you assume and what you infer.
- **Do not add.** The simplest change that meets the task. No abstraction for a single use, no new dependency without approval.
- **Do not splash.** Leave code, comments and formatting outside the task alone.
- **Do not fake.** If something could not be checked, say so in those words.
- Tests first. Never change a test to make it pass; if the test is wrong, say so.
- After two failed attempts at the same problem, stop and report what is known.
- List the decisions and their options before writing; the engineer decides.

## Invariants a change must not break

Each one has a test. A change that needs one of these tests edited is a design change, and needs the engineer's approval first.

| Invariant | Test |
|---|---|
| The highest revision wins; a late result never replaces a newer one | `IndexEntryTest`, `InMemoryEngagementIndexTest` |
| An engagement already indexed is not loaded again | `FanOutWorkerTest` |
| Calls to the load service never exceed the agreed ceiling, also after a timeout | `FanOutWorkerTest`, `AdaptiveLimiterTest` |
| Throttling and an outage never count as a failed attempt | `FanOutWorkerTest`, `LoadServiceCircuitBreakerTest` |
| A task is settled only after its result is stored | `FanOutWorkerTest` |

## Where an agent must not be trusted here

- Facts about systems it cannot see: what the engagement system emits, what the load service can take. These are marked as assumptions in the design; do not turn one into a fact.
- Prices and quotas. They need a price list.
- Legal or regulatory questions: withdrawn versions, residency of derived data. Ask.
- Its own statement that concurrent code is correct. Run the tests several times and say what is not tested.
- Numbers agreed with another team (the ceiling, the timeouts). They are inputs, never something to tune.

## Roles

Briefs for delegated work are in `agents/`: `explorer` (read-only questions), `implementer` (one task of an approved plan), `reviewer` (reads a diff without the author's reasoning).

## Style

English, plain ASCII. Methods say what they do (`get...`, `set...`, `is...`). Comments are short and say why. Collaborators are passed in through interfaces.
