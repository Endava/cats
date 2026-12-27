---
name: cats-fuzz-api
description: "Smoke-probe and fuzz live REST APIs with CATS to find 5XX crashes, validation gaps, broken authentication, and security vulnerabilities. Covers cats smoke, cats run (profiles, stateful resource pool, filters), cats random, and spec-less cats template fuzzing."
argument-hint: "-c <openapi.yml> -s <server-url>"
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

# CATS — Live API Smoke Probing, Stateful Fuzzing & Security Testing

Use this skill when the user wants to test or fuzz a running REST API for bugs, `5XX` crashes, boundary/type-coercion defects, or OWASP API security issues.

---

## Step 1: Always Run `cats smoke` First (Pre-Flight Probe)

Before running a multi-minute fuzzing session, probe every operation once with a happy-path request:
```bash
cats smoke -c <spec> -s <server_url> -j
```
*(Add `--includeDelete` only if you want `DELETE` endpoints probed during the smoke check.)*

Use `-p`, `-X`, `--tags`, or `--operationIds` to narrow the probe. With `--dryRun`, CATS shows the selected checks without sending requests. In JSON mode, a dry run returns the planned checks instead of a live smoke verdict.

Inspect `verdict` in the JSON output:
- **`READY`** — At least one operation returned `2XX` and no `5XX` crashes occurred. Proceed to Step 2, but still inspect `notFound404` and `validation4xx`: `READY` does not mean every operation succeeded.
- **`NO_OPERATIONS_EXECUTED`** — Nothing was probed. Check `-p` / `-X` / tag filters and that the contract has operations.
- **`UNREACHABLE_SERVER`** — All requests failed with I/O errors. Verify the server process and port.
- **`AUTH_FAILURE_ALL_ENDPOINTS`** — Every endpoint returned `401`/`403`. Supply credentials (Step 2) and re-run `cats smoke`.
- **`NEEDS_SEED_OR_AUTH_CONFIG`** — Endpoints returned `404`/`4XX`. Check `unresolvedParameters` in the smoke JSON output and seed them via `cats init -c <spec>` (unified `cats.yml`), `--urlParams`, or `--refData`.
- **`SERVER_CRASHES_DETECTED`** — Even happy-path requests triggered `5XX` responses. Inspect `operations` in the smoke output immediately.

---

## Step 2: Configure Authentication (`-H`, `--headers`, `--wfcAuth`, `--basicAuth`)

**`$$VAR` environment placeholders resolve both standalone (`"$$API_AUTH"`) and embedded (`"Bearer $$API_TOKEN"`).** Always single-quote `$$` in shells (bash expands `$$` inside double quotes to its process ID):
```bash
export API_TOKEN='eyJ...'
```
- **Inline header**: `-H 'Authorization=Bearer $$API_TOKEN'` (resolved from the environment or `--envFile` / auto-detected `./.env`, and masked in reports).
- **Unified `cats.yml` (auto-discovered, schema-validated)** or standalone **`--headers headers.yml`**:
  ```yaml
  headers:
    all:
      Authorization: "Bearer $$API_TOKEN"
    "/admin/users":
      X-Admin-Role: "SUPERUSER"
  ```
  *(In a standalone `--headers headers.yml`, omit the outer `headers:` key. `cats.yml` also unifies `contract`, `server`, `profile`, `options`, `refData`, `queryParams`, `urlParams`, `correlations`, `profiles`, `fuzzersConfig`, `errorLeaksKeywords`, `pathsRunOrder`, `fingerprinting`, `responseStatusMapping`, `qualityGate`, and per-subcommand sections like `lint:` / `triage:` — explicit CLI flags always override `cats.yml`.)*
