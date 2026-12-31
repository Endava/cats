---
sidebar_position: 20
description: Control CATS exit status in CI with quality gates
---

# Quality Gates and Stop Conditions

Use quality gates to decide when a CATS run should return exit code `1`, which
makes the result usable in CI/CD pipelines.

## Fail on result types

By default, CATS fails when at least one error is reported. Use `--failOn` to
include warnings:

```bash
cats -c openapi.yml -s http://localhost:8080 --failOn error,warn
```

Valid values are `error` and `warn`. The option controls build status; it does
not change how individual tests are reported.

## Numeric thresholds

Use `--qualityGate` when a run may contain a known number of findings:

```bash
cats -c openapi.yml -s http://localhost:8080 \
  --qualityGate "errors<5,warns<20"
```

Supported metrics are `errors` and `warns` (the alias `warnings` is also
accepted). A condition such as `errors<5` passes only while the error count is
below `5`; `errors>5` passes only when it is above `5`. Quality-gate rules take
precedence over `--failOn` when both are supplied.

The configured gate and its pass/fail status are included in the execution
summary and report (marked as not evaluated if the run was cancelled or aborted
by a runtime error). Quality gates apply uniformly across root `cats`, `cats lint`,
`cats run`, `cats random`, and `cats template`.

## Baseline regression gating (`--baseline` and `cats compare`)

When onboarding an existing API that already has known findings, use `--baseline`
to compare the current run apples-to-apples against a previous `cats-report`
folder or `cats-summary-report.json` file:

```bash
cats -c openapi.yml -s http://localhost:8080 \
  --profile ci \
  --baseline ./baseline-cats-report
```

CATS compares persisted problem occurrences using evidence-backed comparison keys
(operation, kind, status, verdict, application stack frame, business error code,
masked server message, and mutated field for accepted requests). Test-count
changes alone are informational.

You can also compare existing report directories or `cats-summary-report.json`
files offline using `cats compare` (alias `cats diff`) in console (concise summary
view by default with run metadata, `Scope` mismatch warnings when profiles or
fuzzer sets differ, grouped occurrences, and top-10 `Not comparable` cap; pass
`-v` / `--verbose` for full per-occurrence details and uncapped entries), JSON
(`-j`), or GitHub-flavored Markdown (`--markdown` on `stdout`, capped at 60 KB
for PR comments and `$GITHUB_STEP_SUMMARY`, or `--markdownOut <file>` combinable
with `-j`):

```bash
cats compare --baseline ./baseline-cats-report --target ./cats-report
cats compare --baseline ./baseline-cats-report --target ./cats-report -v
cats compare --baseline ./baseline-cats-report --target ./cats-report --failOnNewWarnings --failOnNewVariants --failOnNotComparable -j
cats compare --baseline ./baseline-cats-report --target ./cats-report --markdown >> "$GITHUB_STEP_SUMMARY"
cats compare --baseline ./baseline-cats-report --target ./cats-report -j --markdownOut pr-comment.md
```

![cats compare flagging a new regression between a baseline report and the current run](img/cats_compare.gif)

Baselines only need `cats-summary-report.json`, so you can create them with
[`--summaryOnly`](./filtering-reports.md#reducing-the-report-size).

| State | Meaning |
| --- | --- |
| `NEW` | Observed only in the target report with comparable evidence (scoped by structural `requestShape` for `oneOf`/`anyOf` variants when both reports record it, or on a newly declared contract operation). A consistent baseline paired with a target-side error always gates as `NEW`; a target's own partial failure never excuses itself. |
| `NEW_VARIANT` | New server-message variant at a known application crash frame or under a known non-5xx business code (gates only with `--failOnNewVariants`). |
| `ESCALATED` | Known occurrence that only warned in the baseline and now holds error tests (always gates). |
| `FIXED` | Observed only in the baseline report where the target re-sent the same `requestFingerprint`. |
| `UNCHANGED` | Matched by identity, signature, or moved crash-site line (`PATTERN`). |
| `NOT_COMPARABLE` | Could not be assessed (`OPERATION_NOT_RUN`, `FUZZER_NOT_RUN`, `SCENARIO_NOT_RUN`, `UNSTABLE_SCENARIO`, `DIFFERENT_REQUEST`, or `PRECONDITION_NOT_MET`). Target-side occurrences gate only with `--failOnNotComparable`; baseline-only occurrences (unconfirmed fixes absent from the target) never fail the gate. |

Keep the seed, configuration, and starting data consistent. `NEW` can include
a finding newly observed on an unchanged API build. Check saved coverage and
verify the finding before treating `FIXED` as a confirmed fix.

`cats compare` exits with `0` when there is no regression, `1` for `NEW` error or
`ESCALATED` occurrences (plus new warnings with `--failOnNewWarnings`, new
variants with `--failOnNewVariants`, or unassessed target occurrences with
`--failOnNotComparable`; all three flags are negatable via
`--no-failOnNewWarnings` / `--no-failOnNewVariants` / `--no-failOnNotComparable`),
`2` for invalid input (a
missing, malformed, or incompatible report), and `3` when an existing report
cannot be read. Both reports must contain persisted problems with
`problemKeyVersion: 1`. A run using `--baseline` also exits with `2` if CATS
cannot load the baseline. See the [16.0.0 migration guide](../upgrading-to-16.md)
for JSON and CLI changes.

## Stop conditions

Stop a finite or continuous run after a limit is reached:

```bash
cats -c openapi.yml -s http://localhost:8080 --stopAfterTests 100
cats -c openapi.yml -s http://localhost:8080 --stopAfterErrors 5
cats -c openapi.yml -s http://localhost:8080 --stopAfterConsecutiveUnavailable 50
cats random -c openapi.yml -s http://localhost:8080 \
  -p /users -X POST --mc 500 --stopAfterTimeInSec 60
```

- `--stopAfterTests` stops after the specified number of executed test cases. `--stopAfterMutations` is an alias. Pre-execution skips (for example when a fuzzer marks an inapplicable field as skipped before sending a request) do not consume the limit, while executed tests hidden via `--skipReportingForIgnored` or `--match*` do.
- `--stopAfterErrors` stops after the specified number of error results.
- `--stopAfterTimeInSec` stops after the specified elapsed time.
- `--stopAfterConsecutiveUnavailable` acts as a target-unavailable circuit breaker, aborting the run after the specified number of consecutive `502`/`503`/`504` or transport/connection failures across paths (default: `50`; set `0` to disable) and skipping deferred teardown on dead targets.
- `--fillTimeBudget` (or `--withRandom`) continues fuzzing with `RandomFuzzer` after the deterministic fuzzers finish until the `--stopAfterTimeInSec` time budget expires.

The report records the reached stop condition and retains the results already
executed. These options apply to normal OpenAPI fuzzing, `cats random`, and
template fuzzing. When `--fillTimeBudget` (`--withRandom`) is combined with
`--stopAfterTimeInSec` during normal OpenAPI fuzzing, if the deterministic
fuzzers finish before the time budget expires, CATS continues running
`RandomFuzzer` rounds until the time limit is reached.
