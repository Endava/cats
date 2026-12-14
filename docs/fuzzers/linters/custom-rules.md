---
sidebar_position: 1
description: Author custom OpenAPI single-contract and cross-contract portfolio lint rules in YAML using --rules and --rulesOnly
---

# Custom Declarative Lint Rules (`--rules`)

CATS lets you define custom OpenAPI lint rules in concise YAML—without JSONPath, raw AST archaeology, or external scripting runtimes—and run the same ruleset against either a **single OpenAPI contract** (`cats lint -c`) or a **multi-contract service portfolio** (`cats lint --portfolio`).

The syntax aligns directly with CATS [`FunctionalFlowFuzzer`](../special-fuzzers/functional-fuzzer.md) files (`imports`, `variables`, `when`/`if`, `expect.that`, `${var}` interpolation) and runs 100% natively in both the uber-JAR and the GraalVM native binary.

:::tip AI Agent Skill
Run `cats init --skills` to install the bundled `/cats-write-lint-rules` skill for Devin, Claude Code, Codex, OpenCode, or Cursor so your coding agent can author and verify `--rules` YAML files directly against your OpenAPI contracts.
:::

## Running custom rules

```bash
# Run custom rules alongside the 68 built-in contract linters
cats lint -c openapi.yml --rules rules.yml

# Run ONLY custom rules (skip built-in linters)
cats lint -c openapi.yml --rules rules.yml --rulesOnly -j

# Compose multiple rule files across a service portfolio and export SARIF
cats lint --portfolio "./services/**/openapi.yml" \
  --rules base-rules.yml,org-rules.yml \
  --reportFormat HTML_JS,SARIF

# Escalate all custom rule warnings to errors
cats lint -c openapi.yml --rules rules.yml --strict
```

- `--rules=FILE,...` (alias `--rule`, repeatable or comma-separated) loads one or more YAML rule files.
- `--rulesOnly` skips built-in contract/portfolio linters and runs only the rules supplied via `--rules` (fails fast with exit code `2` if `--rules` is not provided).
- Each rule reports with a distinct `CustomRule:<name>` rule ID across console output, HTML, JSON (`-j`), JUnit XML, and SARIF 2.1.0 reports, and participates in `--strict`, `--failOn`, and `--qualityGate`.

## Complete example (`rules.yml`)

```yaml
imports:
  - "../common/base-rules.yml"

variables:
  gatewayHost: "api\\.acme\\.com"

# Optional tag filters
# ruleTags: [security, governance]
# skipRuleTags: [experimental]

rules:
  # 1. General REST design rule (single-contract OR portfolio)
  - name: "deleteReturns204"
    description: "DELETE operations must declare 204 No Content"
    tags: [rest]
    severity: warn
    on: operation
    when: "method == 'DELETE'"
    expect:
      that:
        - "responseCodes contains '204'"

  # 2. Security rule
  - name: "mutatingOpsRequireAuth"
    description: "Write operations must enforce effective authentication"
    tags: [security]
    severity: error
    on: operation
    when: "method == 'POST' || method == 'PUT' || method == 'PATCH' || method == 'DELETE'"
    expect:
      that:
        - "size(security) > 0"

  # 3. Schema quality rule
  - name: "noUnboundedStrings"
    description: "Non-enum string properties must declare maxLength"
    tags: [schema]
    severity: warn
    on: property
    when: "type == 'string' && size(enum) == 0"
    expect:
      that:
        - "hasMaxLength == true"

  # 4. Audience-scoped org governance rule (using contract.* and ${variables})
  - name: "publicGatewayHost"
    description: "Public APIs must use the production API gateway host"
    tags: [governance]
    severity: error
    on: server
    when: "contract.x-audience == 'public'"
    expect:
      that:
        - "url matches '^https://${gatewayHost}/[a-z-]+/v[0-9]+$'"

  # 5. Forbidden pattern rule
  - name: "noInternalRoutesInPublicApis"
    description: "Public APIs must not expose internal, admin, or actuator routes"
    tags: [governance, security]
    severity: error
    on: operation
    when: "contract.x-audience == 'public' && path matches '^/(internal|admin|actuator|debug)(/|$)'"
    expect:
      forbid: true

  # 6. Required node presence rule
  - name: "publicApisDeclareRateLimitResponse"
    description: "Every public API must declare at least one 429 response"
    tags: [governance]
    severity: warn
    on: response
    when: "contract.x-audience == 'public' && status == '429'"
    expect:
      require: true

  # 7. Cross-contract portfolio consistency (majority vs. outliers)
  - name: "consistentTenantHeader"
    description: "Tenant headers must use one canonical name, type, and requiredness"
    tags: [portfolio]
    severity: warn
    on: parameter
    when: "in == 'header' && name matches '(?i).*tenant.*'"
    expect:
      consistent: "${name} (${type}, required=${required})"

  # 8. Cross-contract portfolio uniqueness
  - name: "uniqueApiId"
    description: "Every contract in the portfolio must declare a unique x-api-id"
    tags: [portfolio, governance]
    severity: error
    on: contract
    expect:
      unique: "${x-api-id}"
```

## Top-level YAML keys

