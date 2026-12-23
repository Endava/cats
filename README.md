<p align="center">
  <img alt="CATS logo" src="https://raw.githubusercontent.com/Endava/cats/master/images/cats_logo_light.svg#gh-light-mode-only" width="400">
  <img alt="CATS logo" src="https://raw.githubusercontent.com/Endava/cats/master/images/cats_logo_dark.svg#gh-dark-mode-only" width="400">
</p>

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=cats&metric=alert_status)](https://sonarcloud.io/dashboard?id=cats)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=cats&metric=coverage)](https://sonarcloud.io/dashboard?id=cats)

**CATS helps teams catch API regressions before they disrupt customer workflows or break partner integrations.** Use the OpenAPI spec you already maintain to expand test coverage without writing each case by hand. In CI, compare against a saved baseline to flag new failures. When a check fails, the report shows the request that triggered it so developers can reproduce the problem.

CATS (Contract API Testing and Security) generates deterministic negative, boundary, and security tests for REST APIs from OpenAPI 3.0 or 3.1. It applies the same test rules across services and covers edge cases developers and coding agents can miss. Keep the spec, configuration, and seed fixed to repeat test generation. Generated dates and times still follow the current time, so APIs that reject expired dates keep accepting them.

[Quick Start](#quick-start) · [Terminal UI](#terminal-ui) · [Reports and CI](#reports-and-ci) · [Documentation](https://endava.github.io/cats/)

![CATS running API tests against a pet store API and replaying the failed tests with cats replay](images/cats_demo.gif)

In this run, the order endpoint accepts a quantity of `0` and returns `201`, and two inputs crash the API with `500` errors. CATS flags all three, and `cats replay --errors` re-runs the failed tests to reproduce them.

**Upgrading from 15.x?** CATS 16.0.0 changes project configuration, CLI flags, and report formats. See the [16.0.0 migration guide](https://endava.github.io/cats/docs/upgrading-to-16/).

## Quick Start

Install with Homebrew on macOS or Linux.

```sh
brew tap endava/tap
brew install cats
```

Native binaries and `cats.jar` (Java 25+) are available from [GitHub Releases](https://github.com/Endava/cats/releases). See the [installation guide](https://endava.github.io/cats/docs/getting-started/installation/) for setup and source builds.

Start with the `quick` profile. Point it at your OpenAPI file and a local or staging API where test data can be created, updated, and deleted.

```sh
cats -c openapi.yml -s http://localhost:8080 --profile quick --seed 42
```

Open `cats-report/index.html` to see the results. If you only have the spec, try `cats lint -c openapi.yml` to check it offline.

[Quick Start Guide](https://endava.github.io/cats/docs/intro/#quickstart) · [Running CATS](https://endava.github.io/cats/docs/getting-started/running-cats/) · [API Authentication](https://endava.github.io/cats/docs/getting-started/authentication/)

## What CATS tests

- **Negative and boundary cases.** Remove a required field, send the wrong type, or try a value at and just beyond the documented limit. See whether the API rejects invalid requests cleanly or returns a server error.
- **Responses against the contract.** Check status codes and response bodies against the OpenAPI definition.
- **Stateful behavior.** Reuse an ID from a create response to exercise the reads and updates that need it.
- **Security checks.** Check that protected operations enforce authentication and access rules, including tests with more than one configured identity.

You can also write [multi-step tests in YAML](https://endava.github.io/cats/docs/fuzzers/special-fuzzers/functional-fuzzer/) for your own business workflows or use [continuous fuzzing](https://endava.github.io/cats/docs/getting-started/running-cats/#continuous-fuzzing-mode) to explore more inputs.

## Terminal UI

Add `--tui` to watch the run, filter failed tests, and inspect the request and response without leaving the terminal.

```sh
cats -c openapi.yml -s http://localhost:8080 --profile quick --seed 42 --tui
```

![CATS terminal UI running checks against a local API, filtering errors, and opening a failed test](images/cats_tui.gif)

Press `2` for the test list, `e` to filter errors, and `Enter` to open a test. See the [terminal interface guide](https://endava.github.io/cats/docs/getting-started/tui/) for navigation and shortcuts.

## Reports and CI

The HTML report groups related failures, shows what CATS expected and what the API returned, and gives you a `curl` command to reproduce each finding.

![CATS HTML report showing run totals, response codes, failing endpoints, and individual tests](images/tests_result.png)

Triage the report in the terminal or compare it with a saved baseline to catch regressions in CI.

```sh
cats triage -r cats-report
cats compare --baseline baseline-report --target cats-report
```

[Reading reports](https://endava.github.io/cats/docs/getting-started/interpreting-results/) · [Quality gates and baselines](https://endava.github.io/cats/docs/getting-started/quality-gates/) · [CLI reference](https://endava.github.io/cats/docs/commands-and-arguments/sub-commands/)

## Bugs found with CATS

- [HashiCorp Vault](https://github.com/hashicorp/vault/issues/13274) returned an internal server error when a token accessor contained unexpected Unicode characters.
- [Gitea](https://github.com/go-gitea/gitea/issues/19397) returned an internal server error when given an invalid email address.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).
