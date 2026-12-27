---
name: cats-triage-results
description: "Triage the problems of CATS test reports per operation (evidence-based category, observation, next check), mine working --refData from 2XX responses, synthesize --correlations rules, generate OpenAPI contract patches, replay failing tests, verify fixes live (--verify), and compare reports against a baseline."
argument-hint: "[-r cats-report] [-s <server-url>]"
allowed-tools:
  - read
  - edit
  - grep
  - glob
  - exec
triggers:
  - user
  - model
---

# CATS — Report Triage, Live Fix Verification, Replay & Baseline Diffing

Use this skill after any `cats`, `cats run`, `cats random`, or `cats template` execution to turn hundreds of `Test*.json` files into a short list of problems, ready-to-use configuration files, and verified code fixes.

**Vocabulary (the same in the HTML report, `cats-summary-report.json` and `cats triage`):**
- A **problem** is a set of failing tests with the same problem key: what the check judged, never the response body by default. Its `problemId` (8 hex characters) is the same in the HTML card footer, the summary JSON (`problems[].id`, `testCases[].problemId`) and triage. Problems span operations.
- An **occurrence** is one problem on one operation (`METHOD path`). Triage classifies and remediates occurrences.
- **Kinds** (`problems[].kind`), first match wins:
  - `SERVER_ERROR`: any `5XX`, keyed by the server message whatever the result reason (the reasons are listed).
  - `ERROR_MESSAGE`: a `4XX` rejection, keyed by the verdict and the server message (`Unexpected response code: N` and `Unexpected behaviour N` are one verdict).
  - `RESPONSE_VIOLATION`: the response breaks a rule. Schema mismatches are keyed by the declared response schema (`$ref` name, or `METHOD path status` when inline) with the validator messages as `variants`; content type, missing headers, error leaks, sensitive data and writeOnly exposure by the violation.
  - `STATUS_CODE`: the status code is the finding (`Undocumented response code`, `Not implemented`, Allow-header checks), keyed by reason and status, with the server messages as `variants`.
  - `ACCEPTED_REQUEST`: a `2XX` where the fuzzer expected a rejection (an unexpected `3XX` is a `STATUS_CODE` finding), keyed by verdict, status family and fuzzer. The body is evidence (`evidence.details`, `evidence.confidence` of the most confident test), never identity.
  - `NO_RESPONSE`: I/O errors, `9XX` pseudo statuses and contract linter results.
- `errorTemplate`/`errorTemplateId` is the **server message**, and only exists for `SERVER_ERROR` and `ERROR_MESSAGE` problems (and as `STATUS_CODE` variants). A `2XX`/`3XX` test never has one. Tests keep only `errorTemplateId`. The problem stores the learned pattern and each message-based occurrence stores its masked, pre-learning `messageVariants` (`message`, `code`, `frame`, `testIds`, `fuzzers`, `level`, `field`). Each test summary stores a `requestFingerprint` used as comparison evidence.
- Readers must check `problemKeyVersion` (currently `1`); triage rejects other versions with exit code `2`.

---

## 1. Review Problems & Export Investigation Artifacts (`cats triage`)

Reports generated with `-b` contain 5XX except 501 plus high-severity security findings with explicit `CONFIRMED` confidence, CATS's highest level. Automated confirmation remains heuristic. `FIRM`, `TENTATIVE` and unassessed findings are suppressed even if normally errors or strict-promoted warnings. Keyword matches alone cannot promote a security finding. Explicit ignores still apply; exceptional-response, response-time and server-error leak handling remain. `-b -k` omits suppressed results and ordinary successes. Run without `-b` for all findings and use an unfiltered run before `--exportRefData`. Counts/CI gates can change; the former code filter remains available as `-i 2xx,4xx,501` without `-b`. Blackbox uses CATS security types independently of WFC codes. Findings without a matching standard WFC category use tool-specific exports: SSTI `913 CATS_SSTI`, XXE `914 CATS_XXE`, and path traversal `915 CATS_PATH_TRAVERSAL`; their confidence requirement is unchanged.

Run `cats triage` on the report folder (default `cats-report`):
```bash
cats triage -r cats-report -c <spec> -j \
  --exportRefData refData.yml \
  --exportCorrelations correlations.yml \
  --exportContractPatch contract-patch.yml \
  --exportReproducers reproducers.sh
```
*(Only error test cases are triaged by default. Add `--includeWarnings` to include warning problems too.)*

Console output omits full curl commands by default. Add `--showReproducers` to include them, or use
`--exportReproducers reproducers.sh` to write them separately. JSON always includes `curlReproducer`.
The console's grouping-reduction percentage measures how much tests were grouped, not verified removal of false positives.

The JSON is `problems[]` (in report rank order: errors first, then crashes, specific accepted-input findings, rejections, response violations, status codes, generic accepted input) → `occurrences[]`, each with `category`, `severityRank`, `diagnosis`, `remediation`, `fields`, `fuzzers`, `messages` (distinct masked server messages or schema violations of the triaged tests), `comparisonKeys` (un-pooled canonical comparison keys of the triaged tests), `sampleTestIds`, `sample`, `curlReproducer`, `attribution` and, with `--verify`, `verificationStatus` / `verifiedStatusCode` / `verificationNote`. An occurrence takes the category of most of its tests; its representative (reproducer, `--verify`) is the lowest-numbered test of that category. `sample` contains the representative `testId`, actual `statusCode`, exact `expectedResponseCodes`, recorded `confidence` (when present), and bounded `evidence`. It is also the first entry of `sampleTestIds`, so the observation, curl and verification refer to the same request. The expectations describe that sample, not every test in the occurrence. Schema evidence prioritizes the validator errors; legacy XSS advice is omitted from the evidence excerpt while the original test details remain in `Test*.json`. `totalProblems` and `totalOccurrences` give the size of the work list.

