---
sidebar_position: 1
description: All CATS sub-commands
---

# Sub-Commands

To list all available commands, run:

```bash
cats -h
```

Every subcommand supports `--configFile` (and automatic `cats.yml` discovery), `--color` / `--no-color` (last flag wins), `-j` / `--json` where applicable (writing structured JSON to `stdout` while diagnostic logs write to `stderr`), and transparent kebab-case long option normalization alongside canonical camelCase.

All available subcommands are listed below:

- `cats help` or `cats -h` lists all available arguments and subcommands

- `cats list --fuzzers` (`-f`) lists all registered fuzzers, grouped by category

- `cats list --linters` lists all registered OpenAPI contract linters

- `cats list --profiles` lists built-in fuzzer profiles and any custom profiles defined in `cats.yml`

- `cats list --mutators` (`-m`) lists the mutators available to `cats random`

- `cats list --fieldsFuzzingStrategies` lists the field-fuzzing strategies *(replaces `--fieldsFuzzerStrategies` from 15.x)*

- `cats list --customMutatorTypes` (`--cmt`) lists the supported custom mutator types

- `cats list --paths -c CONTRACT` (`-p`) lists all paths available within the contract (optionally filtered with `-t` / `--tag` or inspected with `--path /my-path`)

- `cats list --paths -c CONTRACT --executionOrder` (or `--dependencyOrder`) lists contract paths and operations in the producer-to-consumer execution order computed by CATS

- `cats list --formats` lists all supported OpenAPI field formats

- `cats replay "Test1,Test2"` replays the given tests `Test1` and `Test2` (use `--curl` to print equivalent `curl` commands on `stdout`, `--stateful` to replay upstream `2XX` producer steps first and substitute fresh IDs, `-r` / `--report` to select the report folder, `--followRedirects` / `--maxRedirects` to opt in to same-origin redirect following, `--exportFlow FILE` to export the test and its upstream producer chain as a runnable `steps:` flow YAML file, or `--exportHar FILE` to export selected tests to a HAR 1.2 archive)

- `cats template` fuzzes based on a given request template (`--data`, `--targetFields`, `-X`, `-H`) rather than an OpenAPI contract *(the legacy `cats fuzz` alias was removed in 16.0.0; supports quality gates, `-j` / `--json`, and `-q` / `--quiet`)*

- `cats run` runs functional and targeted security flows written in the CATS `steps:` YAML format. All steps must target operations declared by the contract (supports `-j` / `--json` and `-q` / `--quiet`)

- `cats lint` runs OpenAPI contract linters (68 single-contract linters, also called `Linter` Fuzzers), cross-contract portfolio consistency linters (13 `@PortfolioLinter` checks via `--portfolio` and `--exclude`), and custom declarative YAML rulesets (`--rules` / `--rulesOnly`) in either mode, supporting `--overlay` / `--strictOverlay`, `--idempotencyHeader`, `-j` / `--json`, and `-q` / `--quiet`

- `cats info` prints environment and build debug information useful when submitting bug reports

