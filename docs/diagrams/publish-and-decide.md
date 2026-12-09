# Publish in two phases, then a decision

![Publish and decide](publish-and-decide.svg)

The same content as Mermaid source, with more detail:

## Publish

```mermaid
sequenceDiagram
  autonumber
  participant CT as Content team
  participant P as Prepare (global)
  participant M as Model + checks
  participant G as Version graph (global)
  participant R as Region: update-status API
  participant U as User

  CT->>P: prepare v9
  P->>P: net diff from each version in use (5 to 9, 6 to 9, 7 to 9, 8 to 9)
  P->>M: describe each new diff entry
  M-->>P: descriptions + grounding verdicts
  alt a description fails its check
    P-->>CT: review this entry (nothing is visible to customers yet)
  end
  P-->>CT: ready, N engagements in M firms affected
  CT->>G: activate v9 (conditional write of the branch head, idempotent by publish id)
  G-->>R: replicated in about a second
  Note over R: No engagement is loaded and no per-firm row is written.<br/>Pending = cohorts whose version differs from the new head<br/>and that have not declined it.
  U->>R: open firm view
  R-->>U: pending / up to date / verifying, with the summary
```

## Decision on a stale index

```mermaid
sequenceDiagram
  autonumber
  participant U1 as User 1
  participant I as Index (copy)
  participant E as Engagement system (owner)
  participant U2 as User 2

  I-->>U1: E05 is on v5, offer 5 to 9
  U2->>E: apply v9 to E05
  E--)I: event "E05 on v9, revision 8" (still in flight)
  U1->>E: decline offer 5 to 9, expected version v5
  E->>E: real version is v9, not v5
  E-->>U1: rejected, current state returned (nothing written)
  E--)I: event arrives, revision 8 > 7, applied
```

## Withdrawal

```mermaid
flowchart LR
  W["Withdraw v9<br/>severity + optional replacement"] --> H["Head falls back to v8<br/>(or moves to replacement v10)"]
  H --> P1["Cohorts not on v9:<br/>target recomputed at read time"]
  H --> P2["Cohort on v9"]
  P2 -->|informational| N["Notice: uses a withdrawn version"]
  P2 -->|critical| A["Needs action:<br/>acknowledgement recorded before sign-off or export.<br/>Work is never blocked"]
```