**Filtered reports:** triage still analyzes retained errors and warnings when a run used `--srs` (`--skipReportingForSuccess`).
Successful `2XX` exchanges are needed for `--exportRefData` and successful setup steps in `cats replay --stateful`;
`--srw` (`--skipReportingForWarning`) additionally removes warning findings, and `-k` removes ignored outcomes.
Re-run without the relevant filters when those omitted results are needed for mining, replay setup or comparison coverage.

Triage requires the `Test*.json` evidence referenced by the summary and its problems. `cats lint` does not write these files by default; add `--reportFormat HTML_JS,HAR` to lint when its report must be triaged. Reports created with `--summaryOnly` do not have them either, so they can only be compared. Missing, unreadable or incomplete referenced files give exit code `2` before replay or export; copy the complete report or re-run CATS. Deliberately omitted results (`--srs`, `--srw`, `-k`) are not missing evidence when they are absent from the summary too.

**Interpretation:** the console labels `Observed`, `Evidence` and `Next check` distinguish recorded failures from root-cause hypotheses. New triage categories do not change the persisted problem kind, id, verdict or WFC fault. `501` is `METHOD_NOT_IMPLEMENTED_501`, not evidence of a process crash. `TRANSPORT_FAILURE` uses CATS pseudo codes, not HTTP statuses. Rate limiting and truncated captures receive execution/capture advice. Recorded content-type, response-schema and missing-header checks take precedence over auth guesses. Unexpected `401`/`403` can indicate credentials, permissions or gateway policy; an expected rejection is not automatically an auth configuration gap.

Security signals use `SECURITY_REVIEW` unless the detector already recorded `CONFIRMED`, in which case the category is `CONFIRMED_SECURITY_FINDING`. No confidence is promoted. XSS acceptance/reflection alone does not prove execution: inspect the consuming browser context and output encoding. A status-only `--verify` replay cannot prove a security or response-validation fix, or establish a verdict for an execution/capture limitation; these return `INCONCLUSIVE` with a specific re-run recommendation. The JSON field `groupingReductionPercent` measures grouping compression only. Console lists are bounded; JSON retains the full fields and fuzzer lists.

**Access-policy oracles (WFC 304 / 305 / 307):**
- **`Resource existence leaked via 403 vs 404`** (WFC `304`, warning): a `GET` item endpoint answered `403` for one identifier and `404` for another with the same identity (and the caller does not own a reachable ancestor resource). Per RFC 9110 §15.5.4, return `404` consistently when hiding resource existence.
- **`Authenticated user rejected as anonymous`** (WFC `305`, warning): proven-valid credentials received `401 Unauthorized` on an endpoint while succeeding (`2XX`) on another protected endpoint after confirmation replay. Return `403 Forbidden` for authorization denials of authenticated callers (RFC 9110 §15.5.2).
- **`Protected endpoint accessible anonymously`** (WFC `307`, `CONFIRMED` error, surfaces in `-b` blackbox mode): an endpoint that denied proven-valid credentials with `401`/`403` returned `2XX` when credentials were removed (confirmed via replay). Enforce authentication on anonymous requests even if the OpenAPI spec omitted a `security` block.
- When multi-identity auth (`--wfcAuthUsers`) is active, inspect the `identity` field on each `Test*.json`, summary entry, HAR `_cats`, or SARIF property bag to see which user executed the request.

### Review Exported Artifacts Before Reusing Them
- **`correlations.yml`**: rules are only synthesized from `400`/`409`/`422` rejections of requests CATS expected to succeed (`HappyPath`, `OnlyRequiredFields`, or `2XX`-only expectations), and only when the message demands presence (`REQUIRE` → `set:`), absence (`REMOVE` → `omit:`) or uniqueness (`UNIQUE` → self-guarded `when: "<field> is not null"` + `set:`). Rules are grouped per path under `rules:`; each carries a `# from:` comment with the source error.
  - Placeholders are typed: from the contract schema when `-c` is passed (first enum value, bounded number, `#(email)`/`#(uuid)`/`#(today)`, length-bounded `#(alphanumeric(N))`, one-element arrays), otherwise from message hints (`numeric`, `array`) or the value type in the failing request. Still replace them with real domain values (existing IDs, valid codes).
  - `when:` uses a trigger whose value is mentioned in the error message, or a discriminator-named field (`*type`, `*mode`, `*status`…) holding an enum-like value (declared as an enum in the contract, when supplied). Rules without a trustworthy trigger are emitted **unconditionally** (no `when:`); unconditional rules never mark fields as required. Confirm every trigger exists in the generated payload (see `/cats-write-tests` Section 3).
  - Pass `-c <spec>` so field names guessed from free text are validated against the contract; without it, multi-word guesses (`tax number` → `taxNumber`) are emitted as-is.
