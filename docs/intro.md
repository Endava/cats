---
sidebar_position: 1
description: Autonomous REST API fuzzing, OpenAPI contract linting, and stateful functional testing
---

# Introduction

**CATS** (**C**ontract **A**PI **T**esting and **S**ecurity) is an autonomous REST API fuzzer, negative testing engine, and declarative functional testing tool. Give CATS an OpenAPI specification and a target URL, and it automatically generates, executes, and triages thousands of self-healing boundary, type-coercion, OWASP security, and multi-step workflow tests—without writing a single line of test code.

:::caution Target Environment
Run CATS only against local, staging, or dedicated test environments. Because CATS actively mutates payloads, exercises resource lifecycles (`POST`, `PUT`, `PATCH`, `DELETE`), and probes boundary and injection conditions, running it against production systems can modify state or degrade performance.
:::

---

:::info CATS 16.0.0
This documentation covers CATS 16.0.0. If you are upgrading from 15.x, review
the [16.0.0 migration guide](./upgrading-to-16.md) before reusing config files,
report jobs, triage scripts, or CI baselines.
:::

## Quickstart

Make sure CATS is installed ([Installation Guide](/docs/getting-started/installation)):

```bash
brew tap endava/tap && brew install cats
```

### 1. Analyze Readiness & Smoke-Probe the API

Inspect the contract's `0–100` Fuzzability Readiness Score and producer-to-consumer resource chains offline, then send a single `HappyPath` request per operation (skipping `DELETE` by default) to confirm connectivity and authentication:

```bash
export API_AUTH='Bearer eyJ...'
cats analyze -c openapi.yml
cats smoke -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH'
```

![cats analyze scoring a contract and cats smoke probing every operation](getting-started/img/cats_preflight.gif)

*(Header values set to `$$VAR` are resolved from environment variables or `.env` and automatically masked in logs and HTML/JSON reports. Single-quote `$$` in shells so bash does not expand it.)*

### 2. Fuzz the API

Choose the depth that matches your workflow:

```bash
# Curated CI or OWASP Security profile with stateful resource correlation and breadth-first waves (enabled by default)
cats -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH' --profile ci
cats -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH' --profile security

# Full contract-aware suite (all active Field, Header, and HTTP fuzzers)
cats -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH'

# Blackbox reporting for server errors and confirmed high-severity security findings
cats -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH' -b
```

Open `cats-report/index.html` to inspect the interactive HTML report, or pass `--tui` to follow execution live in the terminal.

![A CATS run with live wave progress, the end-of-run summary, and cats replay re-running the failed tests](getting-started/img/cats_demo.gif)

### 3. Run Stateful Functional Flows

Write multi-step CRUD workflows, cross-field rules, polling checks, and data-driven scenarios in minimal `steps:` YAML—CATS generates the rest of every request from your contract:

```bash
cats run -c openapi.yml -s https://api.example.com -H 'Authorization=$$API_AUTH' flow.yml
```

### 4. Triage Failures & Verify Fixes

Review grouped problems from the report, auto-generate remediation files (`refData.yml`, `correlations.yml`, `reproducers.sh`), and verify fixes live against the server:

```bash
cats triage -r cats-report -c openapi.yml \
  --exportRefData refData.yml \
  --exportCorrelations correlations.yml \
  --exportReproducers reproducers.sh

# Replay one representative request per problem occurrence
cats triage -r cats-report --verify -s https://api.example.com -H 'Authorization=$$API_AUTH'
```

![cats triage grouping a report into ranked problems with evidence and next checks](getting-started/img/cats_triage.gif)

---

## What CATS Covers

