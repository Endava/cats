---
sidebar_position: 1.5
description: Breaking changes and migration steps for CATS 16.0.0
---

# Upgrading to CATS 16.0.0

CATS 16.0.0 is a major release that unifies project configuration in schema-validated `cats.yml`, standardizes CLI flags and semantic exit codes, collapses duplicated trim/sanitize fuzzers, retires reflective `T(...)` SpEL expressions, updates how HTML reports group findings and how triage and CI compare them, tightens blackbox mode, and removes deprecated 15.x formats and flags.

Review each section below and update your configuration files, CI jobs, scripts, and baselines when upgrading from CATS 15.x.

---

## Project configuration (`cats.yml`) replacing `.cats.properties` and non-YAML file flags

### What will no longer work in 16.0.0

- **`.cats.properties` and `--configFile <file>.properties` are removed.** Auto-discovery ignores `.cats.properties` with a warning, and passing any `.properties` file to `--configFile` exits immediately with exit code `2` and migration guidance.
- **Standalone non-YAML file flags `-K` / `--errorLeaksKeywords`, `--fuzzersConfig`, and `--pathsRunOrder` are removed.** All non-YAML configuration now lives in `cats.yml`.

### Migration path

1. Generate a starter `cats.yml` (and `functionalTests.yml`) from your contract:
   ```bash
   cats init -c openapi.yml
   ```
   *(In 16.0.0, `cats init -c <contract>` scaffolds unified `cats.yml` + `functionalTests.yml` instead of separate `headers.yml` and `refData.yml` files.)*
2. Move settings from `.cats.properties`, `--fuzzersConfig`, `--errorLeaksKeywords` (`-K`), and `--pathsRunOrder` into `cats.yml`:

**Before (CATS 15.x):**
```properties
# .cats.properties
contract=openapi.yml
server=http://localhost:8080
profile=ci
stopAfterTimeInSec=120
```
```bash
cats --fuzzersConfig fuzzConfig.properties \
     --errorLeaksKeywords error_leaks.txt \
     --pathsRunOrder paths.order
```

**After (CATS 16.0.0 `cats.yml`):**
```yaml
# yaml-language-server: $schema=https://endava.github.io/cats/schemas/cats-config.schema.json
contract: openapi.yml
server: http://localhost:8080
profile: ci

options:
  stopAfterTimeInSec: 120

fuzzersConfig:
  DummyAcceptHeaders.expectedResponseCode: 403
  MultipartOversizedFile.sizeBytes: 52428801

errorLeaksKeywords:
  - "InternalDatabaseException"
  - "ORA-00942"

pathsRunOrder:
  - "/orders"
  - "/orders/{orderId}"
```
```bash
cats
```

- **Auto-discovery & security**: CATS discovers `cats.yml` / `cats.yaml` from the contract directory or walking upward from the working directory to `.git` (only the working directory itself outside a Git repository), validates it against Draft 2020-12 JSON Schema and registered CLI options, and resolves relative paths against `cats.yml`. For security, `authRefreshScript` (`ars`) is ignored when `cats.yml` is auto-discovered—pass `--configFile cats.yml` explicitly to enable script execution from config.
- **YAML CLI overlays preserved**: Standalone `--headers`, `--refData`, `--queryParams`, `--correlations`, and `--profileFile` remain supported and override matching entries in `cats.yml`.

See [Project Configuration (`cats.yml`)](./getting-started/project-config.md).

---

## CLI flag standardization, removed short flags, and kebab-case support

All long CLI options across every command are now standardized to **camelCase**, global short-flag collisions have been eliminated, and `--configFile` is exposed uniformly on every subcommand.

:::tip Transparent kebab-case long options
You can still type kebab-case long options on the command line (such as `--skip-fuzzers`, `--export-refdata`, `--include-warnings`, or `--no-strict-types`). CATS transparently normalizes kebab-case long options to their canonical camelCase names on the active command. However, `cats.yml` option keys must use canonical camelCase names, and removed/renamed options and short flags below will fail with exit code `2`.
:::

### Renamed or removed long options and command aliases

| CATS 15.x (no longer works) | CATS 16.0.0 replacement |
| --- | --- |
| `--securityFuzzerFile` | `--securityFlow` |
| `--functionalFuzzerFile` | `--functionalFlow` |
| `--skipReportingForIgnoredCodes` | `--skipReportingForIgnored` (`-k`, `--sri`) |
| `--basicauth` | `--basicAuth` |
| `--fuzzersConfig` | `fuzzersConfig:` in `cats.yml` |
| `-K`, `--errorLeaksKeywords` | `errorLeaksKeywords:` in `cats.yml` |
| `--pathsRunOrder` | `pathsRunOrder:` in `cats.yml` |
| `--verbosity=SUMMARY\|DETAILED` | Repeatable `-v` / `--verbose` (default compact waves, `-v` full config + per-path summary, `-vv` per-test log, `-vvv` debug trace) |
| `-D`, `--debug` *(removed across all commands, including `cats replay` and `cats generate`)* | Repeatable `-v` / `-vv` / `-vvv` (on fuzzing/linting: `-vvv` full debug trace; on `replay`: `-v` verbose response/diff, `-vv`/`-vvv` debug; on `generate`: `-v` info, `-vv`/`-vvv` debug) |
| `-C`, `--checkContract`, `--includeContract`, `--includeLinters` *(removed from root `cats`)* | `cats lint -c <spec>` (contract linting is now strictly separate from root `cats` fuzzing; `@Linter` checks cannot be included in fuzzing runs, even via `-f` / `--addFuzzers`) |
| `--filterResponseCodes` (`--fc`), `--filterResponseSize` (`--fs`), `--filterResponseWords` (`--fw`), `--filterResponseLines` (`--fl`), `--filterResponseRegex` (`--fr`) | `--ignoreResponseCodes` (`-i`), `--ignoreResponseSize` (`--is`), `--ignoreResponseWords` (`--iw`), `--ignoreResponseLines` (`--il`), `--ignoreResponseRegex` (`--ir`) combined with `-k` (`--skipReportingForIgnored`) |
| `--healthCheck` | `cats smoke` or `--profile health-check` |
| `--createRefData` | `--exportRefData <file>` on `cats run` or `cats triage` |
| `cats replay --reportFolder` | `cats replay -r` / `--report` |
| `cats list --fieldsFuzzerStrategies` (`fieldsFuzzerStrategies`) | `cats list --fieldsFuzzingStrategies` (`fieldsFuzzingStrategies`) |
| `cats fuzz ...` | `cats template ...` (`fuzz` alias removed) |

