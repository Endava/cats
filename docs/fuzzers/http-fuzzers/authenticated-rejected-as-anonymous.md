---
hide_table_of_contents: true
---

# Authenticated Rejected As Anonymous

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `AuthenticatedRejectedAsAnonymousFuzzer` |
| **Description** | Second-phase access-policy oracle (WFC `305`, `SECURITY_NOT_RECOGNIZED_AUTHENTICATED`) that verifies a request carrying proven-valid credentials is not answered with `401 Unauthorized` instead of `403 Forbidden` (RFC 9110 §15.5.2). |
| **Enabled by default?** | Yes (included in `security`, `compliance`, `ci`, and `full` profiles) |
| **Expected result** | `403` (or `2XX` / non-`401` `4XX`) |
| **Fuzzing logic** | When a proven-valid identity observed `401` on a non-login endpoint while succeeding (`2XX`) on another protected operation, replays both to confirm the credentials remain valid and checks whether the target still responds with `401 Unauthorized`. |
| **Conditions when this fuzzer will be skipped** | Login endpoints, or operations where no proven-valid identity observed `401`. |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `warn` (`Authenticated user rejected as anonymous`, WFC `305`) when confirmed valid credentials receive `401 Unauthorized` instead of `403 Forbidden`. |
