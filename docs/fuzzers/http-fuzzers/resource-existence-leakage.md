---
hide_table_of_contents: true
---

# Resource Existence Leakage

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `ResourceExistenceLeakageFuzzer` |
| **Description** | Second-phase access-policy oracle (WFC `304`, `SECURITY_EXISTENCE_LEAKAGE`) that verifies a `GET` item endpoint does not leak whether a protected resource exists by returning `403 Forbidden` for one identifier and `404 Not Found` for another under the same identity (RFC 9110 §15.5.4). |
| **Enabled by default?** | Yes (included in `security`, `compliance`, and `full` profiles) |
| **Expected result** | Consistent `404` (or consistent `403`) across inaccessible and nonexistent identifiers |
| **Fuzzing logic** | Uses either ledger-observed `403`/`404` pairs for the same identity or cross-identity resource IDs learned with multi-identity `--wfcAuth` / `--wfcAuthUsers`, then replays both identifiers as the same identity (excluding cases where the caller owns a reachable ancestor resource). |
| **Conditions when this fuzzer will be skipped** | Non-`GET` operations, non-item endpoints, or endpoints with no `403`/`404` leakage pair available. |
| **HTTP methods that will be skipped** | `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD`, `OPTIONS`, `TRACE` |
| **Reporting** | Reports `warn` (`Resource existence leaked via 403 vs 404`, WFC `304`) when the endpoint reliably distinguishes existing forbidden IDs (`403`) from missing IDs (`404`). |
