---
name: cats-write-lint-rules
description: "Author, test, and refine custom declarative OpenAPI lint rulesets (--rules / --rulesOnly) for single contracts and multi-contract portfolios with CATS. Invoke when the user wants to enforce custom API governance, security policies, REST design standards, x-* metadata rules, or cross-contract consistency/uniqueness checks in YAML."
argument-hint: "-c <openapi.yml> --rules <rules.yml> | --portfolio <glob> --rules <rules.yml>"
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

# CATS — Authoring Declarative OpenAPI Lint Rules (`--rules`)

Use this skill whenever the user wants to write, debug, or organize custom OpenAPI lint rules in YAML for **single-contract linting (`cats lint -c`)** or **cross-contract portfolio governance (`cats lint --portfolio`)** — no running server required.

CATS's lint rules DSL reuses the exact same expression engine and idioms as `flows.yml` and `correlations.yml` (`imports`, `variables`, `when`/`if`, `expect.that`, `${var}` interpolation) while projecting resolved OpenAPI `$ref`s, inherited parameters, effective security, `allOf`-flattened schemas, and `x-*` extensions across **7 plain-English targets** with zero JSONPath.

---

## 1. Decide: Built-In Linter vs. Custom `--rules`

Before writing a custom rule, check whether one of CATS's **68 built-in contract linters** or **13 built-in `@PortfolioLinter` checks** already covers it:
```bash
cats list --linters -j
cats explain --type LINTER <LinterName>
```

Write a custom `--rules` YAML rule when enforcing:
- **Org-specific governance & metadata** (`x-audience`, `x-owner`, `x-api-id`, approved API gateway hosts, internal-vs-public route boundaries, required contact/license fields).
- **Custom REST / security / schema policies** beyond built-in linters (e.g., `DELETE` must return `204`, public APIs must declare `429` with `Retry-After`, write operations must carry specific OAuth2 scopes, component schemas must set `additionalProperties: false`).
- **Cross-contract portfolio consistency or uniqueness** (`expect.consistent:` for custom tenant/actor headers or shared extensions; `expect.unique:` for `x-api-id`, service prefixes, or custom identifiers).

---

## 2. Running & Verifying Custom Rules (`cats lint`)

```bash
# Single contract: run custom rules alongside the 68 built-in contract linters
cats lint -c <spec> --rules rules.yml -j

# Single contract: run ONLY custom rules (fast feedback loop while authoring)
cats lint -c <spec> --rules rules.yml --rulesOnly -j

# Multi-contract portfolio: run built-in 13 portfolio linters + custom rules
cats lint --portfolio "./services/**/openapi.yml" --exclude "**/fixtures/**" \
  --rules base.yml,org-rules.yml --reportFormat HTML_JS,SARIF -j

# Portfolio: run ONLY custom rules, escalating all warnings to errors
cats lint --portfolio "./services/**/openapi.yml" --rules org-rules.yml --rulesOnly --strict -j
```

Key CLI behaviors:
- `--rules` (alias `--rule`) is repeatable and comma-separated (`--rules a.yml --rules b.yml` or `--rules a.yml,b.yml`).
- `--rulesOnly` skips built-in linters and exits with code `2` if `--rules` is omitted.
- Invalid YAML, missing rule files, cyclic imports, unknown `on:` targets, or invalid `expect:` blocks fail fast with exit code `2` (in both text and `-j` JSON output).
- Every rule emits a distinct **`CustomRule:<name>`** ID in console, HTML, JSON (`-j`), JUnit, and SARIF 2.1.0 reports, and honors `--strict`, `--failOn`, and `--qualityGate`.

---

## 3. Complete `rules.yml` Structure & Syntax