### Removed colliding single-letter short flags

Single-letter short flags that collided with root options were removed across subcommands:

| Command | Removed short flag(s) | Use in CATS 16.0.0 |
| --- | --- | --- |
| `cats compare` | `-b`, `-t` | `--baseline`, `--target` |
| `cats explain` | `-t` | `--type` |
| `cats generate` | `-l` | `--limit` |
| `cats list` | `-l`, `-s` | `--linters`, `--fieldsFuzzingStrategies` *(note: `-t` is now short for `--tag`)* |
| `cats stats` | `-d`, `-s` | `--detailed`, `--skip` |
| `cats validate` | `-d` | `--detailed` |
| `cats template` | `-d`, `-t` | `--data`, `--targetFields` |
| `cats triage` | `-w` | `--includeWarnings` |

---

## Semantic exit codes, `stdout`/`stderr` separation, `--quiet`, root `--json`, and color policy

### Semantic exit codes (breaking change for runtime errors)

CATS 16.0.0 establishes a uniform five-code exit contract across all commands:

| Exit code | Meaning |
| --- | --- |
| `0` | Execution completed and passed (quality gate, validation, comparison, or smoke check passed). |
| `1` | Execution completed cleanly, but API/spec findings, baseline regressions, smoke `5XX`/auth failures, `cats template` quality-gate violations, or OpenAPI validation errors failed the check or quality gate. |
| `2` | CLI usage, `cats.yml` validation, or invalid/incompatible input error. |
| `3` | Runtime, infrastructure, I/O, unreadable contract, unreachable server (`cats smoke`), or unexpected internal execution error. **(Previously `1` in 15.x.)** |
| `130` | Execution cancelled by the user (`SIGINT` / `Ctrl+C` or TUI `q`). Partial reports are flushed cleanly across commands, TUI, HTTP calls, auth refresh scripts, and functional flows, and the quality gate is marked as not evaluated. |

Update CI scripts that checked specifically for `exit code == 1` to detect crashes/I/O failures: check `!= 0` for any failure, `== 1` for API findings/gate failures, and `== 3` for runtime/infrastructure errors. Note also that **`cats template` now enforces `QualityGateArguments`** (`--failOn`, `--qualityGate`, `--baseline`, `--failOnNewWarnings`, `--failOnNewVariants`, `--failOnNotComparable`) and exits with code **`1`** when findings violate the gate (previously exited `0` even on errors), emitting `exitCode` and `baselineComparison` in `-j` JSON output. On cancelled (`130`) or failed (`3`) runs, the quality gate is explicitly marked as not evaluated.

### `stdout` vs `stderr`, `-v`/`-vv`/`-vvv`, `-q`/`--quiet`, and root `-j`/`--json`

- **Stream separation**: Diagnostic logs, progress bars, banners, and human summaries now write to **`stderr`**. Machine-readable structured output (`-j`/`--json` on every command, `cats compare --markdown`, `cats generate`, and `cats replay --curl`) writes cleanly to **`stdout`** so it can be piped directly to `jq`. If an existing script captures human logs with `cats ... > run.log`, switch to `cats ... > run.log 2>&1` or use `-j`.
- **Unified flush-left console UI & repeatable `-v`/`-vv`/`-vvv`**: `--verbosity` and `-D`/`--debug` (across **all** commands, including `cats replay` and `cats generate`) are replaced by repeatable `-v` (`--verbose`) flags. The default compact output prints a 2-line startup banner, live hairline wave progress (`1/4 Seed` through `4/4 Full`), errors by reason, final counts, and a top distinct problems preview — removing the legacy `[][]` log prefixes and `====` banners. Pass `-v` for full startup configuration, per-path summary, top fuzzers, and unresolved parameters; `-vv` for per-test logs; and `-vvv` for full debug trace. Update any shell scripts that scraped `[][]` lines from `stderr` to consume `-j` / `--json` or `cats-summary-report.json` instead.
- **Root `-j` / `--json`**: Passing `-j` / `--json` to `cats`, `cats lint`, `cats run`, `cats random`, or `cats template` suppresses human progress output and emits a structured JSON summary (`exitCode`, `status`, `reportPath`, `requestsAttempted`, `reportedResults`, `success`, `warnings`, `errors`, `skippedFromReporting`, `qualityGatePassed`, `qualityGateDescription`, `problems`) to `stdout`. Counters are JSON numbers.
- **`-q` / `--quiet`**: Suppresses non-essential console progress, configuration, and summary output. Neither `--quiet` nor `--json` may be combined with `--tui` (exits with code `2`).
- **Terminal color policy**: ANSI colors are now disabled automatically when non-TTY, when `NO_COLOR` is non-empty, or when `TERM=dumb`. Set `FORCE_COLOR=1` or pass `--color` / `--no-color` (accepted on every command) to override.

See [Exit Codes, Streams, and Terminal Output](./getting-started/exit-codes.md).

---