- **`refData.yml`**: values come only from `2XX` exchanges that were expected to succeed. Values sent by path-mutating fuzzers and identifiers later removed by a successful `DELETE` are excluded. Created IDs from `POST` responses are filed under the real item path template (`/orders` + `id` → `"/orders/{orderId}": orderId: …`) when the contract or report contains it. Pinned path params disable runtime resource reuse for that param.
- **`contract-patch.yml`**: emitted as a spec-compliant **OpenAPI Overlay 1.0.0** document (`overlay: 1.0.0`, `actions[].target` JSONPath + `update`) covering undocumented status codes, undocumented response `Content-Type`s on documented status codes, and (with `--includeResponseFields`) undeclared top-level `2XX` JSON response properties. Pass it directly back on re-runs with `--overlay contract-patch.yml`. It never fixes a test whose fuzzer expected a different code family.
- **`reproducers.sh`**: masked values are expanded from the environment (`"${Authorization}"`), and the script aborts with a hint when a required variable is unset.

### Occurrence Categories
1. **`SERVER_CRASH_5XX` (Severity 0 — Highest Priority)**: unhandled `500+` error. Read the representative `Test*.json` listed in `sampleTestIds` (e.g., `cats-report/Test42.json`) or run `curlReproducer`, fix the backend, then verify (Section 2).
2. **`FIELD_DOMAIN_CONSTRAINT_4XX` (Severity 1)**: the server rejected a value the fuzzer was mutating (e.g. `MinLengthExactValuesInStringFields` sent a duplicate `name`). Only `--refData` can fix it: pin the field in `--refData`, or tighten the contract constraints. No correlation rule is synthesized for it.
3. **`CROSS_FIELD_CONSTRAINT_4XX` (Severity 1)**: `HappyPath` / `OnlyRequiredFields` rejected with `400`/`422`, or any test expecting `2XX` that got `400`/`422` on a path that received a synthesized correlation rule. The remediation quotes the matching synthesized rule when one exists.
4. **`HEADER_CORRELATION_COLLISION` (Severity 1)**: a `4XX` response to a request whose header was overwritten by runtime correlation. Pin it in `cats.yml` (`headers:`), `headers.yml`, or via `-H`. A `5XX` is always reported as `SERVER_CRASH_5XX`.
5. **`AUTH_CONFIGURATION_GAP` (Severity 2)**: non-auth-bypass fuzzers received `401`/`403`. Fix credentials (`-H`, `--headers`, `--wfcAuth`, `--basicAuth`; see `/cats-fuzz-api` Step 2).
6. **`VALIDATION_BYPASS_2XX` (Severity 2)**: the fuzzer expected `4XX` but the server accepted the input. The remediation names the relevant flag (`--no-strictTypes`, `--allowInvalidEnumValues`, `--allowDifferentCaseEnumValues`) or contract/correlation fix.
7. **404 categories (Severity 2)**:
   - `UNRESOLVED_PATH_PARAM_404`: path has `{params}`; the remediation names the producer (`POST` on the path up to the last `{param}`) and the `--urlParams` to pass.
   - `UNRESOLVED_BODY_REFERENCE_404`: path has no `{params}` and the request body references a missing entity; the remediation lists the body ID fields to pin.
   - `ROUTE_NOT_FOUND_404`: path has no `{params}` and no body; check the `-s` base URL or query references.
   - `SUSPICIOUS_CORRELATION_404`: a path param was correlated from a non-ID field (`name`, `title`, `label`…).
   - `RESOURCE_POOL_DEPLETED_404`: an earlier successful `DELETE` on the same or a parent path removed the resource.
8. **`CONTRACT_MISMATCH` (Severity 3)**: catch-all, including undocumented status codes and other unexpected codes. Read the `remediation` text: it says whether the code is undocumented (contract patch) or the request was schema-valid but rejected (refData/correlations/contract constraints).

Problems keep the rank of the report and occurrences are sorted by tests, so results do not depend on test numbering.

New `TestN.json` files and summary `testCases[]` record `expectedResponseCodes` and `expectedOutcome` from the effective HTTP oracle, after `cats.yml` `fuzzersConfig:` overrides where the shared oracle applies. Exact alternatives stay exact: `["200", "201", "202", "204"]` does not mean every `2XX`. `SUCCESS` means only 2xx alternatives, `REJECTION` only 4xx, `ANY` all five HTTP families, `OTHER` mixed/redirect/server-error expectations, and `UNKNOWN` no known ordinary HTTP expectation. The code list remains authoritative. Custom tests without a typed HTTP oracle stay unknown; these fields do not describe additional security or schema assertions. Triage and problem explanations prefer the recorded codes; old files retain their existing prose fallback. This does not change problem grouping, `problemKeyVersion`, verdicts or WFC counts.

HTML_JS keeps All tests as the default and searches all embedded test data while rendering rows in batches. The Reason / Problem column shows the reason followed by its linked problem; success cases have no empty problem line. Hover truncated text for the full reason or problem label. Test-page banners read shared problem metadata from `CATS_PROBLEMS_INDEX`; each test entry retains only its problem and fields. HTML_ONLY retains its static table and the same combined column. Use the summary JSON for tooling instead of assuming all HTML_JS rows exist before rendering completes.

