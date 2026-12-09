<p align="center">
  <img alt="CATS logo" src="https://raw.githubusercontent.com/Endava/cats/master/images/cats_logo_light.svg#gh-light-mode-only" width="400">
  <img alt="CATS logo" src="https://raw.githubusercontent.com/Endava/cats/master/images/cats_logo_dark.svg#gh-dark-mode-only" width="400">
</p>
<p align="center">

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java Version](https://img.shields.io/badge/Java-25+-blue.svg)](https://openjdk.org)
[![GraalVM](https://img.shields.io/badge/GraalVM-Native-orange.svg)](https://www.graalvm.org)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=cats&metric=alert_status)](https://sonarcloud.io/dashboard?id=cats)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=cats&metric=coverage)](https://sonarcloud.io/dashboard?id=cats)

</p>

**CATS** (**C**ontract **A**PI **T**esting and **S**ecurity) is an OpenAPI fuzzer, contract linter, and negative testing CLI for REST APIs. Given an OpenAPI 3.0 or 3.1 specification, it generates, executes, and verifies thousands of HTTP test cases without writing test code.

Full documentation: [https://endava.github.io/cats/](https://endava.github.io/cats/) | [Quick Start Guide](https://endava.github.io/cats/docs/intro)

- **Contract-driven generation**: Builds payloads, headers, query parameters, and path variables directly from OpenAPI data types, formats, regex patterns, enums, and numeric/string bounds, with OpenAPI Overlay 1.0/1.1 (`--overlay`) and PR diff scoping (`--changedSince`).
- **Stateful execution order**: Runs collection-GET preseeding and producer `POST` endpoints before dependent operations, captures resource IDs, `ETag` baselines, and volatile response fields from `2XX` responses, defers `DELETE` and session-disrupting operations, and optionally infers undocumented shadow paths (`--inferUndocumentedPaths`).
- **280+ fuzzers, linters, and mutators**: Covers boundary values, type coercion, malformed JSON, Unicode/control-character handling, injection probes, authentication & path-normalization ACL bypass, multi-identity access-policy oracles, IDOR, `PUT`/`PATCH` semantics, deleted-resource checks, and 44 random mutators for continuous fuzzing.
- **Reproducible findings**: Clusters failures by root cause, masks credentials as `$$ENV_VAR` placeholders, exports standalone `curl` reproducers and OpenAPI Overlay patches, and compares runs against baselines in CI (console, JSON, or GitHub-flavored Markdown).

<div align="center">
  <img alt="CATS terminal run and triage demo" width="100%" src="images/cats_demo.gif"/>
</div>

## Installation

### Homebrew (macOS / Linux)

```shell
brew tap endava/tap
brew install cats
```

### Native Binary or Uber-JAR

Download the prebuilt native binary (Linux / macOS, no JVM required) or `cats.jar` (requires Java 25+) from the [GitHub Releases](https://github.com/Endava/cats/releases) page:

```shell
# Install the native binary on your PATH
sudo cp cats /usr/local/bin/cats

# Or run the uber-JAR with Java 25+
java -jar cats.jar --help
```

Enable shell completion for `bash` or `zsh`:

```shell
source <(cats generate-completion)
```

## Quick Start

```shell
# Run the full fuzzer suite against an OpenAPI contract
cats -c openapi.yml -s http://localhost:8080

# Run a built-in profile (quick, security, compliance, ci, coverage, crash, type-coercion, health-check)
cats -c openapi.yml -s http://localhost:8080 --profile quick

# Run in blackbox mode (fail only on 5XX crashes and confirmed security findings) with an auth header from $TOKEN
cats -c openapi.yml -s http://localhost:8080 -b -k -H "Authorization=Bearer $$TOKEN"

# Enforce a 60-second budget (continuing with random mutations if deterministic fuzzers finish early) and a CI gate
cats -c openapi.yml -s http://localhost:8080 --stopAfterTimeInSec 60 --fillTimeBudget --qualityGate "errors<1"

# Scope PR fuzzing to operations changed since main and fail on breaking contract changes
cats -c openapi.yml -s http://localhost:8080 --changedSince git:main:openapi.yml --profile ci --failOnBreakingChanges

# Apply OpenAPI Overlay 1.0/1.1 files on top of the contract
cats -c openapi.yml --overlay domain.overlay.yml -s http://localhost:8080

# Scaffold a unified cats.yml project config (auto-discovered by all commands) and starter functionalTests.yml
cats init -c openapi.yml
cats

# Lint the OpenAPI contract without calling a target server
cats lint -c openapi.yml

# Group report failures into root-cause problems or compare against a previous baseline (console, JSON, or Markdown)
cats triage -r cats-report
cats compare --baseline baseline-report --target cats-report --markdown

# Replay a recorded test case, print its standalone curl command, or export to HAR 1.2
cats replay Test12
cats replay Test12 --curl
cats replay Test12 --exportHar reproducer.har

# Generate standards-aligned reports (HTML_JS, JUNIT, SARIF 2.1.0, HAR 1.2, WFC_REPORT) in one run
cats -c openapi.yml -s http://localhost:8080 --reportFormat HTML_JS,JUNIT,SARIF,HAR
```

## CLI Commands

| Command | Purpose |
| :--- | :--- |
| `cats -c <spec> -s <url>` | Run deterministic fuzzers against an OpenAPI contract |
| `cats smoke` | Run a fast baseline reachability check across contract operations |
| `cats analyze` | Inspect contract readiness, unresolved parameters, PR blast radius (`--changedSince`), and runtime hints before fuzzing |
| `cats lint` | Lint an OpenAPI contract for structural, schema, and security-definition issues |
| `cats triage` | Cluster report failures into root-cause problems, export `curl` reproducers, and generate OpenAPI Overlay 1.0.0 drift patches |
| `cats compare` | Compare two reports (`NEW`, `FIXED`, `UNCHANGED`) in console, JSON, or `--markdown` and fail CI on regressions |
| `cats replay` | Re-execute saved `Test*.json` cases (`--stateful` for fresh IDs), print `--curl`, or export `--exportHar` / `--exportFlow` |
| `cats random` | Run continuous mutation-based fuzzing for a time budget or request count |
| `cats run` | Execute declarative YAML functional tests and multi-step API flows |
| `cats template` | Fuzz raw HTTP request templates without an OpenAPI specification |
| `cats list` / `cats explain` | List and inspect fuzzers, linters, profiles, mutators, formats, paths, and error reasons |
| `cats stats` / `cats validate` | Show OpenAPI contract metrics or validate specification syntax |
| `cats init` | Scaffold a unified `cats.yml` project configuration + starter `functionalTests.yml` or install AI agent skills (`--skills`) |

## HTML Report

Each run generates an interactive HTML report (`cats-report/index.html`) with run health diagnostics, HTTP response code distributions, top failing paths, root-cause problem clusters, and full request/response payloads with copyable `curl` commands.

<div align="center">
  <img alt="CATS HTML Report" width="100%" src="images/tests_result.png"/>
</div>

## Command Line Output

<div align="center">
  <img alt="CATS CLI Output" width="100%" src="images/run_result.png"/>
</div>

## Terminal Interface (`--tui`)

Add `--tui` to any OpenAPI fuzzing run to monitor execution and inspect test cases interactively in the terminal:

```shell
cats -c openapi.yml -s http://localhost:8080 --tui
```

<div align="center">
  <img alt="CATS Terminal UI" width="100%" src="images/tui_overview.png"/>
</div>

- Switch views with `1` (Overview), `2` (Execution Details), `3` (Summary & Quality Gate), `4` (By Result Reason), `5` (Paths), and `6` (Response Times).
- Navigate rows with arrow keys or `j`/`k`, press `Enter` to open the full request/response trace and `curl` command, and press `/` to search or `a`/`e`/`w`/`s`/`i` to filter by status.
- Press `q` to exit (during an active run, `q` cancels execution cleanly, preserves recorded results, and exits with status `130`).

## Report Triage and Baseline Comparison

### Triage (`cats triage`)

`cats triage -r cats-report` groups individual failing test cases into deduplicated problem clusters with observed behavior, sample evidence, and next-step checks:

```shell
# Print clustered error problems to the console (add --includeWarnings to include warnings, or -j for JSON)
cats triage -r cats-report
cats triage -r cats-report --includeWarnings

# Export standalone curl reproducers or re-verify live against the server
cats triage -r cats-report --exportReproducers reproducers.sh
cats triage -r cats-report --verify
```

### Baseline Comparison (`cats compare`)

Compare two report folders (or their `cats-summary-report.json` files) to gate CI pipelines on newly introduced regressions:

```shell
cats compare --baseline baseline-report --target current-report -j
```

You can also pass `--baseline <report>` directly during a fuzzing run. Exit codes are `0` (no regression), `1` (new error occurrence, or new warning with `--failOnNewWarnings`), and `2` (invalid input); `cats compare` also returns `3` when an existing report cannot be read.

## Runtime Defaults

- **TLS and mTLS**: Server certificates and hostnames are verified by default. Pass `--insecure` for self-signed test environments, or `--sslKeystore`, `--sslKeystorePwd`, and `--sslKeyPwd` for mutual TLS.
- **Secret masking and `.env` loading**: Authentication headers, sensitive query parameters, `$$ENV_VAR` reference data fields, and any names listed in `--mask` (headers, query parameters, and body fields), `--maskHeaders` (headers only), or `--maskFields` (body fields only) are masked in reports and `curl` commands using replayable `$$EnvironmentVariable` placeholders (and `[REDACTED]` in responses), accompanied by a secret-free `replay.env.example`. CATS loads `./.env` automatically when present (override with `--envFile <path>`, disable with `--noEnvFile`, or unmask automatic secrets with `--showSecrets`).
- **Web Fuzzing Commons authentication**: Use `--wfcAuth` with `--wfcAuthName` (single identity) or `--wfcAuthUsers <u1,u2|all>` (concurrent primary + secondary identities for access-policy oracles). Without either flag, CATS falls back across entries on `401`/`403` and runs multi-identity access-policy checks automatically.
- **HTTP redirects & response safety limits**: HTTP redirects (`301`/`302`/`303`/`307`/`308`) are **not** followed by default; opt in to bounded same-origin redirect following with `--followRedirects` / `--maxRedirects <N>` (cross-origin redirects and `https -> http` downgrades are never followed, and redirect loops are flagged). Calls exceeding `--callTimeout` (default `20` seconds) are cancelled, and response bodies exceeding `--maxResponseBytes` (default `10 MiB` decompressed) are truncated and flagged with a warning. Set timeout or byte limits to `0` to disable them.
- **Dry-run mode**: Pass `--dryRun` to parse contracts and compute test counts without contacting target servers or writing reports.
- **CI, scripting & terminal contract**:
  - **Semantic exit codes**: `0` passed, `1` findings/regressions failed the quality gate (or invalid contract in `validate`), `2` CLI usage/input error, `3` runtime/I/O error (including an unreachable server in `cats smoke`), `130` cancelled.
  - **Streams, `-v`/`-q`/`-j`**: Compact wave progress, banners, and logs write to `stderr` (increase detail with repeatable `-v` for full config + per-path summary, `-vv` for per-test logs, `-vvv` for full debug trace; suppress with `-q`/`--quiet`). Structured output (`-j`/`--json` on every command including root `cats`, `lint`, `run`, `random`, `smoke`, `triage`, `compare`, `analyze`, `validate`, `stats`, `list`, `info`, `init`, plus `generate`, `compare --markdown`, and `replay --curl`) writes to `stdout` so output can be piped directly to `jq`.
  - **Color policy**: Automatically disables ANSI colors when stdout/stderr is non-TTY, `NO_COLOR` is set, or `TERM=dumb`; honors `FORCE_COLOR` and explicit `--color`/`--no-color` on every command.

## Bugs Found in Open-Source Projects

- **HashiCorp Vault**: [#13274](https://github.com/hashicorp/vault/issues/13274), [#13273](https://github.com/hashicorp/vault/issues/13273), [#13225](https://github.com/hashicorp/vault/issues/13225), [#13232](https://github.com/hashicorp/vault/issues/13232)
- **Gitea**: [#19397](https://github.com/go-gitea/gitea/issues/19397), [#19398](https://github.com/go-gitea/gitea/issues/19398), [#19399](https://github.com/go-gitea/gitea/issues/19399)

## Tutorials

- [Testing the GitHub API with CATS](https://ludovicianul.github.io/posts/github-api-testing/)
- [How to write self-healing functional tests with no coding effort](https://ludovicianul.github.io/posts/self-healing-api-tests/)

## Building from Source

Requires [Java 25](https://sdkman.io/jdks) (or [GraalVM](https://www.graalvm.org/) for native binaries). Maven is bundled via `./mvnw`.

> Run `./mvnw clean` before the first build so Maven installs the local patched dependencies from `lib/` (`com.squareup.okhttp3:okhttp:5.5.0-CATS` and `io.swagger.parser.v3:swagger-parser-v3:2.1.49-CATS`).

```shell
# Build the executable uber-JAR (target/cats-runner.jar)
./mvnw clean package -Dquarkus.package.jar.type=uber-jar -DskipTests

# Build the GraalVM native binary (target/cats-runner)
./mvnw clean package -Pnative -DskipTests
```

## Contributing

Please refer to [CONTRIBUTING.md](CONTRIBUTING.md).