| Key | Description |
| :--- | :--- |
| `imports` | List of relative or absolute paths to parent rule files. Imported files are resolved relative to the importing file; cyclic imports fail fast with exit code `2`. Child rules with the same `name` override imported rules. |
| `variables` | Key-value map of reusable string constants substituted via `${varName}` in `description`, `when`/`if`, and `expect` expressions. Undeclared `${field}` placeholders are preserved for node-level interpolation in `consistent` / `unique`. |
| `ruleTags` | Optional list of tags; when non-empty, only rules carrying at least one listed tag run. |
| `skipRuleTags` | Optional list of tags; any rule carrying a listed tag is skipped. |
| `rules` | Ordered list of rule definitions (required unless supplied via `imports`). |

## Rule fields

| Field | Required | Description |
| :--- | :---: | :--- |
| `name` | Yes | Unique rule identifier (reported as `CustomRule:<name>`). |
| `description` | No | Human-readable explanation shown in console and report findings. |
| `tags` | No | List of tags used with `ruleTags` / `skipRuleTags`. |
| `severity` | No | `warn` (default) or `error` (`--strict` escalates `warn` to `error`). |
| `on` | Yes | OpenAPI target to inspect: `contract`, `server`, `operation`, `parameter`, `response`, `schema`, or `property`. |
| `when` (or `if`) | No | Boolean filter expression selecting which projected nodes the rule applies to. |
| `expect` | Yes | Assertion block containing one of `that`, `forbid`, `require`, `consistent`, or `unique`. |

## OpenAPI targets (`on:`) and projected fields

CATS resolves `$ref` pointers, path-level inherited parameters, effective global-vs-operation security requirements, `allOf`-flattened component schemas, OpenAPI 3.0/3.1 nullability, and `x-*` extensions automatically before evaluating your rule.

Every projected node also exposes:
- **`contract.*`** — all fields from the `contract` target (for example `contract.name`, `contract.version`, `contract.x-audience`), making audience- or tier-scoped rules straightforward on any target.
- **`x-*` extensions** — custom OpenAPI extensions declared on that node (and both root + `info` extensions on `contract`).

| Target (`on:`) | Projected fields |
| :--- | :--- |
| `contract` | `name`, `openApiVersion`, `title`, `description`, `version`, `contact.name`, `contact.email`, `contact.url`, `license.name`, `license.url`, `servers` (array of URLs), `securitySchemes` (array of scheme names), `pathsCount`, `schemasCount`, `x-*` |
| `server` | `url`, `scheme` (`https`, `http`, `relative`, `unparseable`), `host`, `basePath`, `description`, `hasVariables`, `x-*`, `contract.*` |
| `operation` | `path`, `method`, `operationId`, `summary`, `description`, `deprecated`, `tags`, `security` (effective scheme names; empty if anonymous fallback `{}`), `scopes` (effective OAuth2 scopes), `responseCodes`, `requestMediaTypes`, `hasRequestBody`, `x-*`, `contract.*` |
| `parameter` | `method`, `path`, `name`, `in` (`query`, `path`, `header`, `cookie`), `required`, `deprecated`, `description`, `type`, `format`, `enum`, `hasExample`, `x-*`, `contract.*` |
| `response` | `method`, `path`, `status`, `description`, `headers`, `mediaTypes`, `hasBody`, `schemaName`, `x-*`, `contract.*` |
| `schema` | `name`, `type`, `format`, `description`, `deprecated`, `properties` (`allOf`-flattened names), `required` (`allOf`-flattened names), `enum`, `additionalProperties` (`open`, `closed`, `typed`, `unspecified`), `hasAllOf`, `hasOneOf`, `hasAnyOf`, `x-*`, `contract.*` |
| `property` | `name`, `schemaName`, `location`, `type`, `format`, `description`, `required`, `nullable`, `readOnly`, `writeOnly`, `deprecated`, `minLength`, `maxLength`, `minimum`, `maximum`, `pattern`, `enum`, `hasMaxLength`, `hasBounds`, `x-*`, `contract.*` |

## Assertion types (`expect:`)

### Per-contract assertions (single-contract `-c` and `--portfolio`)
- **`that: [expr, ...]`** — Every node matching `when:` must satisfy all listed boolean expressions.
- **`forbid: true`** — Fails if **any** node matches `when:`.
- **`require: true`** — Every contract (matching any `contract.*` guard in `when:`) must contain **at least one** node matching `when:`.

### Cross-contract portfolio assertions (`--portfolio`)
- **`consistent: "${template}"`** — Evaluates the `${field}` template across matching nodes in every contract and flags minority/outlier contracts against the portfolio majority using CATS's drift formatter.
- **`unique: "${template}"`** — Evaluates the `${field}` template across contracts and flags collisions where two or more contracts produce the same value.

*(When a `consistent` or `unique` rule is present during single-contract `cats lint -c`, it is skipped cleanly because cross-contract comparison requires `--portfolio`.)*

### Expression syntax (`when:` / `if:` and `expect.that:`)
Rules use the exact same expression evaluator as `flows.yml` and `correlations.yml`:
- **Logical operators**: `&&` (or `&`), `||` (or `|`), `!`
- **Comparison operators**: `==` (or `=`), `!=`, `>`, `>=`, `<`, `<=`, `contains`, `not contains`, `matches`, `not matches`, `is null`, `is not null`
- **Array semantics**: `contains` and `not contains` perform exact element matching on JSON arrays (so `responseCodes contains '200'` does not falsely match `'2000'`) and substring matching on scalar strings.
- **Functions**: `size(<field>)` returns the element/property count of arrays, objects, or strings.
