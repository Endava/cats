---
name: cats-analyze-api
description: "Validate, lint, and analyze OpenAPI/Swagger specifications with CATS without needing a running server. Computes the 0-100 Fuzzability Score, Producer-to-Consumer dependency chains, orphan path parameters, reusability metrics, 68 contract linters, 13 portfolio linters, and custom --rules."
argument-hint: "-c <openapi.yml>"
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

# CATS — OpenAPI Contract Validation, Fuzzability Analysis & Linting

Use this skill whenever the user wants to validate an OpenAPI/Swagger contract, audit API design quality, understand endpoint dependencies, or improve a spec's fuzzability — **no running server is required**.

---

## 1. Validate Contract Structure (`cats validate`)

Check whether the OpenAPI 3.0 / 3.1 / Swagger 2.0 specification parses cleanly:
```bash
cats validate -c <spec> -j
```
- Exit code `0`: Valid contract.
- Exit code `1`: Contract has OpenAPI validation errors — inspect the reported parser errors (unresolved `$ref`, invalid YAML/JSON syntax, missing required OpenAPI root fields) and fix them first.
- Exit code `3`: Runtime/I/O error (contract file could not be read).

---

## 2. Compute Fuzzability Blueprint & Dependency DAG (`cats analyze`)

Run `cats analyze` to inspect how well the contract supports automated stateful testing (supports `--overlay <file>[,<file2>] [--strictOverlay]` and PR blast-radius diffing via `--changedSince <file|url|git:ref:path> [--failOnBreakingChanges]`):
```bash
cats analyze -c <spec> -j
cats analyze -c <spec> --overlay domain.overlay.yml --changedSince git:main:openapi.yml --failOnBreakingChanges -j
```
*(When `--changedSince` is supplied, JSON output includes `specDiff: { base, added, modified, removed, seedOnlyProducers, breakingChanges, changedOperations }` and exits `1` if `--failOnBreakingChanges` finds high-confidence breaking changes.)*

Key fields in the JSON output:
- **`fuzzabilityScore` (0–100)** & **`grade` (`A`–`F`)**: Overall readiness for automated fuzzing.
- **`scoreBreakdown`**: `totalScore`, `grade`, and the component scores:
  - `correlationScore` — how well parameterized paths (`/items/{id}`) are backed by a matching `POST` producer.
  - `constraintScore` — coverage of explicit constraints (`minLength`, `maxLength`, `minimum`, `maximum`, `pattern`, `format`, `enum`).
  - `exampleScore` — coverage of concrete `example:` values.
  - `responseSchemaScore` — coverage of documented response schemas.
  - `errorDocsScore` — coverage of documented `4XX`/`5XX` responses.
- **`producerConsumerChains`**: List of `{ "producer": "POST /resources  (produces {id})", "consumers": ["GET/PUT/DELETE /resources/{id}"] }` strings. Use these chains when designing functional flows.
- **`orphanPathParameters`**: Path variables (e.g. `"{hook_id} in PUT /hooks/{hook_id}"`) that have no `POST` producer in the contract and therefore require `--refData` or `--urlParams`.
- **`recommendations`**: Ready-to-apply suggestions (e.g. `--urlParams` values to supply, missing `example:` values).
- **`executionOrder`**: The dependency-aware order in which CATS will execute operations.
- **`mermaidDiagram`**: Ready-to-render Mermaid flowchart of operation dependencies (or pass `--mermaid` for console output).

---

## 3. Compute Contract Statistics (`cats stats`)

Use the text summary for a first look at a contract. Add `-v` for short breakdowns of methods, tags, OAuth scopes, and schema reuse. Use `-vv` (or `--detailed`) to show all the supporting operations, declarations, and component names.

```bash
cats stats -c <spec>
cats stats -c <spec> -v
cats stats -c <spec> -vv
cats stats -c <spec> -j
```

JSON includes the declared OpenAPI version, diagnostics, and an `overview` with these sections:

- `inventory` counts methods, tags, webhooks, callbacks, and components and shows effective parameters, servers, and media types.
- `access` distinguishes required, optional, explicitly anonymous, and unspecified security and preserves documented alternatives and scopes.
- `completeness` summarizes success schemas, examples, bodyless responses, and explicit error responses and `default` fallbacks.
- `schemas` traces request and response references to authored schemas and identifies partial graphs.
- `pagination` and `operational` show evidence for pagination, retries, conditional requests, streaming, polling, and monitoring candidates.

The results describe the contract as published, including clearly labeled inferences from naming and protocol conventions.

---

## 4. Audit Best Practices with 68 Contract Linters (`cats lint`)

Run all contract linters (no network calls made; `cats lint` omits per-finding `TestN.json` files by default unless `HAR`/`WFC_REPORT` is selected — add `--summaryOnly` to skip `TestN.html` files too):
```bash
cats lint -c <spec> -j -o cats-lint-report
```

Enforce explicit naming conventions and idempotency header when requested:
```bash
cats lint -c <spec> \
  --pathNaming KEBAB \
  --pathVariablesNaming CAMEL \
  --queryParamsNaming CAMEL \
  --jsonPropertiesNaming CAMEL \
  --jsonObjectsNaming PASCAL \
  --headersNaming HTTP_HEADER \
  --enumsNaming UPPER_UNDERSCORE \
  --idempotencyHeader Idempotency-Key
```
*(Supported naming styles: `CAMEL`, `PASCAL`, `SNAKE`, `KEBAB`, `HTTP_HEADER`, `UPPER_UNDERSCORE`, `LOWER_UNDERSCORE`.)*

Useful discovery commands for linters:
```bash
cats list --linters -j
cats explain --type LINTER <LinterName>
```

Run cross-contract portfolio consistency linting across folders or glob patterns (13 built-in portfolio linters; supports all report formats: `HTML_JS`, `SARIF`, `JUNIT`, `-j`):
```bash
cats lint --portfolio "./repos/*_contract" --reportFormat HTML_JS,SARIF -j
cats lint --portfolio "./svc-a-contract,./svc-b-contract" --exclude "**/fixtures/**"
```

Run custom declarative lint rules (`--rules <file.yml>[,<file2.yml>] [--rulesOnly]`) in **either** single-contract (`-c`) or multi-contract (`--portfolio`) mode (see `/cats-write-lint-rules` for the full YAML DSL, 7 targets, and recipes):
```bash
cats lint -c <spec> --rules rules.yml --rulesOnly -j
cats lint --portfolio "./repos/*_contract" --rules org-rules.yml --reportFormat HTML_JS,SARIF
```

---

## Agent Remediation Loop for OpenAPI Specs

When asked to improve an OpenAPI specification:
1. Run `cats validate -c <spec> -j`, `cats analyze -c <spec> -j`, and `cats lint -c <spec> -j`.
2. Fix structural and high-impact gaps in the spec:
   - Add missing `operationId`, `summary`, `description`, and `tags`.
   - Add `minimum`/`maximum`, `minLength`/`maxLength`, `format`, or `enum` constraints to unconstrained `string`/`integer`/`number` properties.
   - Document `400`, `401`, `403`, `404`, and `500` responses alongside `2XX`.
   - Ensure `POST` responses return the created resource's primary identifier (`id`) so CATS can automatically correlate it into `{id}` path parameters.
3. Re-run `cats analyze -c <spec> -j` and `cats lint -c <spec> -j` to verify the fuzzability score increased and linter errors dropped.
