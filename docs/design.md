# Publish without loading: design

**Decision.** Publishing a template never loads an engagement. Each region keeps an *index* of the template version every engagement is on, fed by events from the engagement management system and grouped into *cohorts* (same firm, template, version, declined versions). Publishing moves one pointer; "pending" is derived when the customer reads. No model-written text is shown before it has passed verification.

**What the customer sees.**
- Three states per engagement: *pending*, *up to date*, *verifying*. Never "up to date" unless we know it.
- One offer at a time, to the latest version of the engagement's branch. A new publish replaces the offer.
- A summary of what would change, with the entries already declined marked as such.
- A firm-wide count per template, read from a handful of rows, for a firm of 40 engagements or of 40,000.

**What this asks of the engagement team.** The brief allows hooks or events on any action of the engagement management system. This design uses four, its largest dependency: (a) an event with a per-engagement revision on create, decide and rehydrate, through an outbox; (b) on a decision, compare the version the user expected with the real one; (c) keep the declined versions and the decision log; (d) check the acknowledgement of a critical withdrawal before sign-off or export.

Figures 1 to 4 are at the end; their sources are in [`diagrams/`](diagrams/). Part 2: [`../fanout-worker`](../fanout-worker/README.md).

## 1. Architecture and data ownership

| Data | Owner (source of truth) | Where |
|---|---|---|
| Template versions, content | Template DB (existing, unchanged) | Global |
| Version graph: parent, branch, published / withdrawn events, branch head | Template service | Global, replicated read-only; append-only |
| Change descriptions and summaries | Summary service (new) | Global, replicated; immutable |
| Engagement's template and version, declined versions, decision log | **Engagement management system (existing)** | Customer DB, in region. Always the authority |
| Engagement index and cohort counters | Update-status service (new) | DynamoDB, one table per region. Derived: it can be rebuilt |

**Boundary rule** (Figure 1). The index is a hint for display, never the authority. A decision carries the version the user believed the engagement was on and the offer id; the engagement system compares and rejects a mismatch. A stale index can cost a reload, never a wrong decision.

**Read path.** One query for the firm's cohort rows; for each, `target = head(branch of its version)`. It is *pending* only if `target` is newer than its version on that branch and not in its declined set. A cohort ahead of the head (it applied a version later withdrawn) is never offered a downgrade.

**Who is in a cohort** (Figure 2). A cohort row holds only a count. Membership lives on each engagement's index row, as its `cohortKey`; a secondary index lists the engagements of one cohort. An index row and the two counts it moves between change in one transaction.

**Residency.** Anything that says which firm has which engagements (index, cohorts, queues, logs) stays in the firm's region. Only template-derived data is global; the author's impact count leaves a region only as an aggregate. The model sees template diffs only, which the brief states are not firm-specific, so inference runs in one region (Amazon Bedrock).

## 2. Correctness and production evolution

**Version rules** (Figure 3 shows a publish and a decision). The brief states that a later version contains earlier changes ("v7, which contains v5's changes"): versions are cumulative along one branch, not across markets.
- *One offer per engagement*, to the latest non-withdrawn version of its branch, described by the net diff from its own version. The cost: a customer cannot take v7 and skip v8.
- *"Declined" pins that specific version.* Declining v5 does not suppress v7; the v7 summary marks the entries already declined in v5. The cost: that customer is asked again.
- *Withdrawal is an event with a severity*, not a deletion. The head moves back and pending offers retarget. Engagements already on the withdrawn version are never blocked and never offered the older one: *informational* shows a notice; *critical* asks for a recorded acknowledgement before sign-off or export. This favours customer productivity over forced compliance. Assumption: no regulatory duty to block.

**Unreliable event delivery.** Events leave the engagement system through a transactional outbox to SNS/SQS in region. The consumer applies an event only if its revision is higher than the stored one, so duplicates and reordering are harmless. A lost event is caught at decision time (the expected version does not match), on the next natural load (the rehydration event carries the truth), and by a weekly sample of loads compared with the index.

**Migration and backfill, with no maintenance window.**
1. Ship the hooks and the index dark. Every engagement created, decided or opened from now on indexes itself.
2. Measure coverage for two to four weeks, then backfill only what nobody opened, through the fan-out worker (Figure 4). Firms take turns, so the largest cannot starve the others.
3. Shadow period: every natural load compares index and reality. The mismatch rate is the gate.
4. Enable the UI firm by firm, smallest first, behind a flag.

An engagement not yet indexed shows **"verifying"**. Opening the list moves it to the front of the queue.

**Two-phase publish.** *Prepare*: compute diffs from each version in use, generate and verify descriptions, show the author the impact count. *Activate*: one conditional write of the branch head, idempotent by publish id, replicated to every region. The cost: publishing is no longer instant for the author, who waits for verification and fixes what fails.

**Failure recovery.** The index is rebuildable from events and loads; messages that fail repeatedly go to a dead-letter queue and are replayed. Worker failure modes are in its README.

## 3. Scale, cost and operations

**Why not load per publish.** 40 products x 52/12 is about **173 publishes/month**; an average product has 800,000 / 40 = 20,000 engagements. Loading them on every publish is 173 x 20,000 x 1 min, about **57,700 load-hours/month: 80 loads in flight around the clock**, on another team's service.