```yaml
# Optional parent rule files (resolved relative to this file; cycles rejected with exit code 2).
# Child rules with the same `name` override imported rules (great for tuning corporate baselines).
imports:
  - "../common/base-rules.yml"

# Optional string constants substituted via ${varName} inside `when`/`if` and `expect` expressions.
# Undeclared ${field} placeholders are preserved for node-level interpolation in `consistent`/`unique`.
variables:
  gatewayHost: "api\\.acme\\.com"
  ownerDomain: "@acme\\.com$"

# Optional case-insensitive tag filters (merged across imports)
# ruleTags: [security, governance]
# skipRuleTags: [experimental]

rules:
  - name: "uniqueRuleName"              # Required. Reported as CustomRule:<name>
    description: "Human-readable check" # Optional. Shown as expected result & finding title
    tags: [governance, security]        # Optional. Filtered by ruleTags / skipRuleTags
    severity: error                     # Optional: warn (default) | error (--strict promotes warn -> error)
    on: operation                       # Required (alias `target:`): contract|server|operation|parameter|response|schema|property
    when: "method == 'POST'"            # Optional (alias `if:`): boolean node filter
    expect:                             # Required: one or more assertions (forbid & require are mutually exclusive)
      that:                             # Every matching node must satisfy all expressions
        - "size(security) > 0"
```

---

## 4. The 7 OpenAPI Targets (`on:`) & Exact Projected Fields

Every projected node automatically includes:
- **`contract.*`** — all fields from the `contract` target (e.g., `contract.name`, `contract.version`, `contract.openApiVersion`, `contract.x-audience`, `contract.contact.email`).
- **`x-*` extensions** — custom OpenAPI extensions declared on that node (for `contract`, both root-level and `info`-level extensions are merged).

| `on:` Target | Projected Fields |
| :--- | :--- |
| **`contract`** | `name`, `openApiVersion`, `title`, `description`, `version`, `contact.name`, `contact.email`, `contact.url`, `license.name`, `license.url`, `servers` (URL array), `securitySchemes` (scheme name array), `pathsCount`, `schemasCount`, `x-*` |
| **`server`** | `url`, `scheme` (`https` \| `http` \| `relative` \| `unparseable`), `host`, `basePath`, `description`, `hasVariables` (bool), `x-*`, `contract.*` |
| **`operation`** | `path`, `method` (`GET`/`POST`/… uppercase), `operationId`, `summary`, `description`, `deprecated` (bool), `tags` (array), `security` (effective scheme names; empty when anonymous fallback `{}` exists), `scopes` (effective OAuth2 scopes array), `responseCodes` (sorted array, e.g. `["200","400"]`), `requestMediaTypes` (array), `hasRequestBody` (bool), `x-*`, `contract.*` |
| **`parameter`** | `method`, `path`, `name`, `in` (`query` \| `path` \| `header` \| `cookie`), `required` (bool), `deprecated` (bool), `description`, `type`, `format`, `enum` (array), `hasExample` (bool), `x-*`, `contract.*` *(path-level and `$ref` parameters are already inherited & resolved)* |
| **`response`** | `method`, `path`, `status` (e.g. `"200"`, `"429"`, `"default"`), `description`, `headers` (header name array), `mediaTypes` (array), `hasBody` (bool), `schemaName` (component schema simple name if `$ref`), `x-*`, `contract.*` |
| **`schema`** | `name`, `type`, `format`, `description`, `deprecated` (bool), `properties` (`allOf`-flattened property name array), `required` (`allOf`-flattened required field array), `enum` (array), `additionalProperties` (`open` \| `closed` \| `typed` \| `unspecified`), `hasAllOf` (bool), `hasOneOf` (bool), `hasAnyOf` (bool), `x-*`, `contract.*` |
| **`property`** | `name`, `schemaName` (qualified schema owner), `location` (JSON pointer), `type`, `format`, `description`, `required` (bool), `nullable` (bool, OAS 3.0 & 3.1), `readOnly` (bool), `writeOnly` (bool), `deprecated` (bool), `minLength`, `maxLength`, `minimum`, `maximum`, `pattern`, `enum` (array), `hasMaxLength` (bool), `hasBounds` (bool), `x-*`, `contract.*` |

