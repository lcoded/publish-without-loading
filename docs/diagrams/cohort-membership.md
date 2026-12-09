# Who is in a cohort

Text source for [`cohort-membership.svg`](cohort-membership.svg). Firm F1, template T1, five engagements, three cohorts.

```mermaid
flowchart LR
  subgraph IDX["Index rows: one per engagement (membership lives here)"]
    E1["E1, v7, declined: none, cohortKey T1#v7#none"]
    E2["E2, v7, declined: none, cohortKey T1#v7#none"]
    E4["E4, v7, declined: v8, cohortKey T1#v7#v8"]
    E3["E3, v5, declined: none, cohortKey T1#v5#none"]
    E5["E5, v5, declined: none, cohortKey T1#v5#none"]
  end
  subgraph COH["Cohort rows: a count, no member list"]
    C1["T1#v7#none, count 2"]
    C2["T1#v7#v8, count 1"]
    C3["T1#v5#none, count 2"]
  end
  E1 -->|counted in| C1
  E2 -->|counted in| C1
  E4 -->|counted in| C2
  E3 -->|counted in| C3
  E5 -->|counted in| C3
```

1. **Firm view: how many?** Read the three cohort rows of F1 and compare each with the branch head (v8): 2 pending, 1 up to date (it declined v8), 2 pending. No engagement row is read.
2. **Open a cohort: which ones?** Query the index by firm F1 and `cohortKey = T1#v5#none`, through the secondary index on `cohortKey`: E3 and E5, one page at a time.
3. **E3 applies v8: it moves.** One transaction over three rows: E3 gets version v8 and `cohortKey T1#v8#none`; `T1#v5#none` goes from 2 to 1; `T1#v8#none` goes from 0 to 1. Row and counts cannot disagree.

Key layout: see [`architecture.md`](architecture.md).
