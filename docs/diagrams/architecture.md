# Architecture and data ownership

![Architecture](architecture.svg)

The same content as Mermaid source, with more detail:

Solid boxes marked *(existing)* are live systems the design builds on. Everything inside "Firm's region" holds customer data and never leaves the region.

```mermaid
flowchart TB
  subgraph GLOBAL["Global: template content, not firm-specific"]
    CT["Content team"]
    TDB[("Template DB<br/>(existing)")]
    PREP["Prepare<br/>diffs, descriptions, checks, impact count"]
    LLM["Bedrock model<br/>sees template diffs only"]
    SUM[("Descriptions and summaries<br/>immutable")]
    GRAPH[("Version graph and branch heads<br/>append-only events")]
    ACT["Activate<br/>one conditional write of the head"]
    CT -->|"writes version"| TDB
    CT -->|"1 prepare"| PREP
    PREP -->|"JSON diff"| TDB
    PREP --> LLM
    PREP --> SUM
    CT -->|"2 activate / withdraw"| ACT
    ACT --> GRAPH
  end

  subgraph REGION["Firm's region (EU, Canada, others): customer data"]
    EMS["Engagement management system<br/>(existing) owner of version and decisions"]
    LOAD["Slow load ~60 s<br/>(existing, other team)"]
    OUTBOX[("Outbox")]
    BUS["SNS / SQS"]
    CONS["Event consumer<br/>applies only higher revision"]
    IDX[("Engagement index + cohort counters<br/>DynamoDB, derived, rebuildable")]
    API["Update-status API"]
    UI["Firm and engagement views"]
    PLAN["Publish fan-out planner"]
    Q["Work queues<br/>interactive / publish / backfill / verify"]
    WORKER["Fan-out worker<br/>(Part 2)"]
    DLQ[("Dead-letter queue")]

    EMS -->|"create, decide, rehydrate"| OUTBOX --> BUS --> CONS --> IDX
    UI --> API --> IDX
    UI -->|"apply / decline + expected version"| EMS
    PLAN --> Q --> WORKER
    WORKER -->|"bounded, adaptive"| LOAD
    LOAD --- EMS
    WORKER -->|"conditional write"| IDX
    WORKER --> DLQ
  end

  GRAPH -.->|"replicated read-only"| API
  SUM -.->|"replicated read-only"| API
  ACT -.->|"publish event"| PLAN
```

## Index and cohort rows (one DynamoDB table per region)

| Row | Partition key | Sort key | Attributes |
|---|---|---|---|
| Index | `FIRM#<firmId>` | `ENG#<engagementId>` | templateId, version, declinedVersions, revision, cohortKey |
| Cohort | `FIRM#<firmId>` | `COH#<templateId>#<version>#<hash(declined)>` | count, declinedVersions |

- Sparse GSI on cohort rows: partition `TPL#<templateId>`, sort `<version>#FIRM#<firmId>`. Answers "which firms have engagements on template X" for the impact count and for backfill priority.
- GSI on index rows: partition `FIRM#<firmId>`, sort `cohortKey`. Lists the engagements of the pending cohorts.
- An index row and the two cohort counters it moves between change in one transaction, conditional on the revision.