---

## 5. The 5 Assertion Types (`expect:`)

### Per-Contract Assertions (work in both `-c` and `--portfolio`)
1. **`expect.that: [expr, ...]`** — Every node matching `when:` must satisfy **all** expressions.
2. **`expect.forbid: true`** — Fails if **any** node matches `when:`.
3. **`expect.require: true`** — Every applicable contract must contain **at least one** node matching `when:`.
   - **Audience guard behavior**: Any `&&`-separated clause in `when:` referencing `contract.*` is evaluated against the contract metadata first; contracts that do **not** satisfy the `contract.*` guard are skipped instead of failing `require: true`.

### Cross-Contract Portfolio Assertions (`--portfolio` with $\ge 2$ contracts)
4. **`expect.consistent: "${template}"`** — Renders `${field}` placeholders on every matching node per contract and flags minority/outlier contracts against the portfolio majority.
5. **`expect.unique: "${template}"`** — Renders `${field}` placeholders across contracts and flags collisions where two or more contracts produce the same value.

*(In single-contract `cats lint -c` mode, `consistent` and `unique` rules are skipped cleanly without error so one shared ruleset works in both single-repo CI and portfolio-wide governance.)*

---

## 6. Expression Syntax (`when:` / `if:` and `expect.that:`)

- **Logical operators**: `&&` (or `&`), `||` (or `|`), `!`
- **Comparison operators**:
  - `==` (or `=`), `!=`, `>`, `>=`, `<`, `<=`
  - `contains`, `not contains` — **exact element match** on JSON arrays (`responseCodes contains '200'` does NOT match `'2000'`); **substring match** on scalar strings.
  - `matches`, `not matches` — Java regex match (`Pattern.compile(...)`; remember YAML double-quoted strings require `\\` for regex backslashes, or use single-quoted YAML scalars).
  - `is null`, `is not null` — tests absence or explicit `null` (prefer `is null` over `!=` when checking missing fields, because `!=` evaluates to `false` on absent fields).
- **Functions**: `size(<field>)` — length of arrays, objects, or strings (`size(security) > 0`, `size(enum) == 0`).
- **Hyphenated keys**: `x-*` extensions work natively in dot paths (`x-api-id`, `contract.x-audience`).

---

## 7. High-Value Rule Recipes

