---
sidebar_position: 2
description: All CATS arguments
---

# Arguments

The complete, version-specific list is always available with `cats --help`.
The options below are grouped by purpose and apply to the OpenAPI fuzzing
command unless noted otherwise. Most long options accept either `--name=value`
or `--name value`.

:::tip Canonical camelCase & transparent kebab-case
All canonical long CLI options use **camelCase** (e.g., `--skipFuzzers`, `--exportRefData`, `--includeWarnings`). CATS also transparently accepts kebab-case long options on the command line (e.g., `--skip-fuzzers`, `--export-refdata`, `--include-warnings`, `--no-strict-types`) by normalizing them to the canonical camelCase option on the active command. In `cats.yml`, always use canonical camelCase option names.
:::

:::tip Options before a subcommand
Options shared with a subcommand can be placed on either side of its name: `cats -s http://localhost:8080 --seed 42 smoke -c openapi.yml` is the same as `cats smoke -c openapi.yml -s http://localhost:8080 --seed 42`. When both are present, the value after the subcommand wins. Headers (`-H`) are merged. Options required by a subcommand must be placed after its name.

`cats run`, `cats random` and `cats generate` have their own scope options. Root options which select operations (`--paths`, `--httpMethods`, `--tags`, `--operationIds`, their `--skip*` variants, and `--skipDeprecatedOperations`) placed before these commands stop the execution with exit code `2`.
:::

## Contract, service, and project configuration

- `-c, --contract=FILE` supplies the OpenAPI contract.
- `-s, --server=URL` supplies the base URL of the service. It takes precedence over contract servers which still have variables without a value, such as `https://{tenant}.example.com`.
- `--overlay=FILE,...` applies one or more OpenAPI Overlay 1.0/1.1 YAML/JSON files to the contract in supplied order (repeatable or comma-separated; also supported via top-level `overlay:` in `cats.yml`).
- `--strictOverlay` fails fast with exit code `2` if any OpenAPI Overlay action target matches zero nodes. Default: `false`.
- `--configFile=FILE` loads unified schema-validated project configuration from a YAML file (`cats.yml` / `cats.yaml`). Supported uniformly across all subcommands. If `--configFile` is not supplied, CATS automatically discovers `cats.yml` / `cats.yaml` in the local contract directory or walking upward from the working directory to `.git`. Legacy `.properties` config files are no longer supported in 16.0.0. See [Project Configuration (`cats.yml`)](../getting-started/project-config.md).
- `--contentType=TYPE` overrides the MIME type used for content-type negotiation versioning.
- `--[no-]followRedirects` enables opt-in same-origin HTTP redirect following (`301`, `302`, `303`, `307`, `308`) up to `--maxRedirects` hops. Cross-origin redirects and `https -> http` downgrades are never followed. Default: `false`.
- `--maxRedirects=NUMBER` sets the maximum number of same-origin HTTP redirects to follow per request. Setting a positive value enables redirect following unless `--no-followRedirects` is supplied; `0` disables redirects. Default: `0` (or `10` when `--followRedirects` is set).
- `--callTimeout=SECONDS` sets the maximum total time for an HTTP call (`0` disables the limit). Default: `20`.
- `--connectionTimeout=SECONDS` sets the connection timeout. Default: `10`.
- `--readTimeout=SECONDS` sets the maximum response read inactivity. Default: `10`.
- `--writeTimeout=SECONDS` sets the maximum request write inactivity. Default: `10`.
- `--maxResponseBytes=BYTES` sets the maximum number of decompressed response-body bytes to capture per HTTP call (`0` disables the limit). Default: `10485760`.
- `--maxRequestsPerMinute=NUMBER` limits request throughput. Default: `10000`.
- `--maxRateLimitRetries=NUMBER` sets the retry limit for `429` and for `503` with `Retry-After`. Default: `3`. Use `0` to disable retries.
- `--maxRetryAfterInSec=SECONDS` caps each rate-limit retry wait. Default: `30`.
- `--userAgent=VALUE` sets the `User-Agent` header. Default: `cats/VERSION`.

## Authentication and request data