**What this design costs the load service.** Backfill: at most 800,000 x 1 min = **13,333 load-hours, once**, lasting 800,000 / N minutes (N = 50 gives 11.1 days). N is the ceiling agreed with the owning team (assumed 50). After that, ~1,000 sampled loads a month (17 load-hours).

**Monthly run cost** against an assumed **$X = USD 1,000**. Assumptions: 3 regions; at most 173 x 20,000 = 3.46 M decisions; ~20 rehydrations per engagement (16 M events plus 3.5 M decision events, about 20 M); ~30 diff entries per publish. List-price estimates, to be verified.

| Item | Arithmetic | USD |
|---|---|---|
| Events (SNS + SQS + Lambda) | 20 M events x ~4 requests x $0.40/M; 2 M batched invocations | 42 |
| DynamoDB | 16 M one-row writes + 3.5 M three-row transactions (6 units each) = 37 M write units at $1.25/M (46); 30 M reads at $0.25/M (8) | 54 |
| API (HTTP API + Lambda) | 13.5 M requests | 22 |
| Worker (Fargate x 3 regions) | Runs only when a queue has work. 54 in the backfill month | 5 |
| Inference | 173 x 30 = 5,190 new entries, + ~30 % that differ from an older version: about 6,750 descriptions, each verified. 20 M tokens in, 2 M out at an assumed $3 / $15 per M | 90 |
| CloudWatch and replication | 40 GB logs, 90 metrics, alarms, global-table writes | 60 |
| **Total** | | **about 275** (about 325 in the backfill month) |

Under 30 % of the budget. Cost follows events and decisions, not publishes. The scarce resource is the other team's capacity, not dollars.

**SLOs and signals.** *Freshness:* p99 from activation to "pending" visible for indexed engagements < 10 s. *Coverage:* share of engagements indexed, per firm. *Drift:* index/reality mismatches per 10,000 loads < 1. *Pipeline:* event lag p99 < 30 s; dead-letter depth 0. *Good neighbour:* throttle rate and breaker openings on the load service. *Summaries:* verification failure rate.

## 4. Summaries: generation and evaluation

**Unit: one description per diff entry**, keyed by a hash of the canonical entry (path, operation, before, after). An entry introduced in v8 is identical in v5 to v8 and v7 to v8 unless that path changed in between, so most descriptions are reused across customers. A written summary per version pair was rejected: thousands of new texts a month, each of which can be wrong.

**The model is used only where wording needs it.** Structural entries (added, removed, moved, renamed) get a fixed sentence built from the entry itself. Only changed content goes to the model. The cost table assumes every entry does.

**Evaluation, in layers.**
1. *By construction:* every diff entry has exactly one description and no sentence exists without an entry. An omitted change is impossible.
2. *Grounding:* identifiers, numbers and section names in the sentence must appear in the entry (deterministic); a second model call judges whether the sentence claims anything the entry does not support.
3. *Failure path:* a failed description goes to the content author during *prepare*, before any customer sees it.
4. *Over time:* a golden set written by content experts gates every prompt or model change; content teams review a weekly sample.

**March to November.** A summary record is immutable: entry hashes, description ids, model id, prompt version, verification results, timestamp. A decision-log entry stores the summary id, the offer (from, to), the user and the time. In November we can show the exact text displayed, the check it passed and who decided.

## 5. Tradeoffs, assumptions, and the requirement I would challenge

**Tradeoffs taken.**
- A derived index instead of asking the engagement store "which version": it adds drift to avoid a 60 s read. If the owning team can read the version without rehydration, the backfill disappears.
- DynamoDB with cohort counters instead of a relational table with `GROUP BY`, which would also work at this size: no fixed cost, against about $130 a month of instances in three regions.
- Decisions are per engagement; one decision for a whole cohort is the first addition after launch.

**Assumptions** (not stated in the brief). Engagement ids can be listed per firm, and firms per product, without loading engagements. The content workflow can take a *prepare* step before a version is visible. Load-service ceiling of 50 concurrent calls; 3 regions; $X = USD 1,000.

**The requirement I would challenge: "within seconds" for every engagement.** It is met for every indexed engagement, because publish is a pointer write, and cannot be met for one nobody has loaded: that takes 60 s of someone else's capacity. I would restate it: seconds for indexed engagements, a published coverage number per firm, and "verifying" for the rest. A false "up to date" costs more than a late "pending".

**Riskiest part: silent index drift.** An index that says "up to date" while an update is pending is invisible to the user and wrong in an audit file. Decision-time validation, natural loads and the sample bound it; the drift SLO gates each firm.

**Left out.** Applying updates; UI, notifications, authorisation; partial apply; moving an engagement between market branches; AWS adapters; failover of the global tables.

## Figures

**Figure 1.** Architecture: global template data above, the firm's region below.

![Architecture: global template data above, the firm's region below](diagrams/architecture.svg)

**Figure 2.** Each engagement's index row carries its cohort key; the cohort row holds only a count.

![Each engagement's index row carries its cohort key; the cohort row holds only a count](diagrams/cohort-membership.svg)

**Figure 3.** Two-phase publish, then a decision validated by the owner.

![Two-phase publish, then a decision validated by the owner](diagrams/publish-and-decide.svg)

**Figure 4.** What the fan-out worker does with one task.

![What the fan-out worker does with one task](diagrams/backfill-worker.svg)