Problems identified by the server message carry `errorTemplate` and `errorTemplateId`, mined with Drain (He et al., ICWS 2017) from the full 4XX/5XX response at report time, with variable parts masked:
- `<INPUT>` marks an echoed body, query, form, path or mutated header value. Some distinctive fragments and case conversions also qualify.
- `<FIELD>` represents a request field. CATS masks request locations and learns variable names from messages with one explicit mutation per test. It checks whether different targets appear in the same position with the same surrounding text. Quotes and brackets help locate the field. Two distinct names usually suffice. An identifier embedded after several words without another fixed identifier, or a name following just one word, requires three. This rule applies equally to 4XX and 5XX. A stack frame or a bare exception label prevents this inference. An exact repeat can reuse a confirmed field match without contributing another vote.
- `[type-…]` distinguishes problem type URIs without printing the URI. CATS ignores occurrence URLs that match the instance path.
- `HASH` can represent a labelled request or trace ID, an object identity, a ULID, an embedded JWT, a MongoDB ObjectId (24 hex digits), a 12/16-hex identifier after a label such as `container`, `span`, `trace` or `commit`, or a quoted hexadecimal reference in descriptive text. A terse identifier such as `Rule 'a1b2c3d4e5f60718'` stays literal.
- `NUM`, `UUID`, `TIMESTAMP`, `IP`, `0xHASH`, `PATH`, `URL`, `'STR'` / `"STR"`, `[LIST]`: generic variable parts (`0xHASH` masks context-anchored pointer addresses while hex error codes stay literal). Quoted code identifiers are kept, because they name the crash site: `(reading 'id')`, `KeyError: 'name'`, `Cannot invoke "String.length()"`.
- `<*>`: a token that differs between otherwise identical messages.
- `… @ function@file:line`: the first application stack frame, recognized for the JVM, Node.js, .NET, Python, Go, Rust, Ruby, Elixir and PHP. Two templates with different frames are different crash sites.
- `a; b; c`: validation errors that list several messages (NestJS, FastAPI, ASP.NET, Django REST, Rails, Laravel, Spring, JSON:API, GraphQL) are masked one by one, de-duplicated, sorted and capped at 5, so the same rule gives the same template whatever the order or number of invalid fields.

- `CODE: …`: the error type (the template text starts with it). A code read from a code, type or GraphQL `extensions.code` field is kept verbatim when it is a single token of letters and digits (`USR-001`, `err-01`, `E_42`, `ERR:12`) or an explicit hex error code (`0x80070005`), so two codes are two templates; UUIDs, hashes, timestamps and runs of 6 or more digits (`ORD-83749213`) are still masked.

Custom JSON error envelopes are read by field role, from the end of the field name in camelCase, snake_case or kebab-case: `*code`, `*type`, `*kind` give the error type; `*message`, `*msg`, `*description`, `*detail(s)`, `*reason`, `*text` give the messages, and all of them are used when they differ. A single nested `error`, `fault` or `failure` object is unwrapped (including in truncated bodies), and JSON:API `source.pointer`/`source.parameter` locations are resolved automatically. When the OpenAPI contract declares the error body of the operation and status (exact code, `4XX`/`5XX` or `default`) and the body matches it, the declared property names give the roles and declared `uuid`/`date-time` properties and names such as `requestId`, `traceId` or `timestamp` are ignored.

CATS reads the title and visible text of HTML error pages and the code, namespace/type and detail elements of simple XML, SOAP 1.1/1.2 (including nested subcodes) and RFC 9457 XML (`<problem>`) error envelopes.

A server error can span several fuzzer verdicts. A shared display template can contain distinct failures. Check the occurrence’s `messageVariants` (also listed as "Distinct server messages" on the HTML card and as `messages` per triaged occurrence) and use `cats compare` to identify new failures on the same operation. Message-based HTML cards lead with received HTTP status and the expected responses when consistently recorded. An always-visible, bounded unmasked server-message example links to its source test; it is one observation, not a claim that every response had those values. Navigation labels use the example to distinguish cards with the same statuses. The full example response is expandable. The collapsed "How these tests were grouped" section contains the canonical server-message pattern and only the normalization markers it contains; masking a value does not prove that it varied. These presentation choices do not alter templates, problem identities or test-page banners. The report never shows template ids; use `problemId` to refer to a problem.

When a fuzzed test fails with the same HTTP status code, verdict (any `5XX` is one server-error verdict whatever the result reason wording) and online error signature as an unmodified baseline request (`HappyPath` or `OnlyRequiredFields`) on the same operation in the same run, CATS records `sameErrorAsBaselineTest` (e.g. `"Test 3"`) and `sameErrorAsBaselineFuzzer` (e.g. `"HappyPath"`) in `Test*.json` and `cats-summary-report.json`, and `cats triage` marks the occurrence with `attribution: "SAME_AS_BASELINE"` (without needing `--verify`) and tells you to fix the `HappyPath` / seed request for that operation first.

### Per-Occurrence Decision Tree
For each occurrence, open one `sampleTestIds` file and read `fuzzer`, `scenario` (note `is required [TRUE|FALSE]`), `expectedResult`, and the response body. Then:
1. **Read the failed check first.** For `RATE_LIMITED`, `RESPONSE_TRUNCATED` and transport pseudo codes, resolve the execution/capture limitation and re-run. Response-schema, media-type and header failures require inspecting that check even when the HTTP status was expected. **`5XX` other than `501`** → failure in the API/gateway path. Inspect the response and replay under the original conditions, especially oversized-header or other stress tests. Keep the observation visible even if a later replay succeeds. Check the unmodified request when the seed data may be invalid.
2. **Unexpected `401`/`403`** → check credentials, permissions and gateway policies. If the rejection was expected, inspect the actual failed check instead. Re-run `cats smoke` after confirmed auth configuration fixes. **`501`** → check method/functionality support and routing, not an assumed crash.
3. **`404`**:
   - Path contains `{p}` → pin `p` in `refData.yml` under the **exact contract path template**, or pass `--urlParams p:value`.
   - Path has no `{}` → the body references a missing entity → pin that body ID field in `refData.yml` (using dot notation for nested fields, e.g. `customer.id`).
   - `RESOURCE_POOL_DEPLETED_404` → an earlier `DELETE` consumed the resource; pin an existing ID or ignore.
