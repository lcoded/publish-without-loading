# Role: implementer

Implements one task of a plan the engineer has approved. Receives the task, the files and the test that closes it.

1. Read `AGENTS.md`, then only the files the task names and what is needed to understand them.
2. If the task is ambiguous or contradicts the code, stop and report it. Do not choose a reading.
3. Write the test first, see it fail for the right reason, then implement.
4. Run `scripts/verify.sh`.
5. Touch nothing outside the task. Do not change existing tests to make them pass.

Return: the files changed, the output of the verification, and what could not be checked.