| Capability | Scope | Where to Learn More |
|:--|:--|:--|
| **Field Fuzzers** | Numeric/string boundaries, `exclusiveMinimum`/`Maximum`, `multipleOf`, `minItems`/`maxItems`, `minProperties`, `const`/`not`, merged `oneOf` branches, type coercion (`NaN`/`Infinity`), cross-field business logic (confirmation fields, mutually exclusive fields, arithmetic totals, path-vs-body IDs), search/filter & cursor tokens, timezone/locale/ISO codes, SQL/NoSQL/LDAP/Command/SSTI/XXE/XSS/SSRF/Path Traversal injections, `readOnly` & undeclared Mass Assignment, HTTP Parameter Pollution, and Unicode edge cases. | [Field Fuzzers](/docs/fuzzers/field-fuzzers) |
| **Header Fuzzers** | Content negotiation (`Accept`, `Content-Type`), `Content-Length`/`Transfer-Encoding`, CRLF injection, security headers, duplicate/extra headers, and Unicode/control-character header mutations. | [Header Fuzzers](/docs/fuzzers/header-fuzzers) |
| **HTTP Fuzzers** | `HappyPath`, authentication & path-normalization ACL bypass, `HEAD`/`GET` parity, multi-identity access-policy oracles (WFC 304/305/307), BOLA/IDOR, HTTP verb tampering & method-override tunneling (`X-HTTP-Method-Override`), `Idempotency-Key` conflict detection, `PUT` idempotency, partial `PATCH` omitted-field preservation, `GET` pagination limit enforcement, `ETag` preconditions, cross-parent isolation, post-delete availability, and opt-in Wave 5 undocumented shadow-path inference (`--inferUndocumentedPaths`). | [HTTP Fuzzers](/docs/fuzzers/http-fuzzers) |
| **Stateful Functional Flows** | Declarative `steps:` YAML workflows with schema-backed payload generation, cross-step `$steps` / `save` correlation, `expect.that` assertions, `poll` / `delayMs` async helpers, `repeat`, `forEach` data tables, and `correlate` rules. | [Functional Flow Fuzzer](/docs/fuzzers/special-fuzzers/functional-fuzzer) |
| **Continuous & Spec-less Fuzzing** | Time- or count-bounded mutation fuzzing with 44 built-in mutators (`cats random`), custom dictionary fuzzing (`SecurityFuzzer`), and template-based fuzzing without an OpenAPI spec (`cats template`). | [Mutators](/docs/getting-started/mutators) · [Template Fuzzer](/docs/fuzzers/special-fuzzers/template-fuzzer) |
| **Contract Linters (`68`), Portfolio Linters (`13`) & Custom `--rules`** | Offline OpenAPI 3.0/3.1 structural, semantic, raw-AST, and REST naming checks, 13 cross-contract architectural & drift checks via `cats lint --portfolio`, plus declarative YAML rulesets (`--rules` / `--rulesOnly`) aligned with `flows.yml` syntax for single contracts and service portfolios. | [Contract Linters](/docs/fuzzers/linters) · [Custom Rules](/docs/fuzzers/linters/custom-rules) |

---

## Choosing a Command

| Goal | Command |
|:--|:--|
| Score contract readiness & view producer-consumer resource chains | `cats analyze -c openapi.yml --mermaid` |
| Scaffold unified `cats.yml` project config and starter `functionalTests.yml` | `cats init -c openapi.yml` |
| Install CATS skills for Devin, Claude Code, Codex, OpenCode, or Cursor | `cats init --skills` |
| Verify server reachability and auth (1 request per endpoint) | `cats smoke -c openapi.yml -s http://localhost:8080` |
| Run fast app-focused CI fuzzing suite on every build | `cats -c openapi.yml -s http://localhost:8080 --profile quick` |
| Run deeper CI fuzzing scoped to PR contract changes | `cats -c openapi.yml -s http://localhost:8080 --profile ci --changedSince git:main:openapi.yml` |
| Apply OpenAPI Overlay 1.0/1.1 files on top of the contract | `cats -c openapi.yml --overlay domain.overlay.yml -s http://localhost:8080` |
| Run OWASP API Security Top 10 audit | `cats -c openapi.yml -s http://localhost:8080 --profile security` |
| Execute stateful YAML functional or security flows | `cats run -c openapi.yml -s http://localhost:8080 flow.yml` |
| Triage report problems & verify fixes live | `cats triage -r cats-report --verify -s http://localhost:8080` |
| Replay a test with its upstream `2XX` producer chain | `cats replay Test42 --stateful` |
| Export a failing test + producer chain as a runnable `steps:` flow | `cats replay Test42 --exportFlow reproducer.yml` |
| Gate CI against a baseline report (console, JSON, or Markdown) | `cats compare --baseline ./baseline-report --target ./cats-report --markdown` |
| Lint OpenAPI contract offline (68 linters) | `cats lint -c openapi.yml --strict` |
| Audit cross-contract consistency across a portfolio (13 linters + optional `--rules`) | `cats lint --portfolio "./services/**/openapi.yml" --rules org-rules.yml --reportFormat HTML_JS,SARIF` |
| Explain any fuzzer, linter, profile, mutator, or error reason | `cats explain --type fuzzer ReadOnlyFieldsMassAssignment` |