## Collapsed trim and sanitize field fuzzers

In CATS 15.x, 21 field fuzzers were duplicated into 42 separate classes with `TrimValidate` / `ValidateTrim` or `SanitizeValidate` / `ValidateSanitize` suffixes. In CATS 16.0.0, each pair is collapsed into a **single strategy-aware canonical fuzzer** whose expectations adapt dynamically to `--edgeSpacesStrategy` or `--sanitizationStrategy`.

:::warning Update `--fuzzers`, `--skipFuzzers`, custom `profiles:`, and `fuzzersConfig:`
Any configuration referencing `*TrimValidateFuzzer`, `*ValidateTrimFuzzer`, `*SanitizeValidateFuzzer`, or `*ValidateSanitizeFuzzer` will **no longer match** in CATS 16.0.0. Replace those names with the canonical names below.
:::

### Sanitization strategy fuzzers (`--sanitizationStrategy`)

| Removed 15.x fuzzer names | 16.0.0 canonical fuzzer name |
| --- | --- |
| `AbugidasInStringFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `AbugidasInStringFieldsFuzzer` |
| `ControlCharsInStringFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `ControlCharsInStringFieldsFuzzer` |
| `EmojisInStringFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `EmojisInStringFieldsFuzzer` |
| `HangulFillerFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `HangulFillerFieldsFuzzer` |
| `WithinControlCharsInStringFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `WithinControlCharsInStringFieldsFuzzer` |
| `WithinMultiCodePointEmojisInStringFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `WithinMultiCodePointEmojisInStringFieldsFuzzer` *(now governed by `--sanitizationStrategy`)* |
| `WithinSingleCodePointEmojisInStringFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `WithinSingleCodePointEmojisInStringFieldsFuzzer` *(now governed by `--sanitizationStrategy`)* |
| `ZalgoTextInFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `ZalgoTextInFieldsFuzzer` |
| `ZeroWidthCharsInValuesFieldsSanitizeValidateFuzzer` / `...ValidateSanitizeFuzzer` | `ZeroWidthCharsInValuesFieldsFuzzer` |

### Edge-spaces strategy fuzzers (`--edgeSpacesStrategy`)

| Removed 15.x fuzzer names | 16.0.0 canonical fuzzer name |
| --- | --- |
| `LeadingControlCharsInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `LeadingControlCharsInFieldsFuzzer` |
| `LeadingMultiCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `LeadingMultiCodePointEmojisInFieldsFuzzer` |
| `LeadingSingleCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `LeadingSingleCodePointEmojisInFieldsFuzzer` |
| `LeadingWhitespacesInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `LeadingWhitespacesInFieldsFuzzer` |
| `OnlyControlCharsInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `OnlyControlCharsInFieldsFuzzer` |
| `OnlyMultiCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `OnlyMultiCodePointEmojisInFieldsFuzzer` |
| `OnlySingleCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `OnlySingleCodePointEmojisInFieldsFuzzer` |
| `OnlyWhitespacesInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `OnlyWhitespacesInFieldsFuzzer` |
| `TrailingControlCharsInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `TrailingControlCharsInFieldsFuzzer` |
| `TrailingMultiCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `TrailingMultiCodePointEmojisInFieldsFuzzer` |
| `TrailingSingleCodePointEmojisInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `TrailingSingleCodePointEmojisInFieldsFuzzer` |
| `TrailingWhitespacesInFieldsTrimValidateFuzzer` / `...ValidateTrimFuzzer` | `TrailingWhitespacesInFieldsFuzzer` |

---

## Retirement of legacy `T(...)` SpEL reflection & dot-notation standardization

### `T(...)` reflective SpEL expressions removed

Legacy reflective `T(java.time....)` and `T(org.apache.commons.lang3....)` SpEL expressions (`MiniDslParser`) have been **removed** in CATS 16.0.0 and will be treated as literal strings instead of being evaluated. Replace them with zero-reflection `#(...)` shorthand functions and native `expect.that:` expressions:

| CATS 15.x `T(...)` expression (no longer evaluated) | CATS 16.0.0 replacement |
| --- | --- |
| `T(java.util.UUID).randomUUID().toString()` | `#(uuid)` |
| `T(java.time.LocalDate).now()` | `#(today)` |
| `T(java.time.LocalDate).now().plusDays(10)` | `#(todayPlus(10))` |
| `T(java.time.LocalDate).now().minusDays(5)` | `#(todayMinus(5))` |
| `T(java.time.OffsetDateTime).now()` | `#(now)` |
| `T(java.time.OffsetDateTime).now().plusDays(10)` | `#(nowPlusDays(10))` |
| `T(java.time.OffsetDateTime).now().plusHours(2)` | `#(nowPlusHours(2))` |
| `T(org.apache.commons.lang3.RandomStringUtils).randomAlphanumeric(8)` | `#(alphanumeric(8))` |
| `T(org.apache.commons.lang3.RandomStringUtils).randomAlphabetic(6).toUpperCase()` | `#(upper(alpha(6)))` |
| `T(org.apache.commons.lang3.RandomUtils).nextInt(1, 10)` | `#(randomInt(1,10))` |
| `T(java.util.Base64).getEncoder().encodeToString(...)` | `#(base64(...))` |
| `T(java.time.LocalDate).now().isBefore(T(java.time.LocalDate).parse(expiry.toString()))` in `expect.that:` | `response.expiry > '#(today)'` |

Context lookups (`${var}`, `request.<path>`, `path.<param>`, `response.<path>`) are handled by a zero-reflection `ContextExpressionParser`, eliminating GraalVM native-image reflection limitations for dynamic values. An unprefixed `${field}` that is not a saved variable is read from the response first and then from the request.

Two related behaviours changed with the removal of reflection:

