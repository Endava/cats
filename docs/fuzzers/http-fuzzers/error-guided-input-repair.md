---
hide_table_of_contents: true
---

# Error-Guided Input Repair

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `ErrorGuidedInputRepairFuzzer` |
| **Description** | Coverage-seeding fuzzer that repairs operations whose unmodified requests have not yet returned `2XX`, using error-body feedback, simultaneous unconstrained-string domain projection, and ddmin-style optional-field partitioning. |
| **Enabled by default?** | Yes (included in `coverage` and `full` profiles) |
| **Expected result** | `2XX` (discovery probe; non-`2XX` probes are reported as informational so repair attempts do not create false-positive errors) |
| **Fuzzing logic** | Runs during Wave 2 (`Coverage`) only on operations that have not yet succeeded with an unmodified request. Captures error-body hints from prior failures (`ErrorResponseHintExtractor`), plans bounded repair payloads (`InputRepairPlanner`, capped at 12 probes per operation including hill-climbing, domain projection, and optional-field subset partitioning), and records any newly discovered `2XX` baseline and resources into `RuntimeResourcePool` for downstream operations. |
| **Conditions when this fuzzer will be skipped** | Operations that have already succeeded with an unmodified `2XX` request, or operations with no eligible repair probes. |
| **HTTP methods that will be skipped** | `DELETE`, `HEAD`, `OPTIONS`, `TRACE` |
| **Reporting** | Records newly discovered `2XX` baselines as `success` (seeding `RuntimeResourcePool`); reports `5XX` server faults as `error` and unsuccessful `4XX` repair attempts as `info`. |
