---
sidebar_position: 1
description: How a typical CATS run looks like
---

# Running CATS

## Pre-flight checks: `analyze`, `init`, and `smoke`

Before running the full fuzzing suite against an API for the first time, you can inspect the contract offline, scaffold starter configuration files (or install CATS AI agent skills), and run a 1-request-per-endpoint live probe:

```bash
# 1. Inspect the contract's 0-100 Fuzzability Readiness Score, producer-consumer chains, and orphan path params (offline)
cats analyze -c openapi.yaml

# 2. (Optional) Scaffold unified cats.yml project config and starter functionalTests.yml
cats init -c openapi.yaml

# 3. (Optional) Install bundled CATS AI coding agent skills for Devin, Codex, Claude Code, OpenCode, and Cursor
cats init --skills
cats init --skills devin,claude,cursor --global

# 4. Probe one HappyPath request per operation (excluding DELETE by default) to verify --server and authentication
export API_AUTH='Bearer eyJ...'
cats smoke -c openapi.yaml -s http://localhost:8080 -H 'Authorization=$$API_AUTH'
```

![cats analyze scoring a contract and cats smoke probing every operation](img/cats_preflight.gif)

Once a [`cats.yml`](./project-config.md) project configuration file is present, CATS discovers it automatically so you can run `cats`, `cats smoke`, `cats lint`, or `cats run` without repeating common flags.

Use `-p`, `-X`, `--tags` or `--operationIds` to check only some operations with `cats smoke`. Add `--dryRun` to see the planned checks without sending any requests:

```bash
cats smoke -c openapi.yaml -s http://localhost:8080 -p "/orders*" --dryRun
```

If the API returns errors inside HTTP `200` responses, see [Response Status Mapping](../advanced-topics/response-status-mapping.md).

After a fuzzing run finishes, use `cats triage` to review grouped problems, auto-mine `--refData` from `2XX` responses, synthesize `--correlations` rules, and verify fixes live against the server (`--verify`):

```bash
cats triage -r cats-report -c openapi.yaml \
  --exportRefData refData.yml \
  --exportCorrelations correlations.yml \
  --exportContractPatch contract-overlay.yml \
  --exportReproducers reproducers.sh

# Verify fixes by replaying one representative request per problem occurrence
cats triage -r cats-report --verify -s http://localhost:8080
```

![cats triage grouping a report into ranked problems with evidence and next checks](img/cats_triage.gif)

## Blackbox Mode

Blackbox mode (`--blackbox` or `-b`) focuses the report on `5XX` server
errors except `501` and high-severity security findings with explicit
`CONFIRMED` confidence. Use the OpenAPI contract, service URL, and any
[authentication headers](headers-file) the API requires.

```bash
cats -c openapi.yaml -s http://localhost:8080 --headers=headers.yml --blackbox
```

Other security candidates, including `FIRM`, `TENTATIVE`, unassessed and
keyword-only findings, become informational even with `--strict`. Use `-k` to
omit suppressed results and ordinary successes. Explicit status-code ignores
still apply, so `-b -i 2xx` also suppresses confirmed findings returned on `2XX`.
Exceptional-response and response-time diagnostics remain available. Review the
recorded evidence for retained findings.