- `--basicAuth=USER:PASSWORD` supplies HTTP basic authentication.
- `--authRefreshInterval=SECONDS` (`--ari`) controls how often CATS refreshes credentials.
- `--authRefreshScript=SCRIPT` (`--ars`) runs a script to obtain refreshed credentials. Headers whose value is `auth_script` are replaced with the script output. *(Ignored for security in auto-discovered `cats.yml`; pass `--configFile` explicitly or supply on the CLI.)*
- `--sslKeystore=FILE`, `--sslKeystorePwd=PASSWORD`, and `--sslKeyPwd=PASSWORD` configure mutual TLS (client certificate and private key).
- `--insecure` disables TLS certificate and hostname verification. Use only for trusted test environments.
- `--envFile=FILE` loads fallback environment variables from a dotenv file instead of the auto-detected `./.env`.
- `--noEnvFile` disables automatic loading of `./.env`.
- `--proxyHost=HOST` and `--proxyPort=PORT` configure an explicit proxy server (overriding environment variables and JVM defaults). When unset, CATS automatically honors `HTTP_PROXY` / `HTTPS_PROXY` / `ALL_PROXY` / `NO_PROXY` (and lowercase variants) and falls back to `ProxySelector.getDefault()`.
- `--noProxy` bypasses all environment, JVM, and configured proxies (useful when global `HTTP_PROXY` variables are set in CI while targeting local or internal services). See [Running Behind Proxy](../getting-started/proxy-settings.md).
- `--headers=FILE` loads per-path headers from YAML. `-H, --header name=value` adds a header globally.
- `--queryParams=FILE` loads per-path query parameters from YAML. `-Q, --queryParam name=value` adds a query parameter globally.
- `--refData=FILE` loads fixed values required for valid business requests. `-R, --refDataParam name=value` adds reference data globally.
- `--correlations=FILE` (`--correlate=FILE`) loads cross-field correlation rules (`when`/`then` `set` or `omit`) applied to request payloads across live HTTP commands.
- `--urlParams=name:value,...` (or `name=value,...`) replaces path parameters globally. `-P, --urlParam name=value` is the equivalent global parameter form.
- `--functionalFlow=FILE` is deprecated and prints a warning. Use `cats run <flow.yml>` instead. The option remains available for existing files which mix request steps with `fuzz:` steps in the same sequence.
- `--securityFlow=FILE` supplies the `steps:` + `fuzz:` flow configuration used by `SecurityFuzzer` (replaces `--securityFuzzerFile` from 15.x).
- `--stepTags=TAG,...` (`--stepTag`) includes only functional or security flow steps matching at least one tag (overrides flow-level `stepTags:` without affecting OpenAPI `--tags`).
- `--skipStepTags=TAG,...` (`--skipStepTag`) excludes functional or security flow steps matching any listed tag (overrides flow-level `skipStepTags:`).
- `--exportRefData=FILE` writes a `--refData` YAML file populated with variables captured by `FunctionalFlowFuzzer`.
- `--wfcAuth=FILE` loads a Web Fuzzing Commons authentication YAML/JSON file. CATS resolves the selected entry and applies its headers, cookies, or query parameters.
- `--wfcAuthName=NAME` selects a single entry from `--wfcAuth`; if neither `--wfcAuthName` nor `--wfcAuthUsers` is provided, CATS starts with the first entry, rotates entries per operation on HTTP `401`/`403`, and runs multi-identity access-policy oracles across all entries.
- `--wfcAuthUsers=NAME,...|all` activates multiple WFC auth entries concurrently (first entry pinned as primary for fuzzing; remaining entries used as secondaries for access-policy oracles; cannot be combined with `--wfcAuthName`).

See [Authentication](../getting-started/authentication) for the built-in
authentication options and [WFC authentication](../getting-started/wfc-auth)
for Web Fuzzing Commons configuration.

## Fuzzer selection and scope