- **Method calls on context values are no longer evaluated.** Expressions such as `${name}.toUpperCase()`, `$request.id.substring(0, 3)`, or `response.code.trim()` are no longer invoked; the placeholder is substituted and the rest is kept as literal text. Use `#(upper(${name}))`, `#(substring(${request.id}, 0, 3))`, `#(trim(response.code))`, `#(replace(...))`, and the other [shorthand functions](./advanced-topics/dynamic-values.md) instead.
- **Leftover `T(...)` expressions are reported at the end of a run.** When `headers`, `queryParams`, `refData`, `correlations`, or functional/security flow files still contain `T(...)` expressions, CATS sends them as literal values and prints a notice listing them once fuzzing completes.

### Dot notation standardized

User-facing CLI help, triage remediations, and documentation now standardize on **dot notation** (`shippingAddress.country`, `pet.id`) for nested field paths across `--skipFields`, `--mask`, `--maskFields`, `refData`, `correlations`, and functional flows. Existing YAML files using `#` notation (`shippingAddress#country`) continue to work for compatibility, but dot notation is preferred for all new configuration.

See [Dynamic Values](./advanced-topics/dynamic-values.md).

---

## HTML reports, summary files, JUnit, SARIF, and HAR

- Replace `--reportFormat HTML_JS_CLUSTERS` with `--reportFormat HTML_JS`, or use `HTML_ONLY` for a static report. Both formats include a **Problems** view alongside **All tests**. If your format list already contains `HTML_JS`, remove the `HTML_JS_CLUSTERS` entry.
- Update report integrations that load `error-templates.js`. `HTML_JS` test pages now share problem metadata through `problems.js`. Use `cats-summary-report.json` for automation. `HTML_JS` renders the test table progressively.
- **`cats-summary-report.json` field alignment, proper JSON numbers & ISO-8601 timestamps**: `cats-summary-report.json` now serializes `reportedResults` and `requestsAttempted` (matching `cats -j` and replacing the legacy `totalTests` and `totalRequests` serialized keys; CATS retains read aliases so `cats triage`, `cats compare`, and `--baseline` can still load older saved summaries). All numeric counters, timings, byte counts, and stats across `cats-summary-report.json`, `Test*.json`, `execution_times.json`, `cats smoke -j`, `cats stats -j` (`pathSize`, `operationSize`), and `cats info -j` (`terminalWidth`) are now serialized as **JSON numbers** instead of quoted strings (so expressions like `jq '.errors > 0'` work directly without `tonumber`); only `CatsTestReport.randomSeed` remains a JSON string to preserve full 64-bit precision in JavaScript `JSON.parse()` consumers, and CATS continues to deserialize legacy 15.x string-quoted report numbers cleanly. Both report (`CatsTestReport.timestamp`) and request (`CatsRequest.timestamp`) timestamps are now standardized to **ISO-8601** (`ISO_OFFSET_DATE_TIME`, e.g. `2026-12-17T10:15:30Z`) instead of RFC-1123 strings. Update scripts parsing `cats-summary-report.json`, `Test*.json`, `cats stats -j`, or `cats info -j` that expected string-typed numbers or RFC-1123 timestamps.
- Summaries persist `problems`, the `problemId` on associated test records, active `profile`, `contractOperations`, `volatileFields` (passively learned non-deterministic response paths), and `problemKeyVersion: 1`. Regenerate 15.x reports before triage or baseline comparison. CATS uses the identities stored in the reports, so regenerate both sides when comparing builds that used older problem normalization, including development builds that grouped echoed root JSON strings differently.
- **Cross-stack error fingerprinting & `fingerprinting:` config in `cats.yml`**: Error extraction and masking now cover JSON, XML/SOAP, RFC 9457, HTML, plain text, and 9 runtimes (including prefixed opaque IDs, 64-bit pointer masks, hashed JS/TS chunks, and cross-language library stack frames). Customize masks, library frame prefixes, ignored volatile JSON/XML fields, and generic catch-all error codes via the optional `fingerprinting:` section in `cats.yml` (applied automatically by `cats`, `cats compare`, and `cats triage`).
- **JUnit XML (`--reportFormat JUNIT`)**: `junit.xml` now emits UTF-8 encoding, sanitizes illegal XML 1.0 control characters/surrogates, uses `Locale.ROOT` dot-decimal durations, includes HTTP methods in `<testcase name="TestN - METHOD /path">`, emits semantic `type` attributes (`SERVER_ERROR_5XX`, `TRANSPORT_ERROR`, `CONTRACT_LINT`, `SecurityFindingType` names, `SCHEMA_VALIDATION_FAILURE`, `UNEXPECTED_RESPONSE_CODE`, `UNEXPECTED_BEHAVIOUR`, `PERFORMANCE_THRESHOLD_EXCEEDED`, `ASSERTION_FAILURE`) instead of generic `type="error"`, adds `type="warning"` and `message="WARN - <reason>"` on `<skipped>`, and classifies **`5XX` server crashes and `9XX` transport/I/O errors** as `<error>` (previously only `9XX` errors), while contract/validation/assertion/linter errors are `<failure>`. Update CI parsers if they relied on `5XX` crashes appearing under `<failure>` or on `type="error"`.
- **New report formats (`SARIF`, `HAR`) & offline HAR export**: `--reportFormat` now also supports `SARIF` (OASIS SARIF 2.1.0 `cats-report.sarif` with deduplicated rules, WFC/OWASP tags, `security-severity`, `ProblemKey`-backed `partialFingerprints`, OpenAPI line/column locations, and secret redaction) and `HAR` (constant-memory streaming HTTP Archive 1.2 `cats-report.har` with full header/cookie/URL/body masking), combinable in a single run (e.g., `--reportFormat HTML_JS,JUNIT,SARIF,HAR`). You can also export selected saved tests offline with `cats replay Test12 --exportHar reproducer.har` (combinable with `--exportFlow`).