- **Login / token flows (`--wfcAuth auth.yml [--wfcAuthName <name> | --wfcAuthUsers <u1,u2|all>]`)** — Web Fuzzing Commons auth file: `auth: [{name, fixedHeaders: [{name, value}]}]` or `auth: [{name, loginEndpointAuth: {endpoint | externalEndpointURL, verb, payloadRaw | payloadUserPwd, token: {extractFrom, extractSelector, sendIn, sendName}, expectCookies}}]`. Without `--wfcAuthName` or `--wfcAuthUsers`, CATS rotates entries per operation on `401`/`403` for maximum coverage **and** automatically runs multi-identity access-policy oracles (`ResourceExistenceLeakage` WFC 304, `AuthenticatedRejectedAsAnonymous` WFC 305, `AnonymousAccessWhereDenied` WFC 307) across all entries in the file.
- **Explicit primary/secondary pinning (`--wfcAuth auth.yml --wfcAuthUsers alice,bob` or `--wfcAuthUsers all`)** — disables per-operation fallback rotation so the first listed entry is strictly pinned as the **primary** for all fuzzing and the remaining entries act strictly as **secondaries** for access-policy oracles (mutually exclusive with `--wfcAuthName`). Use `--wfcAuthName <name>` to restrict CATS to a single identity. Each test case records its `identity` in HTML, JSON summary, SARIF, HAR, and TUI. Can also be set under `options.wfcAuthUsers` in `cats.yml`.
- **Basic auth**: `--basicAuth user:pass`.
- **Refreshing tokens**: `--authRefreshScript ./get-token.sh [--authRefreshInterval 300]` replaces header values set to `auth_script`.

---

## Step 3: Run Stateful Profile-Based or Targeted Fuzzing (`cats`)

*(Note: Use the root `cats` command for built-in fuzzers and profiles. The `cats run <file.yml>` subcommand is only for executing custom YAML functional or security flow files.)*

### Stateful Behavior (On by Default)
- **Runtime resource reuse is ON by default** (`--reuseSuccessfulResources`; disable with `--no-reuseSuccessfulResources`): IDs and values from `2XX` responses are correlated into downstream `{path}` / query / body parameters.
- **Breadth-first waves are ON by default**: seed, coverage and crash waves run across all paths before the full suite, and `HappyPath` `DELETE`s are deferred until consumers finish. No flag is needed.
- **Collection GET preseeding is ON by default** (`--preseedCollectionGets`; disable with `--no-preseedCollectionGets`): runs collection `GET` endpoints first to harvest existing resource IDs (bounded by `--maxPreseedCollectionGets`).
- **Wave 5 undocumented-path inference is opt-in** (`--inferUndocumentedPaths`, bounded by `--maxInferredPaths`, default `25`): infers undocumented partial/ancestor and previous-version (`v(N-1)`) paths from the OpenAPI contract, filters soft-404/HTML catch-alls against a sibling canary using live `RuntimeResourcePool` values, reports confirmed accessible shadow endpoints (`WFC 310`), and runs targeted high-confidence security and HTTP fuzzers on live endpoints before deferred `DELETE` teardown.
- `-R "field=value"` / `--refData refData.yml` — pins existing resource IDs or domain-validated values (see `/cats-write-tests` Section 5 for key-notation rules).
- `--correlations correlations.yml` — applies cross-field `when` $\rightarrow$ `set` / `omit` rules to every built-in fuzzer request (see `/cats-write-tests` Section 3).

**Choose reporting formats and filters for the intended follow-up:** `--reportFormat` accepts a comma-separated list of `HTML_JS` (default), `HTML_ONLY`, `JUNIT` (`junit.xml`), `SARIF` (OASIS SARIF 2.1.0 `cats-report.sarif` for GitHub Code Scanning), `HAR` (HAR 1.2 `cats-report.har`), and `WFC_REPORT` (`report.json`). `--srs` (`--skipReportingForSuccess`) reduces report size while
retaining errors and warnings for ordinary triage. Keep successful `2XX` exchanges for `cats triage --exportRefData` and
successful setup steps in `cats replay --stateful`. `--srw` (`--skipReportingForWarning`) additionally removes warnings;
`-b -k` filters findings too. Comparison coverage is inferred from saved tests, so filtering can make an occurrence
`NOT_COMPARABLE` even when its fuzzer ran successfully.
For large contracts, prefer `--maxHtmlPerProblem 10` to reduce report size: it writes at most 10 HTML pages per operation, result and
reason, while every `Test*.json` is kept for triage, replay and comparison. Tests without a page link to their JSON file (`cats lint` writes no JSON files by default, so there they have no link).
For CI summary-only runs (e.g. `cats lint --reportFormat JUNIT --summaryOnly`), `--summaryOnly` skips per-test `TestN.html` and `TestN.json` files altogether and writes only summary artifacts. `HAR` and `WFC_REPORT` are built from the `TestN.json` files, so they still write them.