- `cats stats` displays OpenAPI contract statistics such as number of paths, operations, access rules, pagination, and components (use `-v` / `-vv` for more detail and `--skip` to hide sections; see [Contract statistics](#contract-statistics))

- `cats validate` checks if an OpenAPI specification is valid and prints the version used (exits with `0` if valid, `1` if invalid, `3` if unreadable; supports `--overlay` / `--strictOverlay` and `--detailed` for errors)

- `cats random` runs continuous mutation-based fuzzing until a stop condition is hit (supports `-j` / `--json` and `-q` / `--quiet`)

- `cats analyze` (alias `blueprint`) inspects an OpenAPI contract offline and prints its resource dependency graph, producer-consumer chains, orphan path parameters, and a `0-100` Fuzzability Readiness Score (supports `--overlay` / `--strictOverlay`, `--changedSince` / `--failOnBreakingChanges` for PR blast-radius diffing, and `--mermaid` for a Mermaid.js flowchart)

- `cats init` inspects an OpenAPI contract and scaffolds a unified `cats.yml` project configuration (pre-populated with detected security headers and unresolved path parameters) plus a starter `functionalTests.yml`, and/or installs bundled AI coding agent skills (`--skills [devin,codex,claude,opencode,cursor,all]` and `--global`)

- `cats smoke` (alias `probe`) runs a fast 1-request-per-operation health, route, and authentication check against a live server using `HappyPathFuzzer` (skips `DELETE` by default unless `--includeDelete` is passed; reports `redirects3xx` and redirect loops; supports `--followRedirects` / `--maxRedirects`, and `-p`, `-X`, `--tags` or `--operationIds` to check only some operations; `--dryRun` prints the planned checks without sending requests; exits with `0` OK, `1` for `5XX`/auth/redirect-loop failures, `3` for unreachable server/I/O errors)

- `cats triage` (aliases `diagnose`, `doctor`) reviews persisted report error problems (add `--includeWarnings` for warnings), verifies fixes live against a server (`--verify`), prints full curl commands (`--showReproducers`), mines working `--refData` from `2XX` exchanges (`--exportRefData`), synthesizes `--correlations` rules (`--exportCorrelations`), exports OpenAPI Overlay 1.0.0 drift patches (`--exportContractPatch`, covering undocumented status codes, response `Content-Type`s, and with `--includeResponseFields` undeclared top-level `2XX` JSON response properties), and writes minimal `curl` reproducer scripts (`--exportReproducers`) — automatically creating missing parent directories for any `--export*` path.

- `cats compare` (alias `diff`) compares two `cats-report` folders or `cats-summary-report.json` files (`--baseline`, `--target`) using evidence-backed persisted problem occurrences to identify `NEW`, `NEW_VARIANT`, `ESCALATED`, `FIXED`, `UNCHANGED`, and `NOT_COMPARABLE` findings, in concise console summary (or `-v` / `--verbose`), JSON (`-j`), or GitHub-flavored Markdown (`--markdown` / `--markdownOut <file>`)

- `cats explain` explains a given fuzzer, linter, profile (including custom `cats.yml` profiles), mutator, response code, or error reason

- `cats generate` generates sample request payloads based on a given OpenAPI contract (`-c`, `-p`, `-X`, `--limit`, `--pretty`, `-L` default `2`, `--seed`)

- `cats generate-completion` generates a bash/zsh completion script for `cats`. Enable it in the current shell with `source <(cats generate-completion)`.

The `cats explain --type TYPE INFO` command provides detailed information about a
fuzzer, linter, profile, mutator, response code, or error reason. For example:

```bash
cats explain --type response_code 953
cats explain --type error_reason "Error details leak"
cats explain --type profile security
cats explain --type linter PathCase
```

![cats list showing contract paths and operations, path details, and cats explain describing a response code](img/cats_list.gif)

## Contract statistics

`cats stats` summarizes what a contract declares, without sending any requests:

```bash
cats stats -c openapi.yml        # summary
cats stats -c openapi.yml -v     # adds breakdowns by method, tag, OAuth scope and schema
cats stats -c openapi.yml -vv    # adds all operations and component names (same as --detailed)
cats stats -c openapi.yml -j     # complete data as JSON
```

The overview has these sections:

| Section | JSON key in `overview` | Content |
| --- | --- | --- |
| Inventory | `inventory` | Methods, tags, webhooks, callbacks, effective parameters, servers and media types. |
| Declared access | `access` | Operations with required, optional, explicitly anonymous or unspecified security, and write operations without a declared requirement. |
| Consumer contract | `completeness` | Success responses with and without a schema, missing examples and descriptions, and declared errors. |
| Schema use | `schemas` | Schemas referenced by requests and responses, and the most reused ones. |
| Pagination | `pagination` | Pagination parameters and response shapes. |
| Operational declarations | `operational` | Retries, conditional requests, streaming, polling and monitoring candidates. |

Some results are inferred from names and protocol conventions, and are labeled as such. Sections without any data are not displayed. Use `--skip` to hide sections from the text output, for example `--skip INVENTORY,PAGINATION`. The JSON output always includes all of them.

:::tip
Each subcommand has its own help. Run `cats <subcommand> -h` to check all available arguments, for example `cats template -h`.
:::