4. **`400`/`422` while `2XX` was expected**:
   1. The error names a field whose valid value **depends on another field's value** → `--correlations` rule (see `/cats-write-tests` Section 3, "generated payload" rule).
   2. `FIELD_DOMAIN_CONSTRAINT_4XX`, or the error names **the fuzzed field itself** (`MinLengthExactValuesInStringFields`, `MaxLengthExactValuesInStringFields`, `AllFieldsAtMaxBoundary`, `ExamplesFields`; uniqueness, checksum, closed vocabulary, existing ID) → pin it in `refData.yml` (dot notation like `customer.id` and method-scoped keys are supported and respected by boundary fuzzers and `RuntimeResourcePool`). Correlations cannot help because fields under active mutation are protected from them. If the contract's `minLength`/`maxLength`/`maximum` is simply wrong, fix the contract instead.
   3. `RemoveFields` / `NullValuesInFields` / `EmptyStringsInFields` with `is required [FALSE]` but the server requires the field → always required: add it to `required:` in the contract; only required conditionally: add a correlation rule.
   4. `EnumCaseVariantFields` → the API is case-insensitive: pass `--allowDifferentCaseEnumValues` (default expects `4XX`), or enforce case-sensitive enum validation on the server.
5. **`2XX` while `4XX` was expected**: security signals (`SECURITY_REVIEW` / `CONFIRMED_SECURITY_FINDING`) require inspecting detector evidence and recorded confidence first. For ordinary `VALIDATION_BYPASS_2XX`, check the intended validation policy:
   1. `scenario` says `is required [TRUE]` but the contract marks the field/param optional → a correlation `when:` matched where it shouldn't (often GET query params). Tighten `paths:` or the `when:` guard.
   2. Type-coercion fuzzers and lenient parsing is intended → `--no-strictTypes`.
   3. `InvalidValuesInEnumsFields` and unknown values are intentionally accepted → `--allowInvalidEnumValues`.
   4. Required in the contract but the server applies a default → fix the contract (`required: false` + `default:`).
   5. Otherwise → candidate missing server-side validation; confirm the invalid input and request preconditions before filing it.

   For negative body-field tests, first confirm that the unmodified request succeeds against an active resource with the same relevant references. A `404` can prevent the request from reaching field validation, even when it falls in the fuzzer's expected `4XX` family. Such a success verdict alone does not demonstrate validation. Use a fresh database or valid pinned references; `cats replay TestN --stateful` can refresh IDs when successful producer tests are present. Re-check newly observed acceptance with valid preconditions before claiming an API-build regression.

6. **`CONTRACT_MISMATCH`**: merge `contract-patch.yml` only when the `remediation` says the code is **undocumented** and the behavior is intended. A remediation of "align service status code or fuzzer expectations" is never fixed by the patch; apply steps 4/5.
7. **`NOT_MATCHING_RESPONSE_SCHEMA`** (reported as warnings; needs a run without `--srw`; one `RESPONSE_VIOLATION` problem per declared schema) on `oneOf`/`anyOf` responses → CATS validates the response against every declared variant, so fix the discriminator mapping or the response schema in the contract, or the response itself.
8. **`Rate limited` (`RATE_LIMITED`, warning)** → the gateway/API kept answering `429 Too Many Requests` after `--maxRateLimitRetries` (or returned a `Retry-After` exceeding `--maxRetryAfterInSec`), so the test verdict is unknown. **This is a transport/throttling outcome, not an API defect** (and is never emitted as a WFC fault). Re-run the affected tests with `cats replay --warnings -r cats-report -s <server_url>` or lower the request rate with `--maxRequestsPerMinute`.
9. **Unexpected redirects (`UNEXPECTED_REDIRECT_3XX`), redirect loops (`REDIRECT_LOOP`, WFC `930 CATS_REDIRECT_LOOP`), and hop limits (`MAX_REDIRECTS_EXCEEDED`, warning)** → CATS does not follow redirects by default:
   - `Location` points to `/login`, `/auth`, `/oauth`, `/sso` → configure credentials (`--headers`, `--wfcAuth`, `--basicAuth`); do **not** use `--followRedirects` to mask login redirects.
   - `Location` adds/removes a trailing slash or upgrades `http://` → `https://` → update `--server` / OpenAPI path, or re-run with `--followRedirects` (or `--maxRedirects <N>`).
   - Cross-origin or `https -> http` downgrade → CATS blocks these for security even with `--followRedirects`; inspect for open-redirect risk.
   - `REDIRECT_LOOP` (`930 CATS_REDIRECT_LOOP`, error) → proven redirect cycle; inspect `response.redirectChain` in `TestN.json` and fix the server routing loop.
   - `MAX_REDIRECTS_EXCEEDED` (warning, no WFC fault) → finite chain stopped by `--maxRedirects`; inspect `response.redirectChain` or raise `--maxRedirects`.