### Expectation Flags (Match the API's Intended Leniency)
- `--no-strictTypes` — type-coercion fuzzers accept `2XX` or `4XX` instead of requiring `4XX`.
- `--allowDifferentCaseEnumValues` — `EnumCaseVariantFields` expects `2XX` (the default expects `4XX`, i.e. case-sensitive enums).
- `--allowInvalidEnumValues` — `InvalidValuesInEnumsFields` expects `2XX`.
- `--responseStatusField <dotPath>` — extracts the effective HTTP status code (`100`–`599`) from a JSON response body field (e.g. `result.providerCode`) when an API wraps errors inside HTTP `200` envelopes; for non-HTTP vendor codes or custom trigger statuses, configure `responseStatusMapping:` (`field`, `whenHttpStatus`, `values`) in `cats.yml`. `HEAD` responses have no body to read the status from, so a successful `HEAD` where a rejection is expected is reported as inconclusive.

### Built-In Fuzzer Profiles (`--profile`)
| Profile | When to Use | Command |
| :--- | :--- | :--- |
| **`quick`** | Fast app-focused CI suite: negative validation, boundaries, domain rules & stateful behavior (54 fuzzers) | `cats -c <spec> -s <url> --profile quick` |
| **`ci`** | Balanced functional, boundary, type-coercion & security suite (92 fuzzers) | `cats -c <spec> -s <url> --profile ci` |
| **`security`** | OWASP API Top 10 and decoder robustness (SQLi, NoSQLi, XSS, Command/LDAP/XXE/SSTI injection, SSRF, IDOR, Mass Assignment, Auth Bypass, Access-Policy Oracles, Security Headers) (74 fuzzers) | `cats -c <spec> -s <url> --profile security` |
| **`coverage`** | Fast positive + field-removal fuzzers to maximize `2XX` operation & code coverage (11 fuzzers) | `cats -c <spec> -s <url> --profile coverage` |
| **`crash`** | High-yield boundary, type-coercion, control-char & injection fuzzers targeting `5XX` server faults (76 fuzzers) | `cats -c <spec> -s <url> --profile crash` |

Other profiles: `compliance`, `type-coercion`, `health-check`, `full` (default). Inspect any profile with `cats explain --type PROFILE <name>`.

Customize a profile without duplicating its fuzzer list:
- Add fuzzers on top of `--profile` via `--addFuzzers` (and remove specific ones with `--skipFuzzers`):
  `cats -c <spec> -s <url> --profile ci --addFuzzers RandomResources,PutIdempotency --skipFuzzers DummyContentLengthHeaders`
- Define custom profiles in `--profileFile profiles.yml` or `cats.yml` (`profiles:`) using `extends:` (single parent name or list of parents, e.g. `extends: ci` or `extends: [quick, type-coercion]`) plus optional `fuzzers:` to append.