```yaml
variables:
  gatewayHost: "api\\.acme\\.com"

rules:
  # Require org metadata on every contract
  - name: "requireContractOwnership"
    description: "Every contract must declare x-owner, x-audience, and contact email"
    tags: [governance]
    severity: error
    on: contract
    expect:
      that:
        - "x-owner is not null"
        - "x-audience matches '^(public|partner|internal)$'"
        - "contact.email matches '@acme\\.com$'"

  # Public APIs must use production gateway HTTPS URLs
  - name: "publicGatewayHost"
    description: "Public APIs must serve from the Acme API gateway over HTTPS"
    tags: [governance, security]
    severity: error
    on: server
    when: "contract.x-audience == 'public'"
    expect:
      that:
        - "scheme == 'https'"
        - "url matches '^https://${gatewayHost}/[a-z-]+/v[0-9]+$'"

  # Forbid internal/admin/actuator routes on public APIs
  - name: "noInternalRoutesOnPublicApis"
    description: "Public APIs must not expose internal, admin, or actuator paths"
    tags: [security]
    severity: error
    on: operation
    when: "contract.x-audience == 'public' && path matches '^/(internal|admin|actuator|debug)(/|$)'"
    expect:
      forbid: true

  # Require rate-limit 429 response with Retry-After on public APIs
  - name: "publicApisDocument429"
    description: "Public APIs must declare at least one 429 response with Retry-After header"
    tags: [governance]
    severity: warn
    on: response
    when: "contract.x-audience == 'public' && status == '429' && headers contains 'Retry-After'"
    expect:
      require: true

  # Require auth on all mutating operations
  - name: "mutatingOpsRequireAuth"
    description: "Write operations must enforce effective authentication"
    tags: [security]
    severity: error
    on: operation
    when: "method == 'POST' || method == 'PUT' || method == 'PATCH' || method == 'DELETE'"
    expect:
      that:
        - "size(security) > 0"

  # Require closed additionalProperties on component object schemas
  - name: "closedComponentSchemas"
    description: "Component object schemas should declare additionalProperties: false"
    tags: [schema]
    severity: warn
    on: schema
    when: "type == 'object' && size(properties) > 0"
    expect:
      that:
        - "additionalProperties == 'closed'"

  # Require maxLength on non-enum string properties
  - name: "boundedStringProperties"
    description: "Non-enum string properties should declare maxLength"
    tags: [schema]
    severity: warn
    on: property
    when: "type == 'string' && size(enum) == 0"
    expect:
      that:
        - "hasMaxLength == true"

  # Cross-contract consistency: tenant header name, type, and requiredness
  - name: "consistentTenantHeader"
    description: "Tenant headers across services must share one canonical name, type, and requiredness"
    tags: [portfolio]
    severity: warn
    on: parameter
    when: "in == 'header' && name matches '(?i).*tenant.*'"
    expect:
      consistent: "${name} (${type}, required=${required})"

  # Cross-contract uniqueness: every contract must have a unique x-api-id
  - name: "uniqueApiId"
    description: "Every contract in the portfolio must declare a unique x-api-id"
    tags: [portfolio, governance]
    severity: error
    on: contract
    expect:
      unique: "${x-api-id}"
```

---

## 8. Common Pitfalls & Authoring Guidelines

1. **Test missing fields with `is null` / `is not null`, never `!=`**: `x-owner != 'foo'` returns `false` if `x-owner` is absent; write `x-owner is not null && x-owner != 'foo'`.
2. **Keep `contract.*` guards top-level in `&&` chains when using `expect.require: true`**: Write `when: "contract.x-audience == 'public' && status == '429'"` (not wrapped inside `||`) so CATS can cleanly scope the requirement to matching contracts only.
3. **Avoid double-escaping mistakes in regexes**: In double-quoted YAML (`"..."`), write `\\.` and `\\d`; in single-quoted YAML (`'...'`), write `\.` and `\d` directly (double single-quotes `''` inside single-quoted YAML strings).
4. **Do not collide `variables:` names with node fields**: If you define `variables: { name: "acme" }`, `${name}` in `consistent: "${name}"` would be substituted with `"acme"` at parse time instead of reading the projected node's `name` field. Name `variables:` distinctly (e.g. `gatewayHost`, `orgPrefix`).
5. **Override corporate baselines cleanly by `name`**: To relax severity or adjust a regex from an imported `base-rules.yml`, re-declare a rule with the exact same `name:` in your local `rules.yml` — child rules replace imported rules with the same `name`.

---

## 9. Agent Authoring & Verification Loop

When asked to write or update custom lint rules:
1. Inspect the target OpenAPI contract(s) (or sample contracts in the portfolio) to verify exact `x-*` extension names, server URLs, header names, and status codes.
2. Check `cats list --linters -j` so you do not duplicate an existing built-in linter unless the user explicitly asks for `--rulesOnly`.
3. Write the minimal, clear `rules.yml` (grouping shared rules into an imported baseline if multiple services are involved).
4. Execute and verify with real JSON output:
   ```bash
   cats lint -c <spec> --rules rules.yml --rulesOnly -j
   # or for portfolio rules:
   cats lint --portfolio "<glob>" --rules rules.yml --rulesOnly -j
   ```
5. Confirm:
   - Exit code is **not `2`** (no YAML/syntax/schema errors).
   - Every rule reports as `CustomRule:<name>` with expected pass/warn/error verdicts against both compliant and intentionally non-compliant cases.
