---
sidebar_position: 4
description: How to interpret CATS reports
---

# Interpreting Results

Open `cats-report/index.html` to review the run. Both HTML formats include
**All tests** and **Problems**.

## Problems

A problem groups errors and warnings that share the same oracle evidence. Each
problem lists its occurrences by operation and links to example tests. Review
the observed HTTP outcome and the server's example message. The masked pattern
used for grouping appears under **How these tests were grouped**. A pattern
can cover multiple responses, so use the linked test to inspect the full
exchange.

![The Problems view of a CATS HTML report with three grouped problems](img/cats_report_problems.png)

CATS persists the problem catalog, problem IDs, key version, `reportedResults`, `requestsAttempted`, ISO-8601 `timestamp`, active `profile`, and `contractOperations` in `cats-summary-report.json`. Test records hold `expectedResponseCodes` and `expectedOutcome` where an effective HTTP expectation is available. These fields reflect the oracle after configuration overrides. Older test evidence can display its saved expectation text. You can customize error-message masking, library stack-frame prefixes, ignored volatile JSON/XML fields, and generic catch-all error codes via the `fingerprinting:` section of [`cats.yml`](./project-config.md).

## HTML_JS

`HTML_JS` is the default report. **All tests** opens first and renders
progressively for large runs. Search and result filters operate on the complete
dataset. Open any test to review its scenario, expectation, verdict, and
request and response. Use the summary JSON for automated processing.

![The CATS HTML report dashboard with result totals, run health, scope, response codes, and failing paths](img/cats_report_dashboard.png)

:::tip
You can change `cats-report` to something else using the `-o` argument. `cats ... -o /tmp/reports` will write the CATS report in the `/tmp/reports` folder.
:::

:::note
Please note that Javascript might not play well with the CI servers. 
You may choose the non-JS version when embedding the report into a CI pipeline.
:::

