---
sidebar_position: 14
description: Semantic exit codes, stdout/stderr streams, --quiet, --json, and terminal color policy
---

# Exit Codes, Streams, and Terminal Output

CATS 16.0.0 follows a consistent CLI contract across all commands so CI jobs, shell pipelines, and AI agents can reliably distinguish API findings from configuration or infrastructure failures.

## Semantic exit codes

| Exit code | Name | Meaning |
| --- | --- | --- |
| `0` | `OK` | Execution completed and passed (quality gate, validation, comparison, or smoke check passed). |
| `1` | `FINDINGS` | Execution completed cleanly, but API/spec findings, baseline regressions, `cats smoke` `5XX`/auth failures, `cats triage --verify` unresolved `5XX` occurrences, or `cats validate` spec errors failed the check or quality gate. |
| `2` | `USAGE` | CLI usage error, invalid `cats.yml` schema or unknown option key, missing required argument, options which cannot be used together, a contract without operations, flow steps for operations which the contract does not declare, or incompatible/incomplete report input. |
| `3` | `RUNTIME_ERROR` | Runtime, infrastructure, I/O, unreadable contract/flow/report file, unreachable server (`cats smoke`), or unexpected internal execution error. |
| `130` | `CANCELLED` | Execution cancelled by the user (`SIGINT` / `Ctrl+C`, `SIGTERM`, or pressing `q` in `--tui`). Partial reports are flushed cleanly and the quality gate is marked as not evaluated. |

A fuzzing run (`cats`, `cats run`, `cats random`, `cats template`) against a server that refuses connections still completes: every failed request is recorded as an error (up to the `--stopAfterConsecutiveUnavailable` circuit breaker, default `50`), so the run exits with `1` unless the quality gate tolerates those errors. On cancelled (`130`) or failed (`3`) runs, the quality gate is marked as not evaluated. Use `cats smoke` to get exit code `3` for an unreachable server before starting a long run.

CI systems and containers usually send `SIGTERM` when a job is cancelled or times out. CATS then stops sending requests and writes the report for the tests already executed. Other `SIGTERM` signals are ignored while the report is being written; press `Ctrl+C` to exit immediately.

:::warning Breaking change from CATS 15.x
In CATS 15.x, runtime and I/O errors returned exit code `1` alongside quality-gate failures. Starting in CATS 16.0.0, runtime/infrastructure errors return **`3`** while findings/quality-gate failures return **`1`**.
:::

## `stdout` vs `stderr` separation

- **`stderr`**: Receives human-oriented progress bars, banners, configuration summaries, and diagnostic logs.
- **`stdout`**: Reserved exclusively for structured machine-readable output (`-j` / `--json` on every command, `cats compare --markdown`, `cats generate`, and `cats replay --curl`).

This lets you pipe CATS output directly into `jq` or scripts without stripping log lines:

```bash
# Run fuzzing and inspect the structured JSON result directly from stdout
cats -c openapi.yml -s http://localhost:8080 --profile ci -j | jq '{exitCode, errors, warnings, qualityGatePassed}'

# Export curl commands cleanly from stdout
cats replay --errors --curl > reproducers.sh
```

If you want to capture human progress logs into a file, redirect `stderr` as well:

```bash
cats -c openapi.yml -s http://localhost:8080 > run.log 2>&1
```

## Console verbosity (`-v` / `-vv` / `-vvv`)

CATS 16.0.0 replaces `--verbosity` and `-D`/`--debug` across **all** commands (including `cats replay` and `cats generate`) with repeatable `-v` (`--verbose`) flags and a unified flush-left console layout:

| Flag | Console output on `stderr` |
| --- | --- |
| *(default)* | Compact 2-line startup banner, live hairline wave progress (`1/4 Seed` through `4/4 Full`), errors by reason, final counts, top distinct problems preview, quality gate, and report link. |
| `-v` | Full startup configuration, final per-path summary table, top 5 fuzzers with most errors, and unresolved parameters summary. *(On `cats replay`: verbose response/diff output; on `cats generate`: info logs; on `cats stats`: short breakdowns; on `cats compare`: full per-occurrence details and uncapped `Not comparable` entries.)* |
| `-vv` | Per-test execution log (equivalent to the former `--verbosity=DETAILED`). *(On `cats replay` and `cats generate`: enables debug logging; on `cats stats`: all operations and component names.)* |
| `-vvv` | Full diagnostic debug trace including internal logs and stacktraces (replaces `-D` / `--debug` everywhere). |

## Quiet mode (`-q` / `--quiet`) and root JSON output (`-j` / `--json`)

- **`-q` / `--quiet`**: Suppresses non-essential console progress, banners, configuration output, and summaries while still writing reports to `-o` / `--output` and returning the exact semantic exit code.
- **`-j` / `--json`**: Supported on **every** command, including root `cats`, `cats lint`, `cats run`, `cats random`, and `cats template` (in addition to `smoke`, `triage`, `compare`, `analyze`, `validate`, `stats`, `list`, `info`, and `init`). On fuzzing/lint/flow runs, `-j` suppresses human progress output and emits a JSON object on `stdout`:

```json
{
  "exitCode": 1,
  "status": "COMPLETED",
  "reportPath": "cats-report",
  "requestsAttempted": 420,
  "reportedResults": 420,
  "success": 412,
  "warnings": 5,
  "errors": 3,
  "skippedFromReporting": 0,
  "qualityGatePassed": false,
  "qualityGateDescription": "failOn=error",
  "problems": [ ... ]
}
```

All counters are emitted as JSON numbers, so they can be compared directly (for example `jq '.errors > 0'`).

Neither `--quiet` nor `--json` can be combined with `--tui` (returns exit code `2`).

:::info Report summary file
Counts and quality-gate status are always persisted in `cats-report/cats-summary-report.json` regardless of console verbosity:

```bash
jq '{errors, warnings, qualityGatePassed}' cats-report/cats-summary-report.json
```
:::

## Terminal color policy

CATS evaluates ANSI color output in the following precedence order:

1. Explicit CLI flag: `--color` / `--no-color` (accepted on every command; last flag wins).
2. `NO_COLOR` environment variable (when non-empty, disables colors).
3. `FORCE_COLOR` environment variable (when non-empty, enables colors).
4. `TERM=dumb` (disables colors).
5. Interactive TTY detection (colors enabled on interactive terminals, disabled automatically when redirected or piped in CI).