- `-f, --fuzzers=FUZZER,...` (`--fuzzer`) runs only matching fuzzers. Full or partial names are accepted. Use `cats list --fuzzers` to see the current names.
- `--addFuzzers=FUZZER,...` (`--addFuzzer`) adds extra fuzzers on top of the selected `--profile` (or `--fuzzers`). Full or partial names are accepted, and entries can be combined with `--skipFuzzers`.
- `--skipFuzzers=FUZZER,...` (`--skipFuzzer`) ignores matching fuzzers. Scope a skip to an HTTP method with `METHOD=Fuzzer1;Fuzzer2` or to a method and an exact or wildcard path with `"METHOD /path*=Fuzzer1"`. Quote scoped entries in the shell. These entries also work under `options.skipFuzzers` in `cats.yml` and combine with extension-based skips.
- `--skipFuzzersForExtension=EXTENSION=VALUE:Fuzzer1,Fuzzer2` (`--skipFuzzerForExtension`) skips fuzzers for endpoints having a matching OpenAPI extension.
- `--mode=ALL|NEGATIVE|POSITIVE` selects all scenarios, only negative scenarios, or only positive/happy-path scenarios. Default: `ALL`.
- `--profile=security|quick|compliance|ci|coverage|crash|type-coercion|health-check|full` selects a built-in or `cats.yml`-defined fuzzer profile. Default: `full`.
- `--profileFile=FILE` loads custom fuzzer profiles from YAML (supports `extends:` single- or multi-parent inheritance).
- `-F, --checkFields` runs only Field Fuzzers.
- `-A, --checkHeaders` runs only Header Fuzzers.
- `-T, --checkHttp` runs only HTTP Fuzzers.
- `-W, --includeWhitespaces`, `-E, --includeEmojis`, and `-U, --includeControlChars` enable the corresponding opt-in fuzzers. *(Contract and portfolio linters are run exclusively via `cats lint`.)*
- `-p, --paths=PATH,...` (`--path`) limits execution to selected paths.
- `--skipPaths=PATH,...` (`--skipPath`) excludes paths.
- `--operationIds=ID,...` (`--operationId`) limits execution to selected operation IDs.
- `--skipOperationIds=ID,...` (`--skipOperationId`) excludes operation IDs.
- `-t, --tags=TAG,...` (`--tag`) limits execution to selected tags.
- `--skipTags=TAG,...` (`--skipTag`) excludes tags.
- `--changedSince=SOURCE` scopes fuzzing to OpenAPI operations added or modified since the given base spec (local file, URL, or `git:<ref>:<path>` such as `git:main:openapi.yml`, including transitive `$ref` edits). Upstream producers are automatically run in `SEED_ONLY` mode to populate `RuntimeResourcePool`. Cannot be combined with `--inferUndocumentedPaths`.
- `--failOnBreakingChanges` exits with code `1` when `--changedSince` detects high-confidence breaking contract changes. Default: `false`.
- `-X, --httpMethods=METHOD,...` (`--httpMethod`) limits execution to selected HTTP methods (`POST, PUT, GET, DELETE, PATCH, HEAD, OPTIONS` by default; `TRACE` is also supported when explicitly included).
- `--skipHttpMethods=METHOD,...` (`--skipHttpMethod`) excludes HTTP methods.
- `--skipDeprecatedOperations` excludes deprecated API operations. Default: `false`.
- `--skipFields=FIELD,...` (`--skipField`) excludes the specified fields and their nested subfields from all fuzzers. Use dot notation (`address.city`; `#` notation is also supported).
- `--skipHeaders=HEADER,...` (`--skipHeader`) excludes headers from all fuzzers.
- `--fieldTypes=TYPE,...` (`--fieldType`) and `--fieldFormats=FORMAT,...` (`--fieldFormat`) include only matching OpenAPI field types or formats.
- `--skipFieldTypes=TYPE,...` (`--skipFieldType`) and `--skipFieldFormats=FORMAT,...` (`--skipFieldFormat`) exclude matching OpenAPI field types or formats.

## Processing