For the CATS 15.x status filter, pass `-i 2xx,4xx,501` without `-b`. See
[Upgrading to CATS 16.0.0](../upgrading-to-16.md#blackbox-mode).

## Request pacing and rate limiting

`--maxRequestsPerMinute` sets the configured request ceiling. When the API
returns `429`, CATS can lower its effective request rate and gradually
recover toward the configured rate after consecutive non-`429` responses.
CATS also retries `503` responses that carry `Retry-After`. Unused request permits do not accumulate during idle periods.

`--maxRateLimitRetries` defaults to `3` and accepts `0` to disable retries.
`--maxRetryAfterInSec` caps the wait per retry and defaults to `30` seconds.
CATS skips the retry when the server asks for a wait above the cap, the wait
would exceed the run deadline, or the test explicitly expects `429`.
A `429` left unresolved by the retry policy is reported as a **Rate limited**
warning because the verdict is inconclusive. An unresolved `503` follows
ordinary response reporting.

## Context Mode

The second mode is called Context Mode.
Each Fuzzer has an expected HTTP response code based on the scenario under test and will also check if the response is matching the schema defined in the OpenAPI spec corresponding to that response code.
This will allow you to tweak either your OpenAPI spec or service behaviour in order to create good quality APIs and documentation and also to avoid possible serious bugs.

Running CATS in context mode usually implies providing a [--refData](reference-data-file) file with pre-existing resource identifiers or values that needs to be fixed (or from a limited set).
CATS cannot create data on its own (yet), so it's important that any request field or query param that requires pre-existence of those entities/resources to be created in advance and provided through the reference data file.

```bash
cats --contract=openapi.yaml --server=http://localhost:8080 --headers=headers.yml --refData=referenceData.yml
```

## Continuous Fuzzing Mode

The first two modes are deterministic. Running CATS multiple times with the same configuration will (most likely) produce the same output: same number of tests, same number of failing tests with the same reason.

CATS can also do continuous fuzzing i.e. fuzz until a certain stop condition is met, either time based, failing tests or number of tests. 
Continuous fuzzing has more randomness when executing: random selection of one or multiple fields to fuzz per request, and fuzzing data that is either generated on the fly or randomly picked
from a set of data. You can supply a `matchXXX` condition to flag tests as `error` when that condition is met.

This is a typical continuous fuzzing run:

```shell
cats random --contract=openapi.yaml --server=http://localhost:8080 -H "API-KEY=$token" --mc 500 --path "/users/auth" -X POST --stopAfterTimeInSec 10
```

This will run continuous fuzzing for method `POST` on path `/users/auth`, flag any `500` response code as error and stop after 10 seconds.

Both `--path` (`-p`) and `--httpMethod` (`-X`) are optional: if omitted, `cats random` fuzzes all paths and HTTP methods in the contract.

In addition, when running normal OpenAPI fuzzing with `--stopAfterTimeInSec` and `--fillTimeBudget` (or `--withRandom`), if all deterministic fuzzer waves finish before the time limit expires, CATS uses the remaining time to run continuous `RandomFuzzer` rounds, reporting `5XX` responses as errors even when no `--matchXXX` flags are supplied.

These rounds adapt to the responses of the API:

- Operations which did not return a `2XX` or a `5XX` yet get more requests. The ones which only return `405`, or stop returning new responses, get fewer.
- Requests which were successful or got a new kind of response are kept (up to 8 for each operation) and used as a starting point for new ones.
- Operations without any fields to change, such as a `GET` without parameters, are also tested, using changed headers and malformed URLs. Operations which only accept binary bodies are skipped.

This applies only to `--fillTimeBudget`. `cats random` always starts from the generated request.

:::caution
`cats random` requires at least one `--stopXXX` argument, such as `--stopAfterTimeInSec`, `--stopAfterErrors` or `--stopAfterMutations`. Without it, the command stops with exit code `2`.
You can cancel a run at any time with `Ctrl+C`. The report includes the tests executed until then.
:::

Continuous fuzzing is based on [mutators](./mutators.md).

## Reproducible runs

CATS prints the seed of each run in the banner. Pass it with `--seed` to send the same requests again, in the same order:

```bash
cats -c openapi.yaml -s http://localhost:8080 --seed 42
```

Use the same contract, configuration and CATS version. These parts can still be different between runs:

- generated dates and times follow the current time, so APIs which reject expired dates keep accepting them
- values returned by the API, such as the IDs of new resources, are reused in later requests
- limits based on time, such as `--stopAfterTimeInSec`, can stop the run after a different number of tests

## Profiles and health checks

Use a [fuzzer profile](./fuzzer-profiles) to select a predefined test suite:

```shell
cats -c openapi.yaml -s http://localhost:8080 --profile quick
```

To verify reachability with the minimal `HappyPath` profile before starting a
full run, use `cats smoke` or `--profile health-check`:

```shell
cats smoke -c openapi.yaml -s http://localhost:8080
cats -c openapi.yaml -s http://localhost:8080 --profile health-check
```

The `--mode NEGATIVE` and `--mode POSITIVE` options provide another way to
select negative or positive scenarios across the registered fuzzers.

For CI, use [quality gates and stop conditions](./quality-gates) to control
exit status and bound the run.

## Notes on Skipped Tests
:::info
You may notice a significant number of tests marked as `skipped`. CATS tries to apply all Fuzzers to all fields, but this is not always possible.
For example the `RandomStringInBooleanFieldsFuzzer` cannot be applied to `string` fields. This is why that test attempt will be marked as skipped.
It was an intentional decision to also report the `skipped` tests in order to show that CATS actually tries all the Fuzzers on all the fields/paths/endpoints.
Skipped tests are not included in the final report.
:::

## OpenAPI Overlays and PR Diff Scoping (`--overlay`, `--changedSince`)

Apply one or more **OpenAPI Overlay 1.0/1.1** files on top of your contract across any contract-loading command (`cats`, `analyze`, `lint`, `validate`, `generate`, `triage`, `smoke`, `run`, `random`) using `--overlay` (repeatable or comma-separated, or `overlay:` in `cats.yml`). Pass `--strictOverlay` to fail fast (exit code `2`) if any JSONPath target matches zero nodes:

```bash
cats -c openapi.yaml --overlay domain.overlay.yml,drift.overlay.yml --strictOverlay -s http://localhost:8080
```

For fast pull-request CI pipelines, scope fuzzing to operations added or modified since a base contract (local file, URL, or `git:<ref>:<path>`) with `--changedSince`. CATS detects transitive `$ref` edits, automatically runs upstream producers in `SEED_ONLY` mode so `RuntimeResourcePool` obtains live IDs, and fails with exit code `1` when `--failOnBreakingChanges` detects high-confidence breaking contract changes:

```bash
cats analyze -c openapi.yaml --changedSince git:main:openapi.yaml --failOnBreakingChanges
cats -c openapi.yaml -s http://localhost:8080 --changedSince git:main:openapi.yaml --profile ci --failOnBreakingChanges
```

Schemas composed with `allOf` are compared after combining all their parts, using the strictest limits. A limit which becomes exclusive, such as `minimum: 0` changed to `exclusiveMinimum: 0`, is also reported as a breaking change.

*(Note: `--changedSince` scopes to OpenAPI contract changes, not implementation-only PRs; pair it with scheduled full runs. It cannot be combined with `--inferUndocumentedPaths`.)*

## HTTP Redirect Following (`--followRedirects`)

CATS does **not** follow HTTP redirects (`301`, `302`, `303`, `307`, `308`) by default, avoiding false-positive `2XX`/auth-bypass findings on login redirects or unintended cross-host credential leakage. Opt in to bounded same-origin redirect following when testing APIs with canonical trailing-slash or path redirects:

```bash
cats -c openapi.yaml -s http://localhost:8080 --followRedirects --maxRedirects 5
```

Cross-origin redirects and `https -> http` downgrades are never followed. Redirect chains are recorded in `Test*.json`, HTML reports, HAR 1.2 archives, and the TUI detail view; redirect cycles are flagged as `Redirect loop detected` (WFC `930`).

## Notes on Console Output
:::caution
By default, CATS displays a compact 2-line banner, live hairline wave progress, and a concise end-of-run summary with a preview of distinct problems. Use repeatable `-v` flags to increase detail: `-v` (full configuration, per-path summary, top fuzzers, unresolved parameters), `-vv` (per-test execution log), or `-vvv` (full diagnostic debug trace).

When running with `-vv` or `-vvv`, CATS produces a significant amount of logging (a simple run can produce tens of MB of data). You can fine-tune log filtering with `--log`, `--skipLog`, `--onlyLog`, or suppress human console output with `-q` / `--quiet`.
:::

With `-v`, values you set on the command line or in `cats.yml` are highlighted, while built-in defaults are dimmed:

![A verbose CATS run showing the configuration, per-path summary, and unresolved identifier hints](img/cats_verbose.gif)

Console output uses a consistent color vocabulary: HTTP methods and status codes are colored by kind, path parameters and CLI flags use the accent color, and the quality gate result is shown as a `PASS`/`FAIL` badge. Colors follow `--color` / `--no-color`, `NO_COLOR`, and `FORCE_COLOR`. In terminals that support hyperlinks (for example iTerm2, WezTerm, Ghostty, Kitty, Windows Terminal, and the VS Code terminal), the report path is clickable; set `FORCE_HYPERLINK=1` or `FORCE_HYPERLINK=0` to override the detection.

:::tip
Additionally, CATS support a lot [more arguments](/docs/commands-and-arguments/arguments) that allows you to restrict the number of fuzzers, provide timeouts, limit the number of requests per minute and so on.
:::