### Scoped / Targeted Fuzzing & OpenAPI Overlays
```bash
# Apply OpenAPI Overlay 1.0/1.1 files (repeatable or comma-separated; also supported via `overlay:` in cats.yml)
# Use --strictOverlay to fail fast (exit 2) if any JSONPath target matches 0 nodes
cats -c <spec> --overlay domain.overlay.yml,drift.overlay.yml --strictOverlay -s <url>

# PR blast-radius fuzzing: fuzz only operations added/modified since base spec (including transitive $ref edits)
# Upstream producers are automatically run in SEED_ONLY diagnostic mode so RuntimeResourcePool gets live IDs
# Note: --changedSince scopes to OpenAPI spec changes (not implementation-only PRs); pair with full nightly runs
cats -c <spec> -s <url> --changedSince git:main:openapi.yml --profile ci --failOnBreakingChanges

# Fuzz specific paths and HTTP methods
cats -c <spec> -s <url> -p "/orders,/orders/{orderId}" -X POST,PUT

# Run specific fuzzers (discover names with `cats list -f`)
cats -c <spec> -s <url> -f "HappyPath,RemoveFields,MassAssignment,SqlInjectionInStringFields"

# Base64 decoder boundaries: 18 values per eligible field (around 64, 128, and 256 characters), at most 257 characters each
cats -c <spec> -s <url> -f Base64DecoderBoundaryFields

# Bounded parser & cross-layer robustness: encoded auth headers, JSON nesting, numeric tokens, regex/Unicode differentials, Content-Type parameters, and multi-layer havoc
cats -c <spec> -s <url> -f "EncodedAuthenticationHeaders,JsonNestingDepth,NumericParserBoundaryFields,RegexEngineAndPatternDifferentialFields,UnicodeNormalizationDifferentialFields,ContentTypeParameterDifferentialHeaders,CombinatorialBoundaryAndHeaderHavoc"

# Combinatorial optional-field removal (ONEBYONE + optimal strength-2 Kleitman-Spencer covering array; add --interactionStrength 3 for 3-way IPOG)
cats -c <spec> -s <url> -f RemoveFields --fieldsFuzzingStrategy PAIRWISE

# Skip fuzzers everywhere, per path, per HTTP method, or per method + path (`;` separates fuzzers within one scope)
cats -c <spec> -s <url> --skipFuzzers "RandomResources,/health*=Jumbo,GET=ControlChars,DELETE /orders/*=ControlChars;Emojis"

# Bound execution time or error count (target-unavailable circuit breaker defaults to 50 consecutive 502/503/504/connection failures across paths; set 0 to disable)
cats -c <spec> -s <url> --stopAfterTimeInSec 120 --stopAfterErrors 50 --stopAfterConsecutiveUnavailable 50

# Rate-limited APIs (staging gateways, SaaS sandboxes):
# CATS automatically retries HTTP 429 (and 503 with Retry-After) up to --maxRateLimitRetries (default 3),
# honouring Retry-After (seconds or HTTP-date, capped at --maxRetryAfterInSec, default 30) and AIMD pacing.
# Set --maxRequestsPerMinute to stay under known gateway quotas, or --maxRateLimitRetries 0 to disable retries:
cats -c <spec> -s <url> --maxRequestsPerMinute 300 --maxRateLimitRetries 3 --maxRetryAfterInSec 30

# Redirects: CATS does NOT follow HTTP redirects (301/302/303/307/308) by default, matching curl/mitmproxy and avoiding
# false-positive 2XX/auth-bypass results on login redirects or cross-host credential leaks.
# Opt in to bounded same-origin redirect following (never follows cross-host or HTTPS->HTTP downgrades, and stops on redirect-only OpenAPI operations):
cats -c <spec> -s <url> --followRedirects --maxRedirects 5

# Proxies: CATS honors HTTP_PROXY/HTTPS_PROXY/ALL_PROXY/NO_PROXY (and JVM ProxySelector) by default when --proxyHost is unset.
# Pass --noProxy to bypass all environment/JVM proxies (e.g. when testing localhost/internal targets in CI with global proxy vars set):
cats -c <spec> -s <url> --noProxy

# Oversized payloads: defaults are tuned to pass HTTP server/parser ceilings and trigger app/DB faults
# (4096-char strings, 512-char URL Unicode, 500-digit numbers, 1100-item/64 KB arrays, 510-key maps, 1000 random headers).
# Pass --extremePayloads to switch to container-stressing sizes (40000 strings/numbers/arrays, 10000 headers),
# or override explicitly with --largeStringsSize / --randomHeadersNumber:
cats -c <spec> -s <url> --extremePayloads

# Blackbox mode: retain 5XX (except 501) and high-severity security findings; -k drops suppressed results/successes
cats -c <spec> -s <url> -b -k
```

`Base64DecoderBoundaryFields` targets non-enum strings declared with `format: byte` or `contentEncoding: base64` / `base64url`,
plus recognized cursor/pagination fields. It tests valid and malformed padding/tails near 64- and 256-character boundaries,
accepts normal `2XX`/`4XX` handling, and uses existing reporting for failures. Raw `format: binary` uploads and ordinary
token fields are excluded unless they also match a Base64 declaration or a recognized cursor name. It is included in
`ci`, `security`, `crash` and the default full run. The cursor fuzzer's four existing structure probes remain separate;
running both produces 16 distinct values per cursor field. These checks have no warm-up loop and do not establish a specific CVE.