Along with the summary from `index.html` each individual test will have a specific `TestXXX.html` page with more details. Large file uploads are linked from this page instead of being embedded in it. See [Reducing the report size](./filtering-reports.md#reducing-the-report-size) to write fewer pages.

:::tip
Individual tests are also written as JSON files. This is useful when you want to replay a test using `cats replay TestXXX`. 
Tests can be uploaded as test evidence and be later reproduced/verified.
:::

Understanding the `Result Reason` values:
- `Unexpected Exception` - reported as `error`; this indicates a possible bug in the service or a corner case that is not handled correctly by CATS
- `Not Matching Response Schema` - reported as a `warn`; this indicates that the service returns an expected response code and a response body, but the response body does not match the schema defined in the contract (validated using full OpenAPI 3.0/3.1 JSON Schema validation, including format assertions and `$ref` resolution, unless `--ignoreResponseBodyCheck` / `--ib` is set)
- `Undocumented Response Code` - reported as a `warn`; this indicates that the service returns an expected response code, but the response code is not documented in the contract
- `Unexpected Response Code` - reported as an `error`; this indicates a possible bug in the service - the response code is documented, but is not expected for this scenario
- `Unexpected Behaviour` - reported as an `error`; this indicates a possible bug in the service - the response code is neither documented nor expected for this scenario
- `Not Found` - reported as an `error` in order to force providing more context; this indicates that CATS needs additional business context in order to run successfully - you can do this using the `--refData` and/or `--urlParams` arguments
- `Response time exceeds max` - reported as an `error` if the `--maxResponseTimeInMs` is supplied and the response time exceeds this number
- `Response body truncated` - reported as `warn` when a response body exceeds `--maxResponseBytes` (default `10485760` bytes) and is truncated before body-dependent checks can complete
- `Rate limited` indicates that throttling exhausted the retry budget and prevented a conclusive verdict. See [Request pacing and rate limiting](running-cats.md#request-pacing-and-rate-limiting).
- `Call timeout exceeded` - reported as `error` when an HTTP call exceeds the configured `--callTimeout` budget (response code `959`)
- `Response content type not matching the contract` - reported as `warn` if the content type received in response does not match the one defined in the contract for the received http response code
- `Error details leak` - reported as `error` if the response body contains sensitive information
- `Not Implemented` - reported as `warn` if response code is `501`
- `Mass Assignment vulnerability detected` - reported as `error` if the service allows mass assignment (including `ReadOnlyFieldsMassAssignmentFuzzer` when a `readOnly: true` field sent in a write request is accepted and reflected)
- `Path traversal vulnerability detected` - reported as `error` by `PathTraversalInStringFieldsFuzzer` when a response discloses local file content (such as `/etc/passwd`, `win.ini`, or `/proc/self/environ`) or leaks unmasked filesystem exception paths
- `HTTP method override accepted` - reported as `error` by `HttpMethodOverrideTunnelingFuzzer` when a `POST` carrying an HTTP method-override header (`X-HTTP-Method-Override`, `X-Method-Override`, `X-HTTP-Method`) executes an undocumented verb such as `DELETE`
- `Inconsistent arithmetic total accepted` - reported as `error` by `ArithmeticTotalMismatchFieldsFuzzer` when a write request with a contradicting total (such as `unitPrice * quantity != totalAmount`) is accepted with `2XX` and reflects the tampered total
- `Path and body ID mismatch accepted` - reported as `error` by `PathBodyIdMismatchFuzzer` when a write request whose top-level body identifier contradicts the URL `{path}` identifier is accepted with `2XX` and reflects the mismatched body identifier
- `PATCH wiped omitted optional fields` - reported as `warn` by `PatchOmittedFieldsClobberFuzzer` when a partial `PATCH` omitting a previously populated optional field causes that field to become `null`, blank, or missing on a subsequent `GET`
- `Pagination limit ignored` - reported as `warn` by `PaginationLimitHonoredFuzzer` when a `GET` collection request specifying `limit=1` (or `size=1` / `pageSize=1` / `per_page=1`) returns more than `1` item
- `Server error with injection payload` - reported as `error` if the service returns a server error for an injection payload
- `SSRF payload reflected in response` - reported as `error` if the service is vulnerable to SSRF attacks
- `Cloud metadata service accessed` - reported as `error` if the service leaks cloud metadata
- `File content exposed via SSRF` - reported as `error` if the service leaks file content via SSRF
- `Sensitive data leak` - reported as `error` if the service leaks sensitive data
- `Network error reveals SSRF attempt` - reported as `error` if the service is vulnerable to SSRF attacks
- `DNS resolution error reveals SSRF attempt` - reported as `error` if the service is vulnerable to SSRF attacks
- `HTTP client error reveals SSRF attempt` - reported as `error` if the service is vulnerable to SSRF attacks
- `Internal target reflected in response` - reported as `error` if the service is vulnerable to SSRF attacks
- `Missing recommended security headers` - reported as `error` if the http response does not have the recommended security headers
- `Missing response headers` - reported as `error` if the http response does not contain all the headers defined in the contract
- `Heuristic IDOR signal detected` - reported as `error` when a request with a modified identifier returns `2XX` and the response contains the alternative identifier
- `Server error with IDOR payload` - reported as `error` if the service returns `5XX` for an IDOR payload
- `WriteOnly fields exposed in response` - reported as `error` by `SensitiveDataExposureFuzzer` when a response contains fields marked `writeOnly` in the OpenAPI contract
- `Sensitive data exposed in response` - reported as `warn` by `SensitiveDataExposureFuzzer` when a response contains undeclared fields with sensitive names (such as `password`, `secret`, or `apiKey`) and unmasked values
- `Read broken after fuzzing` - reported as `error` by `CheckReadsStillWorkFuzzer` when an operation that returned `2XX` for unmodified requests earlier in the run returns a `5XX` server error after the path was fuzzed
- `PUT retry caused server error`, `PUT retry rejected`, `PUT retry broke resource read`, `PUT is not idempotent` - reported by `PutIdempotencyFuzzer` when repeating an identical `PUT` fails or changes stable resource state
- `Possible update/read inconsistency` - reported as `warn` by `UpdateReadConsistencyFuzzer` when writable primitive fields sent in a successful `PUT`/`PATCH` differ on a subsequent `GET`
- `Stale If-Match accepted`, `Stale If-Match caused server error`, `Conditional GET ignored`, `Conditional GET caused server error` - reported by `ConditionalEtagFuzzer` when `If-None-Match` or stale `If-Match` preconditions are ignored or cause `5XX` errors
- `Created resource unavailable` - reported as `warn` by `CreatedResourceLocationFuzzer` when a `POST` `201` `Location` returns `404` or `410` on `GET`
- `Potential cross-parent resource exposure`, `Cross-parent request caused server error` - reported by `CrossParentResourceIsolationFuzzer` when a child resource is exposed or causes `5XX` under a swapped parent ID
- `204/205 response with content` - passive RFC 9110 §15.3.5/§15.3.6 check reporting `204 No Content` or `205 Reset Content` responses that declare a non-zero `Content-Length` or include a response body (WFC `105`/`111`)
- `HEAD bypassed GET authentication`, `HEAD response returned body`, `HEAD and GET Content-Type mismatch` - reported by `HeadGetParityAndAuthBypassFuzzer` (WFC `928`/`929`) when unauthenticated `HEAD` bypasses `GET` auth or violates RFC 9110 §9.3.2
- `Path normalization ACL bypass` - reported as `error` by `PathNormalizationAclBypassFuzzer` (WFC `927`) when a raw non-canonical path variant (`/../`, `/%2e%2e/`, `/..;/`, `//`, etc.) returns `2XX` while the canonical path returned `401`/`403`
- `Resource existence leaked via 403 vs 404` (WFC `304`, `warn`), `Authenticated user rejected as anonymous` (WFC `305`, `warn`), `Protected endpoint accessible anonymously` (WFC `307`, `CONFIRMED` `error`) - reported by the second-phase access-policy oracles (`ResourceExistenceLeakageFuzzer`, `AuthenticatedRejectedAsAnonymousFuzzer`, `AnonymousAccessWhereDeniedFuzzer`)
- `Undocumented path is accessible` - reported by opt-in Wave 5 (`--inferUndocumentedPaths`, WFC `310`) when a live undocumented partial/ancestor or previous-version shadow endpoint passes soft-404 canary checks
- `Redirect loop detected` (WFC `930`, `error`) and `Max redirects exceeded` (`warn`) - reported when opt-in `--followRedirects` / `--maxRedirects` hits a redirect cycle or exhausts the hop budget; full hop chains (`redirectChain`) are recorded in test details and HAR 1.2 archives
- `Inconclusive: the API reports its status in the response body, which HEAD responses do not have` - reported as `info` when [response status mapping](../advanced-topics/response-status-mapping.md) is configured and a `HEAD` request which should be rejected returns `2XX`
- `Empty reply from server`, `Connection refused`, `Read timeout`, `Write timeout`, `Connection timeout`, `HTTP protocol exception`, `Connection reset` - explicit I/O error reasons corresponding to `9XX` communication codes

The following example shows the result, request, and response sections of an individual test page.

![A CATS test page showing the result details, the request payload, and the API response](img/cats_report_test_details.png)

You can generate multiple report formats in a single run by passing a comma-separated list to `--reportFormat` (for example `--reportFormat HTML_JS,JUNIT,SARIF,HAR,WFC_REPORT`).

## HTML_ONLY

`HTML_ONLY` provides a pre-rendered test table and Problems view without
JavaScript filtering or sorting.

## JUNIT
CATS supports [JUnit XML](https://llg.cubic.org/docs/junit/) output (`junit.xml` in the report folder, UTF-8 encoded with XML 1.0 character sanitization and locale-independent dot-decimal durations). The output contains one `<testsuite>` per fuzzer, and each executed test is recorded as `<testcase name="TestN - METHOD /path">` (omitting the HTTP method for offline contract linters):

- CATS `error` results with `5XX` server crashes or `9XX` transport/I/O errors (and non-positive status codes) are mapped as JUnit `<error type="SERVER_ERROR_5XX|TRANSPORT_ERROR" ...>`
- All other CATS `error` results (contract, validation, security, performance, assertion, and offline linter failures) are mapped as JUnit `<failure type="..." ...>` with semantic types (`CONTRACT_LINT`, security finding types such as `SQL_INJECTION` / `XSS` / `SSRF`, `SCHEMA_VALIDATION_FAILURE`, `UNEXPECTED_RESPONSE_CODE`, `UNEXPECTED_BEHAVIOUR`, `PERFORMANCE_THRESHOLD_EXCEEDED`, `ASSERTION_FAILURE`)
- CATS `warn` results are mapped as JUnit `<skipped type="warning" message="WARN - <reason>">` so CI JUnit viewers show warning reasons in collapsed views

Individual `Test*.json` files are also written alongside `junit.xml`, unless `--summaryOnly` is used. `cats lint` does not write them by default.

## SARIF
`SARIF` generates an OASIS **SARIF 2.1.0** file (`cats-report.sarif`) containing error and warning findings with deduplicated rules, WFC/OWASP tags, `security-severity` scores, `ProblemKey`-backed `partialFingerprints` (`primaryLocationLineHash`) and `properties.problemId`, OpenAPI specification line/column locations (with RFC 3986 artifact URIs), and secret redaction across messages (including runtime-captured sensitive header/query/body values). Upload `cats-report.sarif` directly to GitHub Code Scanning or any SARIF-compatible security/CI platform.

## HAR
`HAR` streams a spec-compliant **HTTP Archive 1.2** file (`cats-report.har`) in constant memory from the `Test*.json` exchanges (skipping offline contract-linter tests with no live HTTP call), masking sensitive headers, cookies, URLs, JSON bodies, and form bodies while preserving non-string JSON types. You can also export selected saved tests offline into a HAR archive using `cats replay Test12 --exportHar reproducer.har` (combinable with `--exportFlow` in a single invocation).

## WFC_REPORT
`WFC_REPORT` generates a standardized Web Fuzzing Commons `report.json` file in the report directory, mapping CATS findings to official WFC `DefinedFaultCategory` constants and `CatsWfcFaultCategory` sub-categories, suitable for cross-fuzzer benchmarking and WFC-compatible tooling. When an OpenAPI contract is available, WFC endpoint IDs and coverage use its declared operations. Eligible faults from synthetic methods can be attributed to a declared operation on the same path. See the [16.0.0 migration guide](../upgrading-to-16.md#wfc-exports) for changed category IDs.

WFC also checks observed `401` and `403` responses against the operation's
declared security and response codes. For HTTP `500`, fault context can use
a normalized error template extracted from the structured response body.

:::tip
If you want to have history for CATS runs you can use the `--timestampReports` argument. This will create sub-folders for each run within the `cats-reports` folder with the corresponding timestamp.
:::

## Triaging Reports & Verifying Fixes (`cats triage`)

Run `cats triage` (aliases `diagnose`, `doctor`) to review persisted problems, export remediation artifacts, or verify fixes. Triage focuses on **error** problems by default; pass `--includeWarnings` to include warnings as well.

```bash
# Review error problems and export remediation artifacts
# (`--exportContractPatch` writes OpenAPI Overlay 1.0.0 covering undocumented status codes,
# response Content-Types, and with `--includeResponseFields` undeclared top-level 2XX properties)
cats triage -r cats-report -c openapi.yml \
  --exportRefData refData.yml \
  --exportCorrelations correlations.yml \
  --exportContractPatch contract-overlay.yml \
  --includeResponseFields \
  --exportReproducers reproducers.sh

# Include warnings as well, or output JSON to stdout
cats triage -r cats-report --includeWarnings -j

# Replay one representative request per occurrence against the live server
export Authorization='Bearer eyJ...'
cats triage -r cats-report --verify -s http://localhost:8080
```

Triage presents observations and the next check based on recorded evidence.
Live verification reports `FIXED`, `STILL_FAILING`, or `INCONCLUSIVE`.
With `--verify`, an unresolved server-error occurrence produces exit code `1`.
Use `--showReproducers` to print full `curl` commands in the console. JSON
(`-j`) and `--exportReproducers` include those commands by default.

Keep the summary and referenced `Test*.json` files together. Triage rejects
incompatible or incomplete reports with exit code `2` and returns exit code `3`
on I/O or internal execution errors.

Triage needs the `Test*.json` files, so it cannot use reports created with
`--summaryOnly`. For `cats lint` reports, include these files by running
`cats lint` with `--reportFormat HTML_JS,HAR`.

For APIs which return the real status in the response body, `--verify` uses the
field recorded in the report. See [Response Status Mapping](../advanced-topics/response-status-mapping.md#replay-and-triage).

:::tip Keep successful exchanges and warnings when collecting evidence
Retain `2XX` producer exchanges for `--exportRefData` and stateful replay.
Run in ordinary reporting mode and omit `--srs`, `--srw`, and `-k` when you
need the full evidence for triage.
:::

## Execution summary

Recent reports also include the active fuzzer profile (`--profile`), configured
quality-gate status, stop-condition status, redirect configuration, a **Volatile Fields** section listing response JSON paths passively detected as non-deterministic across identical reads (also stored in `cats-summary-report.json` under `volatileFields`), and execution summaries. A run can
stop before all generated tests are executed because of `--stopAfterTests`,
`--stopAfterErrors`, `--stopAfterTimeInSec`, `--stopAfterConsecutiveUnavailable`,
or cancellation (`Ctrl+C` or `SIGTERM`); tests already executed remain included in the summary.