- `--fieldsFuzzingStrategy=ONEBYONE|PAIRWISE|SIZE|POWERSET` selects the field-removal strategy. Default: `ONEBYONE`.
- `--interactionStrength=2|3` sets optional-field interaction coverage for `PAIRWISE`. Default: `2`. See [Remove Fields](../fuzzers/field-fuzzers/remove-fields.md).
- `--maxFieldsToRemove=NUMBER` limits fields removed by the `SIZE` strategy.
- `--limitFuzzedFields=NUMBER` limits request fields selected for fuzzing. `0` means all fields.
- `--largeStringsSize=NUMBER` controls the size of generated large strings (and derived large numbers, unconstrained right-boundary strings, arrays, and maps). Default: `4096` (`512` for URL-parameter Unicode, `500` digits for large numbers, `1100` items / `64 KB` for unconstrained arrays, `510` keys for unconstrained maps), or `40000` with `--extremePayloads`.
- `--randomHeadersNumber=NUMBER` controls the number of generated random headers. Default: `1000`, or `10000` with `--extremePayloads`.
- `--extremePayloads` switches oversized-payload fuzzers from the default app-reachable sizes to extreme container-stressing sizes (`40000`-char strings/numbers/arrays, `10010`-key maps, `10000` random headers). Explicit `--largeStringsSize` or `--randomHeadersNumber` values still take precedence. Default: `false`.
- `-L, --selfReferenceDepth=NUMBER` limits generated depth for cyclic request objects. Default: `2`.
- `--limitXxxOfCombinations=NUMBER` limits generated `oneOf`/`anyOf` combinations. Default: `20`.
- `--resolveXxxOfCombinationForResponses` is deprecated and has no effect. Responses are always validated against all their `oneOf`/`anyOf` schemas.
- `--discriminatorCasing=STYLE` chooses the casing for discriminator values when the contract has no explicit enum, mapping, or inferred description value. Supported styles include `PascalCase`, `camelCase`, `UPPER_SNAKE_CASE`, `lower_snake_case`, `kebab-case`, `UPPERCASE`, and `lowercase`. Default: `UPPER_SNAKE_CASE`.
- `--oneOfSelection=name=value,...` (`--anyOfSelection=name=value,...`) selects discriminator values when multiple request payloads are possible.
- `--[no-]useDefaults` controls whether schema defaults are used. Default: `true`.
- `--[no-]useExamples` enables or disables the contract's request, schema, property, and response examples together.
- `--[no-]usePropertyExamples`, `--[no-]useRequestBodyExamples`, `--[no-]useResponseBodyExamples`, and `--[no-]useSchemaExamples` control individual example sources. Default: `true` for all four. Examples which do not match their schema are not used for generated requests. See [Schema Composition](../advanced-topics/composition.md#examples).
- `--[no-]cachePayloads` reuses generated payload examples for the same schema. Default: `true`.
- `--[no-]reuseSuccessfulResources` controls whether successful request baselines and correlated resource values from `2XX` responses are reused in later requests. Default: `true`. See [Runtime resource reuse](../advanced-topics/runtime-resource-reuse).
- `--[no-]preseedCollectionGets` runs selected unparameterized collection `GET` operations without required parameters before normal path fuzzing to capture existing resource identifiers. Default: `true`.
- `--maxPreseedCollectionGets=NUMBER` limits the number of collection `GET` requests sent by `--preseedCollectionGets` (`0` sends none). Default: `20`.
- `--[no-]inferUndocumentedPaths` enables opt-in Wave 5 to infer undocumented partial/ancestor and previous-version (`v(N-1)`) paths from the OpenAPI contract, filter soft-404/SPA catch-alls with sibling canaries, report accessible shadow endpoints (WFC `310`), and run targeted security/HTTP fuzzers on confirmed live hits. Default: `false`.
- `--maxInferredPaths=NUMBER` limits the number of inferred undocumented paths probed by `--inferUndocumentedPaths` (`0` probes none). Default: `25`.
- `--[no-]strictTypes` expects `4XX` for type-coercion scenarios; `--no-strictTypes` permits both `4XX` and `2XX` responses. Default: `true`.
- `--allowInvalidEnumValues` expects `2XX` when invalid enum values are sent. Default: `false`.
- `--[no-]allowDifferentCaseEnumValues` controls whether `EnumCaseVariantFieldsFuzzer` expects `2XX` (`true`) or `4XX` (`false`) when sending case-variant enum values. Default: `false`.
- `--edgeSpacesStrategy=VALIDATE_AND_TRIM|TRIM_AND_VALIDATE` controls expectations for leading, trailing, or only-invisible-character field fuzzers. Default: `TRIM_AND_VALIDATE`.
- `--sanitizationStrategy=SANITIZE_AND_VALIDATE|VALIDATE_AND_SANITIZE` controls expectations for Unicode control characters, emojis, abugidas, Hangul fillers, zalgo text, and zero-width characters. Default: `SANITIZE_AND_VALIDATE`.
- `--http2PriorKnowledge` forces HTTP/2 without falling back to HTTP/1.x.
- `--rfc7396` uses `application/merge-patch+json` for PATCH requests.
- `--checkAllowHeader` checks that responses to HTTP-method fuzzers contain a correct `Allow` header.
- `--seed=NUMBER` makes random value generation deterministic. Without it, CATS picks a seed and prints it in the banner. See [Reproducible runs](../getting-started/running-cats.md#reproducible-runs).
- `--responseStatusField=FIELD` reads the real HTTP status from a field of the JSON response, for APIs which return errors inside HTTP `200` responses. See [Response Status Mapping](../advanced-topics/response-status-mapping.md).
- `-d, --dryRun` prints the planned test count for each operation without sending test requests. Available for `cats` and `cats smoke`; with other commands it stops the execution with exit code `2`.
- `-b, --blackbox` retains `5XX` server errors except `501` and high-severity security findings with explicit `CONFIRMED` confidence. See [Blackbox Mode](../getting-started/running-cats.md#blackbox-mode).
- `--includeAllInjectionPayloads` uses the complete SQL, XSS, command, and NoSQL injection payload sets instead of the curated top ten per type.

:::note Retired standalone file flags in 16.0.0
The non-YAML standalone file flags `--fuzzersConfig`, `-K`/`--errorLeaksKeywords`, and `--pathsRunOrder` were removed in CATS 16.0.0. Configure `fuzzersConfig:`, `errorLeaksKeywords:`, and `pathsRunOrder:` inside [`cats.yml`](../getting-started/project-config.md) instead.
:::

## Response handling and reporting

- `-i, --ignoreResponseCodes=CODE,...` (`--ic`), `--ignoreResponseSize=SIZE,...` (`--is`), `--ignoreResponseWords=COUNT,...` (`--iw`), `--ignoreResponseLines=COUNT,...` (`--il`), and `--ignoreResponseRegex=REGEX` (`--ir`) treat matching responses as success.
- `--ignoreResponseContentTypeCheck` (`--it`), `--ignoreResponseBodyCheck` (`--ib`), `--ignoreErrorLeaksCheck` (`--ie`), and `--ignoreResponseCodeUndocumentedCheck` (`--iu`) disable the corresponding checks.
- `--checkFieldInResponse` requires `4XX` error responses to also contain the name of the fuzzed field when response schema validation is active. Default: `false`.
- `-k, --skipReportingForIgnored` (`--sri`) omits results matching ignored response conditions. `--skipReportingForSuccess` (`--srs`) and `--skipReportingForWarning` (`--srw`) omit successful or warning results.
- `--maxResponseTimeInMs=MILLISECONDS` reports successful responses exceeding the limit as errors.
- `-o, --output=DIR` selects the report directory. Default: `cats-report`.
- `--reportFormat=HTML_JS|HTML_ONLY|JUNIT|WFC_REPORT|SARIF|HAR,...` selects one or more comma-separated report formats to generate in the same run (for example `--reportFormat HTML_JS,JUNIT,SARIF,HAR`). Default: `HTML_JS`.
- `--maxHtmlPerProblem=NUMBER` limits the HTML test pages written for each combination of operation, result and result reason. All `TestN.json` files are still written. `0` means no limit. Default: `0`.
- `--summaryOnly` writes only the summary files (such as `index.html`, `cats-summary-report.json`, `junit.xml` and `cats-report.sarif`) without the `TestN.html` and `TestN.json` files. See [Reducing the report size](../getting-started/filtering-reports.md#reducing-the-report-size).
- `--timestampReports` places each run in a timestamped subdirectory.
- `--printExecutionStatistics` prints endpoint/method timing summaries.
- `--printDetailedExecutionStatistics` prints per-request timing details.
- `--printProgress` prints URLs matching the configured filters.
- `--tui` runs OpenAPI fuzzing in the interactive terminal interface (cannot be combined with `--dryRun`, `--json`, or `--quiet`).
- `--tuiMaxResults=NUMBER` controls how many recent test details the TUI retains. Default: `10000`.
- `-v, --verbose` increases console output verbosity (replaces `--verbosity` and `-D`/`--debug` across all commands in 16.0.0). Repeat for more detail: default (compact 2-line banner + hairline wave progress + distinct problems preview), `-v` (full configuration, per-path summary, top fuzzers, unresolved parameters), `-vv` (per-test execution log), `-vvv` (full debug trace with all internal logs and stacktraces).
- `--[no-]checkUpdate` controls startup version checks. Default: `false`.
- `--[no-]color` enables or disables coloured console output. Automatically respects `NO_COLOR`, `FORCE_COLOR`, `TERM=dumb`, and TTY detection.
- `-j, --json` outputs structured execution results to `stdout` in JSON format and suppresses human console progress on `stderr` (supported on every command including root `cats`, `lint`, `run`, `random`, and `template`).
- `-q, --quiet` suppresses non-essential console progress, configuration, and summary output.
- `-l, --log=PACKAGE:LEVEL,...` sets custom package log levels.
- `-O, --onlyLog=LEVEL,...` includes only selected log levels.
- `-g, --skipLog=LEVEL,...` excludes selected log levels.
- `--mask=NAME,...` masks matching headers, query parameters, and request/response body fields (supports leaf names like `password`, parent objects like `credentials`, and nested/array paths like `credentials.clientSecret` or `items[*].password`) in console output and report files. Request values are replaced with `$$name` for replay; response values are replaced with `[REDACTED]`. Common sensitive headers, query parameters, and `$$ENV_VAR` reference data fields are masked automatically by default, while deliberately fuzzed body fields and query parameters stay visible so failures remain inspectable.
- `--maskHeaders=HEADER,...` masks only HTTP headers matching the supplied names (in addition to the built-in sensitive header set).
- `--maskFields=FIELD,...` masks only request/response body fields matching the supplied names or paths without masking HTTP headers (useful when a body field shares a name with a standard header such as `host`, `date`, `accept`, or `content-type`).
- `--showSecrets` disables automatic masking of sensitive headers, query parameters, and `$$ENV_VAR` reference data fields (explicit `--mask`, `--maskHeaders`, and `--maskFields` entries remain masked).
- `--nameReplace` (`--simpleReplace`) applies dictionary values by replacing the selected target field names directly.

## Quality gates and stop conditions

- `--failOn=error,warn` makes CATS exit with code `1` when any selected result type is reported. Default: `error`.
- `--qualityGate="errors<5,warns<20"` sets numeric thresholds. Supported metrics are `errors`, `warns`, and `warnings` (non-negative integer thresholds); quality-gate thresholds take precedence over `--failOn`.
- `--baseline=FILE_OR_DIR` compares persisted problem occurrences against a baseline report directory or summary JSON file with `problemKeyVersion: 1`. New error or escalated occurrences fail the gate.
- `--[no-]failOnNewWarnings` when used with `--baseline`, also fails the build if new warnings are introduced compared to the baseline. Default: `false`.
- `--[no-]failOnNewVariants` when used with `--baseline`, also fails the build if new server-message variants appear at a known application frame or business error code. Default: `false`.
- `--[no-]failOnNotComparable` when used with `--baseline`, also fails the build on target occurrences that could not be assessed against the baseline (respecting `--failOnNewWarnings` for warnings; baseline-only unconfirmed fixes never fail). Default: `false`.
- `--stopAfterErrors=NUMBER` (`--se`) stops after the specified number of error results.
- `--stopAfterTests=NUMBER` (`--stopAfterMutations`, `--sm`) stops after the specified number of executed test cases (excluding pre-execution skips where a fuzzer marks a field or case as not applicable).
- `--stopAfterTimeInSec=SECONDS` (`--st`) stops after the specified elapsed time.
- `--stopAfterConsecutiveUnavailable=NUMBER` aborts the run after the specified number of consecutive `502`/`503`/`504` or connection/transport failures across paths (`0` disables the circuit breaker). Default: `50`.
- `--fillTimeBudget` (`--withRandom`) continues fuzzing with `RandomFuzzer` after the deterministic fuzzers finish until the `--stopAfterTimeInSec` time budget expires.

Stop conditions apply to normal OpenAPI fuzzing as well as continuous and
template fuzzing. When an execution limit is reached, the report records the
stop condition and the run summary still reflects the tests already executed.
When `--fillTimeBudget` (`--withRandom`) is used with `--stopAfterTimeInSec`
(or `RandomFuzzer` is explicitly included in `--fuzzers`), CATS uses any
remaining time after the deterministic fuzzers finish to run continuous
`RandomFuzzer` rounds.

## Custom dictionary matching

These options are active when a custom dictionary is supplied with `-w, --words`:

- `-w, --words=FILE` loads a custom dictionary.
- `--matchResponseCodes=CODE,...` (`--mc`), `--matchResponseSize=SIZE,...` (`--ms`), `--matchResponseWords=COUNT,...` (`--mw`), `--matchResponseLines=COUNT,...` (`--ml`), and `--matchResponseRegex=REGEX` (`--mr`) mark matching responses as errors.
- `--matchInput` (`--mi`) marks a test as an error when the response reflects the fuzzed input.

`-V, --version` prints the CATS version and exits.

For command-specific options, run:

```bash
cats --help
cats analyze --help
cats init --help
cats smoke --help
cats triage --help
cats compare --help
cats list --help
cats replay --help
cats run --help
cats template --help
cats random --help
```

## Command-specific options

Every subcommand supports `--configFile=FILE` in addition to the options below:

- `cats analyze` (alias `blueprint`) requires `-c, --contract=FILE` and supports `--overlay`, `--strictOverlay`, `--changedSince`, `--failOnBreakingChanges`, `--mermaid`, and `-j, --json`.
- `cats init` supports `-c, --contract=FILE` (to scaffold unified `cats.yml` and `functionalTests.yml`), `--skills [devin,codex,claude,opencode,cursor,all]` (to install the bundled CATS AI coding agent skills), `--global` (install skills into home config directories), `-o, --output=DIR`, `--force`, and `-j, --json`.
- `cats smoke` (alias `probe`) supports the standard contract, `--overlay`/`--strictOverlay`, server, `--followRedirects`/`--maxRedirects`, authentication, files, filter, and reporting options plus `--includeDelete`, `--dryRun`, `--responseStatusField=FIELD`, and `-j, --json`.
- `cats triage` (aliases `diagnose`, `doctor`) supports `-r, --report=DIR` (default: `cats-report`), `-c, --contract=FILE`, `--overlay`, `--strictOverlay`, `-s, --server=URL`, `-H, --header=NAME=VALUE`, `--verify` (replays one representative request per problem occurrence and reports `FIXED`, `STILL_FAILING`, or `INCONCLUSIVE`), `--responseStatusField=FIELD`, `--includeWarnings`, `--showReproducers`, `--exportRefData=FILE`, `--exportCorrelations=FILE`, `--exportContractPatch=FILE` (writes an OpenAPI Overlay 1.0.0 document), `--includeResponseFields` (includes undeclared top-level `2XX` JSON response properties in `--exportContractPatch`), `--exportReproducers=FILE`, and `-j, --json`.
- `cats compare` (alias `diff`) requires `--baseline=FILE_OR_DIR` and `--target=FILE_OR_DIR`, and supports `--[no-]failOnNewWarnings`, `--[no-]failOnNewVariants`, `--[no-]failOnNotComparable`, `-v, --verbose` (full per-occurrence details, uncapped `Not comparable` entries, and unchanged test-count deltas instead of the concise default summary), `--markdown` (GitHub-flavored Markdown on `stdout`, capped at 60 KB; mutually exclusive with `-j`), `--markdownOut=FILE` (combinable with `-j`), and `-j, --json`. New error and escalated occurrences always fail comparison.
- `cats list` supports `-f, --fuzzers`, `--linters`, `--profiles`, `--formats`, `-m, --mutators`, `--customMutatorTypes` (`--cmt`), `--fieldsFuzzingStrategies`, and `-p, --paths` (with `-c, --contract`, `--path`, `-t, --tag`, and `--executionOrder` / `--dependencyOrder`), plus `-j, --json`.
- `cats explain` requires `--type=fuzzer|linter|mutator|profile|response_code|error_reason` and the target name/code.
- `cats generate` requires `-c, --contract=FILE` and `-p, --path=PATH`, and supports `--overlay`, `--strictOverlay`, `-X, --httpMethod`, `--limit`, `--pretty`, `--contentType` (generates payloads for this media type; by default, CATS uses the first supported one), `-L, --selfReferenceDepth` (default: `2`), `--useExamples`, `--seed`, and repeatable `-v, --verbose` (`-v` info, `-vv`/`-vvv` debug).
- `cats replay` supports `-r, --report=DIR`, `-H, --header`, `-R, --refDataParam`, `-s, --server`, `-o, --output`, `--errors`, `--warnings`, `--curl`, `--stateful`, `--exportFlow=FILE`, `--exportHar=FILE` (exports selected tests to HAR 1.2 without HTTP calls), `--responseStatusField=FIELD`, `--followRedirects`, `--maxRedirects`, `--callTimeout`, `--maxResponseBytes`, and repeatable `-v, --verbose` (`-v` verbose response/diff output, `-vv`/`-vvv` debug).
- `cats stats` requires `-c, --contract=FILE` and supports `-v, --verbose` (`-v` short breakdowns, `-vv` all operations and component names), `--detailed` (same as `-vv`), `--skip=SECTION,...` (text output only), and `-j, --json`. See [Contract statistics](./sub-commands.md#contract-statistics).
- `cats validate` requires `-c, --contract=FILE` and supports `--overlay`, `--strictOverlay`, `--detailed`, and `-j, --json`.
- `cats template` supports `-X, --httpMethod`, `--data=BODY|@FILE`, `--targetFields=FIELD,...`, `-H, --header`, `--headers=FILE`, `--correlations=FILE`, `--followRedirects`, `--maxRedirects`, `--responseStatusField=FIELD`, `--random`, `--seed`, quality-gate options (`--failOn`, `--qualityGate`, `--baseline`, `--failOnNewWarnings`, `--failOnNewVariants`, `--failOnNotComparable`; exits with code `1` on findings violating the gate), plus standard auth, ignore, match, reporting, stop, and `-w, --words` options.
- `cats random` supports `-p, --path`, `-X, --httpMethod`, `--overlay`, `--strictOverlay`, `--followRedirects`, `--maxRedirects`, `--contentType`, `--oneOfSelection` / `--anyOfSelection`, `--responseStatusField=FIELD`, `--seed`, `-m, --mutators`, and stop/match/ignore/reporting options.
- `cats lint` requires either `-c, --contract=FILE` (for single-contract linting across 68 contract linters) or `--portfolio=PATH_OR_GLOB,...` (mutually exclusive with `-c`, for cross-contract consistency linting across 13 portfolio linters with optional `--exclude=GLOB,...`). Supports `--rules=FILE,...` (`--rule`, repeatable or comma-separated declarative YAML lint rulesets), `--rulesOnly` (run only custom `--rules`), `--overlay`, `--strictOverlay`, `--linters`, `--skipLinters`, `-p, --paths`, `--skipPaths`, `-t, --tags`, `--skipTags`, `--operationIds`, `--skipOperationIds`, `-X, --httpMethods`, `--skipHttpMethods`, `--skipDeprecatedOperations`, `--skipLintersForExtension`, naming options (`--pathNaming`, `--idempotencyHeader`, `--strict`, etc.), quality-gate options, and reporting options (`-j, --json`, `-q, --quiet`, `-o, --output`, `--reportFormat`, `--summaryOnly`, `--maxHtmlPerProblem`). `TestN.json` files are only written when `HAR` or `WFC_REPORT` is selected.