10. **HTTP-semantics and behavior oracles** (usually classified `CONTRACT_MISMATCH`; pass `--includeWarnings` to include warning-level oracle findings in triage). These are server behavior bugs: never fix them with `contract-patch.yml`, `--refData` or `--correlations`.
   - `Repeated PUT returned 201 Created` (`PutIdempotency`, error) → the PUT handler reports "created" for an existing resource. Return `200`/`204` on update (RFC 9110 §9.3.4).
   - `PUT on existing resource returned 201 Created` (`MisleadingCreatePut`, error) → a `GET` immediately before the `PUT` returned `2XX` proving the resource exists, yet the `PUT` returned `201 Created` instead of `200`/`204` (or the `GET` handler wrongly returns `200` for missing resources).
   - `PUT did not perform a full replacement` (`PartialUpdatePut`, warning) → `PUT` must replace the entire representation (RFC 9110 §9.3.4), not merge fields like `PATCH`. Either an omitted optional field retained its previous value or a shared writable field differed on the subsequent `GET`.
   - `Rejected update partially applied` (`RejectedUpdateSideEffects`; error for PATCH, warning for PUT) → the request was rejected with `4XX`, yet the canary value `cats-atomic-patch`/`cats-atomic-put` it carried was persisted. Validate the whole body before saving, or wrap the update in one transaction.
   - `Filter parameter ignored` (`FilterParameterHonored`) → items not matching `?field=value` were returned. Check that the filter is applied in the query. Treat it as a data-exposure issue when the parameter scopes ownership (`ownerId`, `tenantId`).
   - `OPTIONS Allow header not matching contract` (`OptionsAllowConformance`) → the message lists undocumented and missing methods. Undocumented verbs may be unintended endpoints, so disable them or document them. Missing verbs usually mean a framework-generated `OPTIONS` that doesn't know the routes. `HEAD`/`OPTIONS` are ignored.
11. **Injection and SSRF findings** (`*InjectionInStringFields`, `PathTraversalInStringFields`, `SSRFInUrlFields`) carry a `confidence` (shown in the test case report and JSON, and at the end of the result details). CATS strips echoes of the payload before looking for evidence, compares against a fresh unfuzzed baseline response of the same operation (falling back to the latest recorded `2XX` exchange), and verifies reproducibility on replay:
   - `CONFIRMED` (error) → strong evidence (file contents, command output, computed arithmetic/expression canaries, `UNION` output, linearly correlated high/low sleep delays over a `< 2s` baseline, or reproduced boolean-differential true/false pairs) absent from the baseline and reproduced. Prioritize its evidence for review and remediation; automated confirmation is still heuristic.
   - `FIRM` (error) → reproduced, but either no baseline was available or the evidence is heuristic (error keywords, scores). Verify manually with `cats replay <test>`.
   - `TENTATIVE` (warning; error only when the response is `5XX`) → unverified heuristic, a plain reflection (stored XSS, echoed SSRF URL), or evidence that did not reproduce. Review it, but expect false positives. It is not emitted as a WFC fault.
   - A finding whose evidence also appears in the baseline response is dropped, because the payload did not cause it.

---

## 2. Verify Fixes Live in Seconds (`cats triage --verify`)

After fixing a server bug or updating headers, verify all problem occurrences against the live server without re-running the full fuzzer suite:
```bash
export Authorization='Bearer eyJ...'
cats triage -r cats-report --verify -s <server_url> -j
```
- Reports mask sensitive headers as **`$$<HeaderNameWithOnlyAlphanumerics>`** (e.g. `Authorization` → `$$Authorization`, `X-API-Key` → `$$XAPIKey`), sensitive query parameters as **`$$<UPPERCASE_NAME>`**, and masked/`$$ENV_VAR` request body fields as **`$$<fieldName>`** or **`$$<ENV_VAR>`** (with response values replaced by `[REDACTED]`). Export variables with those names, or override headers with `-H 'Authorization=Bearer eyJ...'` (and body fields in `cats replay` with `-R field=value`).
- Replays **1 representative request per occurrence** as-is (no upstream producers are re-run, so IDs may be stale).
- A successful server-error replay includes a `verificationNote` that one replay cannot rule out intermittent failures. Repeat the request under the original conditions when checking stress/gateway failures. Verification does not automatically repeat requests or change the fuzzing verdicts.
- **APIs that return the real status in the body of a `200`:** `cats triage --verify` and `cats replay` reuse the status field recorded in the report. Pass `--responseStatusField <dotPath>` to select it explicitly. If the API uses its own codes, also keep `responseStatusMapping.values` in `cats.yml`; a code that cannot be mapped is `INCONCLUSIVE`.
- Marks each occurrence with `verificationStatus` and records `verifiedStatusCode` / `verificationNote`:
  - **`FIXED`**: `SERVER_CRASH_5XX` now returns `< 500`; other occurrences return a code allowed by the test's `expectedResult` (e.g. `[400, 422]`, `4XX`).
  - **`STILL_FAILING`**: the original failure still reproduces.
  - **`INCONCLUSIVE`**: the replay cannot prove anything: a masked variable is missing, the request could not be sent, an unrelated `401`/`403` came back, a `404` came back for a test that originally got something else (stale IDs; use `cats replay TestN --stateful`), or the occurrence is contract-only drift.
