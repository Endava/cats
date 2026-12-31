---
hide_table_of_contents: true
---

# Head / Get Parity and Auth Bypass

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `HeadGetParityAndAuthBypassFuzzer` |
| **Description** | Probes documented `GET` endpoints with authenticated and unauthenticated `HEAD` requests (which `HttpMethodsFuzzer` skips) to detect verb-based authentication bypasses (`GET` `401`/`403` vs. unauthenticated `HEAD` `2XX`), non-empty `HEAD` response bodies (RFC 9110 §9.3.2), `HEAD` server crashes, and `HEAD` vs. `GET` `Content-Type` mismatches. |
| **Enabled by default?** | Yes (included in `security`, `compliance`, and `full` profiles) |
| **Expected result** | `4XX` or `2XX` with empty message body, consistent `Content-Type`, and matching authentication enforcement |
| **Fuzzing logic** | Sends one authenticated `HEAD` probe per documented `GET` path, and when credentials are configured, also sends an unauthenticated `HEAD` probe to verify `HEAD` does not bypass authentication enforced on `GET`. |
| **Conditions when this fuzzer will be skipped** | Non-`GET` operations or paths already tested in the current run. |
| **HTTP methods that will be skipped** | `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD`, `OPTIONS`, `TRACE` |
| **Reporting** | Reports `error` (`HEAD bypassed GET authentication`, WFC `928`, `CONFIRMED` in blackbox mode) when unauthenticated `HEAD` returns `2XX` while unauthenticated `GET` returned `401`/`403`; reports `HEAD response returned body` or `HEAD and GET Content-Type mismatch` (WFC `929`) on RFC 9110 §9.3.2 violations, and `Server error` on `5XX`. When the unauthenticated `GET` is rejected only through the [status from its body](/docs/advanced-topics/response-status-mapping), a `2XX` `HEAD` is reported as inconclusive (`info`). |
