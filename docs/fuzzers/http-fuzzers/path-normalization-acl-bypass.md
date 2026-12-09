---
hide_table_of_contents: true
---

# Path Normalization ACL Bypass

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `PathNormalizationAclBypassFuzzer` |
| **Description** | Probes protected endpoints (verified to return `401`/`403` on the canonical path without credentials) using raw non-normalized request targets (`--path-as-is`: `/../`, `/%2e%2e/`, `/..;/`, `//`, trailing slash, and encoded slash) to detect gateway, reverse-proxy, and router path-normalization ACL bypasses. |
| **Enabled by default?** | Yes (included in `security`, `compliance`, and `full` profiles) |
| **Expected result** | `401`, `403`, `400`, or `404` |
| **Fuzzing logic** | Confirms the canonical unauthenticated request is rejected with `401`/`403`, then sends raw non-normalized request-target variants over the wire without client-side path canonicalization. |
| **Conditions when this fuzzer will be skipped** | Root/blank paths (`/`), endpoints that do not reject canonical unauthenticated requests with `401`/`403`, or operations already tested in the current run. |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` (`Path normalization ACL bypass`, WFC `927`, `CONFIRMED` in blackbox mode) when a non-canonical path variant returns `2XX` where the canonical path returned `401`/`403`, or `Server error` on `5XX`. Saved tests record the raw target and emit `curl --path-as-is` reproducers. |