- Returns exit code `0` if every occurrence of a `SERVER_ERROR` problem is `FIXED`, `1` if any is `STILL_FAILING` or `INCONCLUSIVE`, `2` on usage/missing/incomplete report errors, or `3` on runtime/I/O errors.

---

## 3. Replay Individual Test Cases (`cats replay`)

To inspect, replay, or export a single test case (including its upstream stateful producer chain):
Replay resolves masked `$$<Variable>` placeholders in headers, URLs, and request bodies from the environment / `--envFile` and fails fast if one is missing; `-H` overrides recorded headers and `-R` / `--refDataParam` overrides recorded request body fields.
```bash
# Replay Test 42 and Test 108 with verbose response/diff output (-vv adds debug logging)
cats replay Test42 Test108 -r cats-report -s <server_url> -H 'Authorization=Bearer eyJ...' -v

# Print equivalent curl commands without executing
cats replay Test42 -r cats-report --curl

# Re-run every error (and warning) test from cats-summary-report.json
cats replay --errors --warnings -r cats-report -s <server_url>

# Replay Test 42 statefully (re-runs upstream 2XX POST producer step(s) from the report first,
# extracts fresh resource IDs from the live responses, and substitutes them into Test 42).
# Requires the successful POST tests to be in the report (no --srs).
cats replay Test42 -r cats-report -s <server_url> --stateful

# Export Test 42 and its upstream producer chain as a YAML regression test for cats run
cats replay Test42 -r cats-report --exportFlow reproducer-flow.yml

# Export selected test case(s) to a standard HAR 1.2 archive without executing HTTP calls
cats replay Test42 -r cats-report --exportHar reproducer.har
```

---

## 4. Regression Gating Between Runs (`cats compare`)