See [Interpreting Results](./getting-started/interpreting-results.md).

---

## Triage

- Triage now focuses on **error** problems by default. Pass `--includeWarnings` to include warning problems too (`-w` was removed).
- Migrate consumers of `cats triage -j` from `clusters` to `problems[].occurrences[]`, and from `noiseReductionPercent` to `groupingReductionPercent`. Live verification now replays one representative request per occurrence. Keep the referenced `Test*.json` files with the summary.
- Add `--showReproducers` if your workflow expects full `curl` commands in console output. JSON output and `--exportReproducers` continue to include them.
- **`--exportContractPatch` now emits OpenAPI Overlay 1.0.0**: Instead of a raw `paths:` YAML fragment, `cats triage --exportContractPatch contract-overlay.yml` writes a spec-compliant OpenAPI Overlay 1.0.0 document (`overlay: "1.0.0"`, `info`, `actions[].target` with RFC 9535 JSONPath escaping + `update`) covering undocumented `2XX`–`4XX` status codes, undocumented response `Content-Type`s, and (when `--includeResponseFields` is passed) undeclared top-level `2XX` JSON response properties. You can apply overlay files directly on any contract-loading command with `--overlay contract-overlay.yml` (or top-level `overlay:` in `cats.yml`). Update tooling that merged the old raw `paths:` snippet directly.
- Triage returns exit code `2` for an incompatible summary or missing referenced test evidence, and exit code `3` for I/O or internal execution errors.

---

## Baseline gates and `cats compare`

- Remove `--compareScope` and `--failOnNewErrors`. `NEW` error occurrences and `ESCALATED` occurrences (previously warning, now error) always fail comparison. Use `--failOnNewWarnings` to gate on new warnings, `--failOnNewVariants` to gate on new server-message variants at a known crash site or business error code, and `--failOnNotComparable` to gate on unassessed target-side occurrences (all three flags are negatable via `--no-failOnNewWarnings` / `--no-failOnNewVariants` / `--no-failOnNotComparable`).
- `cats compare` now renders a concise summary view by default (run metadata, `Scope` mismatch warning when profiles or fuzzer sets differ, grouped multi-field occurrences, and top-10 `Not comparable` cap); pass `-v` / `--verbose` for full per-occurrence listings, full `Coverage:` explanations, uncapped `Not comparable` entries, and unchanged test-count deltas.
- `cats compare` returns exit code `2` for a missing, malformed, or incompatible report and `3` when an existing report cannot be read.
- Replace `-b` and `-t` with `--baseline` and `--target` (and optionally pass `--markdown` for PR comments / `$GITHUB_STEP_SUMMARY` or `--markdownOut <file>` alongside `-j`):
  ```bash
  cats compare --baseline baseline-report --target current-report
  cats compare --baseline baseline-report --target current-report --markdown
  ```
- Replace count and scope fields in `cats compare -j` consumers with `newOccurrences`, `newVariants`, `escalatedOccurrences`, `fixedOccurrences`, `unchangedOccurrences`, `notComparable`, and `policy` (`{failOnNewWarnings, failOnNewVariants, failOnNotComparable}`). The output also contains `baseline`, `target`, `problemKeyVersion`, `regression`, and `matchedByPattern`. Each occurrence delta also includes optional `reasonDetail` with concrete mixed-status diagnostics when `reason` is `UNSTABLE_SCENARIO`.
- Review the first comparison after regenerating the baseline. Comparison uses evidence-backed occurrence keys (aligned with SARIF `partialFingerprints` and `cats triage -j` `comparisonKeys`), distinguishes `oneOf`/`anyOf` structural variants via `requestShape`, and verifies comparable preconditions / `requestFingerprint` before reporting `NEW` or `FIXED` (a consistent baseline paired with a target-side error always reports `NEW`). Changes in the number of tests alone are informational. An incompatible baseline returns exit code `2`.