Additional parser robustness probes (also in `ci`, `security`, `crash` and full):
- `EncodedAuthenticationHeaders`: Basic and JWT-shaped/declared authentication, selected from effective operation/global OpenAPI security or supplied Authorization headers / `--basicAuth`. Explicit anonymous operation security overrides global declarations. Opaque bearer tokens are not guessed to be JWTs. Per operation, 13 Basic cases and/or 37 JWT cases (one synthetic envelope control plus Base64 tails in each segment); no login or warm-up loop is added. Deliberately mutated headers survive configured/WFC/Basic authentication injection. Exact public synthetic probes are retained in request JSON/HTML, terminal UI and curl for faithful replay, without `--showSecrets`; real credentials and response headers keep normal masking. Explicit `--maskHeaders Authorization` still masks the probes. HTML/terminal curl uses the same shell quoting as replay and triage. Regenerate older reports to recover the probe values.
- `JsonNestingDepth`: 24 complete/truncated JSON documents across object, array and alternating shapes at depths 32, 128, 512 and 1024. Runs once per JSON body operation across schema variants; each document is smaller than 8 KiB.
- `NumericParserBoundaryFields`: 32 exact raw/quoted number representations per present, non-enum numeric field (or numeric root) in each generated payload, including decimal conversion edges and malformed grammar. Runs on JSON body operations, respects refData field omissions, and bypasses payload normalization/refData replacement so tokens reach the wire unchanged. Existing large-number and scientific-notation fuzzers remain available.

These robustness probes accept controlled `2XX`/`3XX`/`4XX` responses (including authentication redirects), even when those statuses are not documented in the contract and disable schema/media-type checks for their probe responses. Existing server-error and transport reporting still apply; they do not assign security confidence or prove a specific CVE/RCE. Timeouts and connection failures remain observations. Existing `--basicAuth` no longer restores a header explicitly removed by an authentication test. Streaming chunk boundaries and malformed wire-byte encodings are not implemented by these probes.


---

Blackbox security findings require explicit `CONFIRMED` confidence, CATS's highest level; automated confirmation remains heuristic. `FIRM`, `TENTATIVE` and unassessed findings are suppressed even if normally errors or promoted by `--strict`. Keyword matches alone cannot promote a security finding. Explicit `-i` remains literal (`-b -i 2xx` suppresses 2XX security findings); exceptional-response, response-time and server-error leak handling remain. This changes reporting and CI gates. Run without `-b` for all findings; `-i 2xx,4xx,501` without `-b` reproduces the former code filter. Use an unfiltered run before `cats triage --exportRefData`. Blackbox uses CATS security types independently of WFC codes. Findings without a matching standard WFC category use tool-specific exports: SSTI `913 CATS_SSTI`, XXE `914 CATS_XXE`, and path traversal `915 CATS_PATH_TRAVERSAL`; their confidence requirement is unchanged.

## Step 4: Continuous Random Fuzzing (`cats random`)

Run continuous mutation-based fuzzing with a mandatory stop condition:
```bash
cats random -c <spec> -s <url> -p /orders -X POST --stopAfterTimeInSec 60 --seed 42
```

---

## Step 5: Fuzzing Without an OpenAPI Spec (`cats template`)

When no OpenAPI contract exists, fuzz any HTTP endpoint directly from a request template. The full endpoint URL is a required **positional** argument (include query params for non-body requests). Supports `-j`/`--json` and quality gates (`--failOn`, `--qualityGate`, `--baseline`, `--failOnNewWarnings`, `--failOnNewVariants`, `--failOnNotComparable`), returning exit code `1` when findings violate the gate:
```bash
cats template \
  -X POST \
  -H "Content-Type=application/json" \
  --data '{"username":"admin","password":"secret"}' \
  --targetFields "username,password" \
  --stopAfterTimeInSec 30 \
  http://localhost:8080/api/login
```

---

## Step 6: Custom Security Payload Fuzzing (`--securityFlow security.yml`)

Use `SecurityFuzzer` with the `steps:` + `fuzz:` syntax to inject inline `payloads` or custom wordlists (`payloadsFile`) across specific `fields`, `fieldTypes` (`string`, `email`, `headers`, `body`), or simultaneously across multiple fields (`mode: cross`), and chain subsequent steps in `steps:` to verify second-order SQLi / stored XSS:

```yaml
steps:
  - name: "sqliAndXssCheck"
    description: "Verify POST /users rejects SQLi and stored XSS payloads"
    POST: "/users"
    fuzz:
      fields: [username, bio]
      fieldTypes: [string, email]
      payloads:
        - "' OR '1'='1"
        - "<script>alert(1)</script>"
      payloadsFile: "wordlists/xss.txt"
      mode: cross   # 'single' (one field at a time) or 'cross' (all target fields simultaneously)
    expect:
      status: [201, 400, 422]
      bodyNotContains: ["SQLException", "syntax error"]
```

Run with:
```bash
cats run -c <spec> -s <url> security.yml
```
