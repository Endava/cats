---
hide_table_of_contents: true
---

# Anonymous Access Where Denied

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `AnonymousAccessWhereDeniedFuzzer` |
| **Description** | Second-phase access-policy oracle (WFC `307`, `SECURITY_IGNORE_ANONYMOUS`) that verifies removing credentials never grants `2XX` access to an operation that returned `401` or `403` to proven-valid credentials. |
| **Enabled by default?** | Yes (included in `security`, `compliance`, and `full` profiles) |
| **Expected result** | `401` or `403` (or `4XX`) |
| **Fuzzing logic** | Inspects the run's access outcome ledger after first-phase execution; whenever a proven-valid identity was denied (`401`/`403`) on an operation, replays that exact target anonymously (stripping all configured credentials) and confirms any `2XX` finding via replay. |
| **Conditions when this fuzzer will be skipped** | Operations where no proven-valid identity was denied with `401`/`403` during the run. |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` (`Protected endpoint accessible anonymously`, WFC `307`, `CONFIRMED` confidence — surfaces in `-b` blackbox mode) when anonymous access returns `2XX` on an operation that denied proven-valid credentials. |