See [Quality Gates and Stop Conditions](./getting-started/quality-gates.md#baseline-regression-gating---baseline-and-cats-compare) for comparison states and exit codes.

---

## Functional flows and removal of legacy `FunctionalFuzzer` / `SecurityFuzzer` YAML

- The deprecated path-grouped `FunctionalFuzzer` and `SecurityFuzzer` YAML formats (`cats-global-vars`, top-level `/path:` or `all:` keys, `httpMethod`, `expectedResponseCode`, `output`, `verify`, `checkBoolean`, `targetFields`, `targetFieldTypes`, `stringsFile`) have been removed. Migrate functional and custom security test files to the sequential `steps:` `FunctionalFlowFuzzer` format (`cats run <flow.yml>`, `--functionalFlow <flow.yml>`, or `--securityFlow <flow.yml>`).
- `cats run` now applies `--headers` (`-H`), `--refData` (`-R`), and `--correlations` as lower-precedence request defaults before flow-level and step-level `headers:`, `body:`, `omit:`, `path:`, `query:`, and `correlate:` overrides (step and flow headers now take precedence over `--headers` / `headers.yml`), and replaces `--createRefData` (`refData_custom.yml`) and `*_replaced.yml` templates with `--exportRefData <file>` to export variables captured by `save:`.
- **Flow composition, step tags, typed variables, and load-time validation**: Functional and security flows now support relative `imports:`, step `tags:` with flow-level `stepTags:` / `skipStepTags:` and CLI `--stepTags` / `--skipStepTags`, typed top-level `variables:` (including whole `body: "${var}"` and `headers: "${var}"`), variable-expanded `omit:`, optional `${var?}` placeholders (omitting fields/headers/query params when `null` or unset while `${var}` preserves JSON `null`), explicit `#(int(...))` / `#(float(...))` / `#(bool(...))` / `#(str(...))` type-cast shorthands, and load-time fail-fast validation before sending any HTTP requests.

See [Functional Flow Fuzzer](./fuzzers/special-fuzzers/functional-fuzzer.md#migrating-from-the-legacy-functionalfuzzer-syntax-removed-in-1600) and [Security Fuzzer](./fuzzers/special-fuzzers/security-fuzzer.md#migrating-from-the-legacy-securityfuzzer-syntax-removed-in-1600).

---

## Default value and behavior changes

- **App-reachable defaults for oversized-payload fuzzers & new `--extremePayloads` flag**: Default payload sizes now target application/database faults (staying below common Tomcat/Nginx/Apache/Jetty 8 KB URL limits, Jackson 1,000-digit parser limits, and Express 100 KB body limits) instead of getting rejected at the HTTP container layer:
  - `--largeStringsSize` defaults to **`4096`** (previously `40000`), with URL-parameter Unicode capped at `512` chars, large integer/decimal fuzzers defaulting to `500` digits, unconstrained `StringFieldsRightBoundary` defaulting to `4096` (previously `10000`), unconstrained `OverflowArraySize` defaulting to `1100` items (64 KB cap), unconstrained `OverflowMapSize` defaulting to `510` keys, and `cats template` large payload reduced from `80000` to `4096` chars.
  - `--randomHeadersNumber` defaults to **`1000`** (previously `10000`).
  - Pass **`--extremePayloads`** to restore the classic container-stressing sizes (`40000`-char strings/numbers/arrays, `10010`-key maps, `10000` random headers) with a single flag, or pass explicit `--largeStringsSize` / `--randomHeadersNumber` overrides (which always take precedence).
- **HTTP proxy environment variables (`HTTP_PROXY` / `HTTPS_PROXY` / `ALL_PROXY` / `NO_PROXY`) and JVM `ProxySelector` honored by default**: When `--proxyHost` is unset, CATS no longer forces `Proxy.NO_PROXY`. It now honors standard proxy environment variables (lowercase takes precedence over uppercase; supports HTTP, HTTPS, SOCKS, embedded credentials, and `NO_PROXY` wildcards, domain suffixes, ports, IPv6, and CIDR ranges) and falls back to `ProxySelector.getDefault()`. Pass **`--noProxy`** (or set `NO_PROXY=*`) to bypass all proxies — important for CI runners that export `HTTP_PROXY` globally while fuzzing `localhost` or internal services. See [Running Behind Proxy](./getting-started/proxy-settings.md).
- **Target-unavailable circuit breaker (`--stopAfterConsecutiveUnavailable`, default `50`)**: CATS automatically stops a run after 50 consecutive `502`/`503`/`504` or connection/transport failures across paths, skipping deferred teardown on dead targets and flushing partial results. Set `--stopAfterConsecutiveUnavailable 0` to disable.
- **Declared `OPTIONS` operations are now included in default `--httpMethods` (`-X`)**: Default methods are now `POST, PUT, GET, DELETE, PATCH, HEAD, OPTIONS` (previously `OPTIONS` was excluded). Pass `--skipHttpMethods OPTIONS` if your contract declares `OPTIONS` endpoints you want to exclude.
- **`--preseedCollectionGets` now defaults to `true`**: Before normal fuzzing waves, CATS automatically runs up to `--maxPreseedCollectionGets` (default `20`) unparameterized collection `GET` operations to harvest existing resource IDs into `RuntimeResourcePool`. Pass `--no-preseedCollectionGets` to disable.
- **HTTP redirects (`301`/`302`/`303`/`307`/`308`) are not followed by default**: Opt in to bounded same-origin redirect following with `--followRedirects` / `--maxRedirects <N>` (cross-origin redirects and `https -> http` downgrades are never followed; redirect loops are reported as `Redirect loop detected`, WFC `930`, and full hop chains are saved in `Test*.json`, HTML, HAR 1.2, and TUI).
- **Multi-identity `--wfcAuth` behavior**: When neither `--wfcAuthName` nor `--wfcAuthUsers` is passed, CATS continues to rotate entries per operation on `401`/`403` **and** now automatically activates multi-identity access-policy oracles (`ResourceExistenceLeakage`, `AuthenticatedRejectedAsAnonymous`, `AnonymousAccessWhereDenied`) across all entries in the WFC file. Pass `--wfcAuthName <name>` to restrict to one identity, or `--wfcAuthUsers <u1,u2|all>` to pin primary + secondary identities without per-operation rotation.
- **Session- and server-disrupting operations are automatically deferred**: Operations identified as session-invalidating (`logout`, password change, token revocation, self/session deletes) or server-disrupting (admin maintenance toggles) are automatically deferred until after normal waves and continuous exploration (unless an explicit `pathsRunOrder:` is configured).
- **`GET`, `DELETE`, and `OPTIONS` request bodies**: Operations that declare a supported `requestBody` on `GET`, `DELETE`, or `OPTIONS` now generate and send request payloads.
- **`--allowDifferentCaseEnumValues` now defaults to `false`**: `EnumCaseVariantFieldsFuzzer` expects `4XX` by default (matching OpenAPI case sensitivity and `--strictTypes`). Pass `--allowDifferentCaseEnumValues` if your API intentionally accepts case-insensitive enum values.
- **`--useRequestBodyExamples` and `--useSchemaExamples` now default to `true`**: All four OpenAPI example sources (request body, response body, schema, and property examples) are enabled by default and can be disabled together with `--no-useExamples` or individually with `--no-useRequestBodyExamples`, `--no-useResponseBodyExamples`, `--no-useSchemaExamples`, and `--no-usePropertyExamples`.
- **`--checkUpdate` now defaults to `false`**: Pass `--checkUpdate` explicitly to enable startup version checks.
- **`cats generate` `--selfReferenceDepth` (`-L`) now defaults to `2`**: Matches the fuzzing default so `cats generate` and `cats` produce identical payloads for the same `--seed`.
- **`--headers` vs. `-H` (`--header`)**: `-H` (`--header`) passes inline `name=value` headers across all commands (including `cats template` and `cats replay`), while `--headers=FILE` loads a YAML headers file. Inline parameter flags also provide long aliases (`-Q` / `--queryParam`, `-R` / `--refDataParam`, `-P` / `--urlParam`).
- **`--skipFields` skips across all fuzzers by default**: `--skipFields` now excludes the specified fields (and their nested subfields) across all fuzzers without requiring a leading `!` prefix, using dot notation (`shippingAddress.country`; `#` notation remains supported).
- **Unanchored `--matchResponseRegex` (`--mr`) and `--ignoreResponseRegex` (`--ir`)**: Response regex matching now searches anywhere in the response body (`.find()`) instead of requiring a full-body match (`.matches()`). Use `^...$` when you want to anchor to the entire response body.
- **Unified `--mask`, scoped `--maskHeaders` / `--maskFields`, and body secret masking**: `--mask` masks matching headers, query parameters, and request/response body fields (`$$fieldName` in requests for replay, `[REDACTED]` in responses), while `--maskHeaders` (headers only) and `--maskFields` (body fields only) prevent header/field name clashes (such as `host`, `date`, or `content-type`). `refData` and flow fields populated from `$$ENV_VAR` are masked automatically (with value-checked response redaction to avoid over-masking unrelated endpoints) while keeping fuzzer mutations on body fields and query parameters visible. `cats replay` and `cats triage --verify` resolve masked body placeholders with proper JSON/form escaping, and `cats replay` accepts `-R` (`--refDataParam`) to override masked body fields.
- **Refocused `--profile quick` (54 app-focused fuzzers)**: In CATS 16.0.0, `--profile quick` is refocused as a fast **every-build CI/CD suite targeting application-level negative validation, boundaries, domain rules, and stateful behavior** (54 fuzzers, ~3× fewer requests on large APIs than before). Server/framework/parser plumbing (`UnsupportedContentTypesHeaders`, `DummyContentTypeHeaders`, `HttpMethods`, `MalformedJson`, `MultipartMalformedBoundary`, `MultipartMissingPartHeaders`) and multi-payload scanners (`SqlInjectionInStringFields`, `NumericValuesInStringFields`, `MassAssignment`) were removed from `quick` in favor of app-focused structural, boundary, domain-rule, and stateful fuzzers (`NullElementsInArrayFields`, `AllFieldsAtMaxBoundary`, `ExclusiveBoundaryNumbersInNumericFields`, `NonMultipleOfNumbersInNumericFields`, `UnderflowArraySizeFields`, `UnderflowMapSizeFields`, `DuplicateItemsInUniqueArraysFields`, `ConstAndNotSchemaFields`, `OneOfMultipleBranchesMergedFields`, `SwapDiscriminatorValuesFields`, `ReadOnlyFieldsMassAssignment`, `SensitiveDataExposure`, `PatchOmittedFieldsClobber`, `PartialUpdatePut`, `PaginationLimitHonored`, `FilterParameterHonored`, `CheckDeletedResourcesNotAvailable`, `RejectedUpdateSideEffects`, `CheckReadsStillWork`, and query/domain crash finders). If a CI job relied on `quick` to run SQLi, Mass Assignment, type-coercion, or HTTP-protocol checks, switch to `--profile ci`, `--profile security`, or `--profile type-coercion`.
- **Expanded contract linting (`58` → `68` linters), `cats lint --portfolio` (`13` portfolio linters), and custom declarative `--rules`**: `cats lint` now runs **10 additional contract linters** (`UnresolvedRefAndSiblingsLinter`, `CompositionAndNullabilitySemanticsLinter`, `RegexSemanticsAndPortabilityLinter`, `SchemaDirectionMutabilityLinter`, `IdempotencyAndPatchSemanticsLinter`, `StatusCodeAndHeaderSemanticsLinter`, `SecurityTransportAndAuthHygieneLinter`, `ParameterIntegrityAndSerializationLinter`, `PathAmbiguityAndHygieneLinter`, `SchemaTypeAndFormatHygieneLinter`), inspects raw OpenAPI ASTs where Swagger Parser normalizes defaults/coercions, and validates `MediaType`, parameter, header, object, and composed schema examples in `SchemaValueConformanceLinter`. Existing specs that passed 15.x `cats lint` may surface new findings—use `--skipLinters` or `--idempotencyHeader <name>` to tune expectations. Cross-contract portfolio linting is available via `cats lint --portfolio <path-or-glob>` (13 built-in `@PortfolioLinter` checks covering route/operation collisions, effective write auth & OAuth2 scope drift, server/exposure boundaries, shared enums, resource IDs, `allOf`-flattened component schemas & `additionalProperties` posture, pagination envelopes, error envelopes/statuses, headers, naming, and domain fields; mutually exclusive with `-c` / `--contract`, exiting with code `2` if combined). Both `-c` and `--portfolio` also support custom declarative YAML rulesets via `--rules <file.yml>` and `--rulesOnly` aligned with `flows.yml` syntax.
- **Profile customization (`--addFuzzers`, `extends:` inheritance, exact profile matching) & cleaner wave console output**: Append extra fuzzers on top of `--profile` with `--addFuzzers`, compose custom profiles in `cats.yml` or `--profileFile` using `extends:` (single parent or ordered list of parents), and rely on exact normalized name matching for profile `fuzzers:` entries. In the default console UI, empty execution wave rows are suppressed, active waves are numbered dynamically, and ignored profiles (when `--fuzzers` is explicitly passed) are hidden from the banner and summary.
- **Discriminator inference, `--discriminatorCasing UPPERCASE`, and runtime pool hardening**: CATS now infers missing discriminator values from contract enums and descriptions during request generation and response validation, adds `UPPERCASE` to `--discriminatorCasing`, enforces target schema primitive types when substituting values from `RuntimeResourcePool`, passively learns `406 Not Acceptable` wildcard `Accept: */*` fallbacks, defers `OnlyRequiredFields` for already-seeded operations in Wave 1, and adds `ErrorGuidedInputRepairFuzzer` to the `coverage` profile (11 fuzzers).
- **Fuzzer oracle refinements**:
  - `DuplicateKeysFieldsFuzzer` now accepts both `2XX` and `4XX` responses (failing on `5XX` server errors).
  - `IdempotencyKeyConflictFuzzer` now accepts `409` in addition to `400`/`422`.
  - `HttpMethodsFuzzer` now accepts `4XX` when an undocumented HTTP method is shadowed by a sibling path template.
  - `EmptyStringsInFieldsFuzzer`, `DecimalNumbersInIntegerFieldsFuzzer`, and `ReplaceArraysWithPrimitivesFieldsFuzzer` now respect `--no-strictTypes` (and `EmptyStringsInFieldsFuzzer` allows `2XX` or `4XX` for empty enum strings when lenient types or defaults apply).
  - `BaseFieldsFuzzer` accounts for URL transport rejections (NUL bytes / oversized URL parameters), `StringFieldsRightBoundaryFuzzer` caps right-boundary lengths for enums and fixed formats, and control-character header fuzzers (`Leading`/`Only`/`TrailingControlCharsInHeadersFuzzer`) disable response content-type matching.
  - `refData` overrides are applied consistently across field fuzzers without overwriting the actively mutated field.

---

## Configuration scoping, correlations, and dynamic values

- **Unified `.` field paths and HTTP method scoping**: `refData`, `headers`, and `correlations` (inline in `cats.yml` or in standalone YAML overlays) all support exact paths, wildcard prefixes (`/orders*`), and HTTP method scoping (`"POST /orders"`, `"PUT /orders*"`). Dot-notation (`shippingAddress.country`) and `#`-notation are normalized and respected by boundary fuzzers and `RuntimeResourcePool`.
- **Correlation evaluation order and `!=` on absent fields**: Required-field analysis for `correlations` now runs after static `refData` overrides are applied, and `!=` evaluates to `false` when the left-hand field is absent from the payload (use `is null` to test absence).
- **Embedded `$$ENV_VAR`, auto-registered `#(<openApiFormat>)` shorthands, and `expect.that:` operators**: `$$ENV_VAR` resolves both as a standalone value (`"$$API_AUTH"`) and embedded inside strings (`"Bearer $$API_TOKEN"`). Standalone `#(...)` expressions preserve boolean and numeric JSON types, and all registered CATS OpenAPI format generators are automatically available as `#(<format>)` shorthands (e.g. `#(iban)`, `#(cardnumber)`, `#(currencyCode)`). Expression evaluation in `flows.yml`, `correlations.yml`, and `--rules` now supports `not contains` / `not matches` and performs exact element matching for `contains` / `not contains` on JSON arrays.

---

## Blackbox mode

`--blackbox` (`-b`) now retains `5XX` server errors except `501` and high-severity security findings with explicit `CONFIRMED` confidence. A confirmed finding can trigger your CI gate even if the HTTP status is `2XX`. `FIRM`, `TENTATIVE`, unassessed, and keyword-only security findings are informational in blackbox mode, including under `--strict`.

- For the previous status-code filter, replace `-b` with `-i 2xx,4xx,501`.
- Explicit ignores still apply. For example, `-b -i 2xx` suppresses confirmed findings returned with a `2XX` response.
- Use the ordinary reporting mode and retain successful transactions when collecting evidence for `cats triage --exportRefData`.

See [Blackbox Mode](./getting-started/running-cats.md#blackbox-mode).

---

## WFC exports

Update category mappings and review changes in distinct-fault totals. These dedicated CATS categories apply when the pinned WFC catalog has no corresponding category.

| Finding | Previous category | 16.0.0 category |
| --- | --- | --- |
| Server-side template injection | `907` | `913 CATS_SSTI` |
| XML external entity injection | `907` | `914 CATS_XXE` |
| Path traversal | `309` | `915 CATS_PATH_TRAVERSAL` |
| Path normalization ACL bypass | *(new)* | `927 CATS_PATH_NORMALIZATION_ACL_BYPASS` |
| `HEAD` authentication bypass | *(new)* | `928 CATS_HEAD_AUTH_BYPASS` |
| `HEAD` HTTP semantics violation | *(new)* | `929 CATS_HEAD_SEMANTICS_VIOLATION` |
| HTTP redirect loop | *(new)* | `930 CATS_REDIRECT_LOOP` |

CATS 16.0.0 also adds passive WFC `105`/`111` (`204`/`205` non-zero `Content-Length`), passive WFC `201` (`Allow` header contract conformance on `405` and `2XX` `OPTIONS`), WFC `304`/`305`/`307` (access-policy oracles), and WFC `310` (opt-in Wave 5 `--inferUndocumentedPaths`, attributed to the originating declared operation).

For OpenAPI runs, WFC endpoint IDs and coverage now use declared operations. Eligible faults from a synthetic HTTP method can be attributed to a declared operation on the same path. The underlying test is still available in the report evidence. HTTP 500 fault contexts also mask echoed root-primitive JSON string inputs as `<INPUT>` consistently with structured JSON payloads.