Compare a current CATS report against a baseline report to detect new regressions vs. resolved findings:
```bash
cats compare \
  --baseline cats-report-baseline \
  --target cats-report \
  --failOnNewWarnings \
  -j

# Render a concise GitHub-Flavored Markdown PR summary (capped at 60 KB) to stdout or file
cats compare --baseline cats-report-baseline --target cats-report --markdown
cats compare --baseline cats-report-baseline --target cats-report -j --markdownOut pr-comment.md
```
- `--baseline` and `--target` accept a report folder or a `cats-summary-report.json` file.
- Both summaries must have `problemKeyVersion: 1` and persisted `problems`. Missing or other versions exit `2` with: `<file> has incompatible or missing persisted problems (problemKeyVersion N, expected 1); re-run it with this CATS version`. No count mode, `--compareBy` or `--compareScope`.
- Comparison keys are pure functions of the persisted evidence, never the learned display problem. `SERVER_ERROR` and `ERROR_MESSAGE` use operation, kind, HTTP status and verdict family plus, in order of precedence: the variant's application `frame` (crash site; its file reduced to the last two path segments, and a moved line pairs with the closest line), a specific non-5xx business `code` (application code or specific RFC 9457 type on `ERROR_MESSAGE`), or `code` (if present) plus masked `message`. Library-only frames (e.g. Jackson, Spring, Express, Pydantic) do not drop the message, and codes that restate an HTTP status or generic catch-all category are ignored. `SERVER_ERROR` (5xx) without an application `frame`, and generic exception classes without one, always keep `code` plus masked `message` so distinct server crashes never merge. `ACCEPTED_REQUEST` gates per `(problemId, operation, field)` so a newly vulnerable field is `NEW`; `RESPONSE_VIOLATION` (`NOT_MATCHING_RESPONSE_SCHEMA`) gates per individual masked schema violation; other kinds use `(problemId, operation)`.
- A new message at a known application frame or under a known non-5xx business code is `NEW_VARIANT` in `newVariants`. It fails only with `--failOnNewVariants` (default `false`, negatable). `--failOnNewWarnings` and `--failOnNotComparable` are negatable too, so `--no-failOnNewWarnings` / `--no-failOnNotComparable` override `cats.yml` defaults for one run.
- For free-text messages, comparison pools field evidence from both reports per operation; three distinct names are required for ambiguous positions and repeating a field never adds support.
- `NEW` requires that the baseline ran an equivalent test: the same operation, fuzzer and masked scenario (scoped to the same structural `requestShape` when both runs record it, so distinct `oneOf`/`anyOf` variants do not collide); seeds are not required. Findings (other than `9xx` transport failures) on a newly declared endpoint present in the target's `contractOperations` and absent from the baseline's (with `{param}` names normalized, or listed in `addedOperations` via `--changedSince`) gate as `NEW` automatically; operations present in the baseline contract that were skipped and undeclared HTTP-method probes stay subject to evidence checks (`NOT_COMPARABLE` when untested). A test that hit `404` on a parameterized path (`/pets/{id}`), an auth block (`401` with no later non-auth response on that operation, e.g. missing credentials or mid-run token expiry, or `401`/`403` when the operation's seed test was also auth-blocked), or a transient/transport failure (`429`, `503`, `9xx`), is not evidence unless the other side observed or explicitly expected that status. If the baseline itself got different statuses within the same scenario, only the same request counts (the target's own partial regression never excuses itself).
- `FIXED` requires that the target resent the same request: the same `requestFingerprint` (method, request target, payload, encoded body and the headers the fuzzer targeted; server address, timestamps and UUIDs masked). A new transport failure (`9xx`) also needs the same request. The same `--seed` for both runs makes this likelier.
- Every `NOT_COMPARABLE` occurrence has a `reason`: `OPERATION_NOT_RUN`, `FUZZER_NOT_RUN`, `SCENARIO_NOT_RUN`, `UNSTABLE_SCENARIO`, `DIFFERENT_REQUEST` or `PRECONDITION_NOT_MET` (the other run's equivalent test hit a missing resource or blocking status such as `401`/`403`/`429`/`503`/`9xx`). Report the count: a comparison with not comparable occurrences is not a clean pass.
- States are `NEW`, `NEW_VARIANT`, `ESCALATED`, `FIXED`, `UNCHANGED` and `NOT_COMPARABLE`. `ESCALATED` is a known key that only warned in the baseline and now holds error tests (judged from the saved test results) whose scenario the baseline ran; it always gates.
- SARIF `partialFingerprints.primaryLocationLineHash` is derived from the line-number-free comparison key (`OccurrenceKey.stableIdentity()`, keeping `comparisonKey` and `problemId` as result properties; note GitHub Code Scanning itself still tracks alerts per `(ruleId, primaryLocationLineHash)`). `cats triage -j` exposes `comparisonKeys` (the un-pooled literal keys, paired with `operation` and `fields` for `ACCEPTED_REQUEST`; note `cats compare` may generalize a free-text message key to `<FIELD>` when both runs corroborate the field slot).
- Exit codes: `0` no regression, `1` a `NEW` error occurrence or an `ESCALATED` occurrence (also a warning with `--failOnNewWarnings`, `NEW_VARIANT` with `--failOnNewVariants`, and target-side `NOT_COMPARABLE` occurrences with `--failOnNotComparable`), `2` invalid input (missing, malformed or incompatible report), `3` an existing report cannot be read. Changed test counts are informational and never fail the gate. Baseline-only `NOT_COMPARABLE` occurrences (unconfirmed fixes absent from target) never fail it.
- Console: by default renders a concise summary view — baseline/target paths with run metadata (`profile`, tests, fuzzers, errors, warnings), a `Scope` warning whenever baseline and target ran different fuzzer sets or profiles, the four occurrence totals, and grouped per-operation/problem blocks (capping `Not comparable` at the top 10 groups). Pass `-v` / `--verbose` for full per-occurrence details, full `Coverage:` explanations, uncapped `Not comparable` entries, and `Unchanged · test counts changed`.
  A missing side of `NOT_COMPARABLE` says `not observed`.
  Without regressions but with not comparable occurrences, the verdict reads `⚠ No new regressions among comparable occurrences; N could not be assessed`, followed by the counts per reason. Non-empty `New variants of unchanged occurrences` is listed after `New`. Filtered reports (for example `--srs`) can omit all successful evidence for a fuzzer that ran.
  The footer distinguishes the regression result from the target's remaining errors/warnings and reports unassessed occurrences.
- JSON (`-j`): `{baseline, target, problemKeyVersion, regression, newOccurrences, newVariants, escalatedOccurrences, fixedOccurrences, unchangedOccurrences, notComparable, matchedByPattern, policy}`; `policy` is `{failOnNewWarnings, failOnNewVariants, failOnNotComparable}`, which tells whether new warnings, variants, and target-side not-comparable occurrences gated. Each occurrence has `{state, problemId, kind, level, title, operation, field, statuses, baselineTests, targetTests, matchedBy, fuzzers, reason, key, reasonDetail}`; `reason` is set only for `NOT_COMPARABLE` (with optional `reasonDetail` giving concrete mixed-status diagnostics when available); `key` is the comparison identity, which tells apart occurrences that share `problemId` and `operation`; `matchedBy` is `ID` for the same problem, `SIGNATURE` for the same variant under a different learned problem, `PATTERN` for the same typed error whose stack frame line moved, or `null` for unmatched occurrences. `fuzzers` are the fuzzers of the shown side of that occurrence. `matchedByPattern` is the number of pattern pairs.
- To gate during fuzzing, pass `--baseline <report>` and optional `--failOnNewWarnings` / `--failOnNewVariants` / `--failOnNotComparable` to the root `cats` command. With `-j`, the run summary carries the full comparison as `baselineComparison` (same shape as `cats compare -j`), so check its `notComparable` count rather than only `qualityGatePassed`. The gate and exporters share the same prepared problems.
- Custom fingerprinting rules can be configured in `cats.yml` under `fingerprinting:` (`masks`, `libraryFrames`, `ignoreFields`, `genericCodes`) and are applied automatically by `cats`, `cats compare`, and `cats triage`. `masks` accepts regex strings (replaced with `HASH`) or `{pattern, replacement}` objects (invalid or empty-matching regexes fail fast with exit code `2`); `libraryFrames` marks package/module/path prefixes as library frames; `ignoreFields` drops volatile JSON error fields; `genericCodes` treats catch-all codes, base exception names, or problem-type URI prefixes as non-identifying without an application stack frame.
- `FIXED` means absent in this run under these comparison rules; confirm the operation and input were exercised before treating it as a verified fix.
- `NEW` means newly observed, not necessarily introduced by a changed API build. Control seed, configuration and initial data, and confirm the relevant request/resource preconditions. A received HTTP `502` is a server/proxy response even when client I/O error counts are zero.
- Root JSON-string bodies contribute their sent value to `<INPUT>` masking. When comparing reports written before that correction, re-run both sides with the current build if such payloads occur; existing persisted problems are not recomputed. WFC fault contexts retain the historical vocabulary guard for compatibility.
