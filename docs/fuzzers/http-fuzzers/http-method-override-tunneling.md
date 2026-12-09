---
hide_table_of_contents: true
---

# HTTP Method Override Tunneling

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `HttpMethodOverrideTunnelingFuzzer` |
| **Log Key** | **HMOTF** |
| **Description** | Sends documented `POST` requests (and documented `GET`/`HEAD` requests when mutating verbs exist on the same path) carrying HTTP method-override headers (`X-HTTP-Method-Override`, `X-Method-Override`, `X-HTTP-Method`) set to an undocumented or mutating verb to detect OWASP API5:2023 HTTP verb tunneling and method-override filter crashes. |
| **Enabled by default?** | Yes (included in `security`, `compliance`, `ci`, `crash`, and `full` profiles) |
| **Expected result** | `4XX` or `2XX` (executed as the documented method, never dispatched to the overridden verb) |
| **Fuzzing logic** | For each path supporting `POST`, selects an undocumented HTTP verb (preferring `DELETE`, `PUT`, `PATCH`, or `CATS_OVERRIDE`); for documented `GET`/`HEAD` endpoints on paths that also declare mutating verbs, probes method-override headers targeting those mutating verbs (`X-HTTP-Method-Override`, `X-Method-Override`, `X-HTTP-Method`). |
| **Conditions when this fuzzer will be skipped** | Operations other than `POST`, or `GET`/`HEAD` on paths without mutating verbs, or operations already tested in the current run. |
| **HTTP methods that will be skipped** | `PUT`, `PATCH`, `DELETE`, `OPTIONS`, `TRACE` |
| **Reporting** | Reports `error` (`HTTP method override accepted`) if a `POST` with `X-*-Method-Override: DELETE` returns `204 No Content` on a path where `DELETE` is undocumented, or `Server error` on `5XX`. |
