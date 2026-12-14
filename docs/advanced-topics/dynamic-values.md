---
sidebar_position: 5
description: How to supply dynamic values in CATS configuration
---

# Dynamic Values

You can supply dynamic values in [`cats.yml`](../getting-started/project-config.md), [`FunctionalFlowFuzzer`](../fuzzers/special-fuzzers/functional-fuzzer) files, [`SecurityFuzzer`](../fuzzers/special-fuzzers/security-fuzzer) files, `--correlations` files, `--refData` files, and `--headers` files using **zero-reflection shorthand generators (`#(...)`)**, **context expressions (`${...}`, `request.*`, `path.*`, `response.*`)**, and **environment variables (`$$ENV_VAR`)**.

## Shorthand generators (`#(...)`)

Shorthand functions use the `#(...)` syntax and can be used standalone, embedded inside larger strings, or composed with one another:

```yaml
name: "Pet-#(alphanumeric(8))"
invoiceCode: "INV-#(upper(alpha(3)))-#(numeric(4))"
tokenHex: "#(upper(hex(16)))"
currency: "#(pick(USD,EUR,GBP))"
email: "#(email)"
identifier: "#(uuid)"
sortableId: "#(ulid)"
country: "#(countryCode)"
isActive: "#(bool)"
createdOn: "#(today)"
futureDate: "#(todayPlus(30))"
expiresAt: "#(nowPlusHours(2))"
epochSeconds: "#(epoch)"
signature: "#(sha256(cats))"
quantity: "#(randomInt(1,10))"
accountIban: "#(iban)"
cardBin: "#(substring(cardnumber, 0, 6))"
```

### Identifiers, Strings, Numbers & Booleans
- `#(uuid)` — RFC 4122 UUID (seeded when `--seed` is set)
- `#(ulid)` — 26-character lexicographically sortable ULID
- `#(email)` — random valid `@cats.io` email address
- `#(country)` or `#(countryCode)` — random ISO 3166-1 alpha-2 country code (e.g. `US`, `RO`, `DE`)
- `#(alphanumeric)`, `#(alphabetic)` (or `#(alpha)`), `#(numeric)`, `#(ascii)`, `#(hex)` — random string of default length `12`, or pass `(length)` / `(min,max)` (for example `#(alphanumeric(16))`, `#(numeric(4,8))`, or `#(hex(24))`)
- `#(upper)` (or `#(uppercase)`) and `#(lower)` (or `#(lowercase)`) — when called without arguments, generate a 12-character random uppercase (`[A-Z]{12}`) or lowercase (`[a-z]{12}`) alphabetic string
- `#(randomInt(max))` or `#(randomInt(min,max))` — random integer in `[0, max)` or `[min, max)`
- `#(bool)` (aliases `#(boolean)`, `#(randomBoolean)`) — random boolean (`true` or `false`)
- `#(pick(v1,v2,...))` or `#(oneOf(v1,v2,...))` — picks one value at random from comma-separated candidates (supports quoted literals, context variables, and nested shorthand functions such as `#(pick(upper(alpha(4)),numeric(4)))`)

### OpenAPI Format Generators (`#(<openApiFormat>)`)
Every registered CATS OpenAPI format generator (`ValidDataFormatGenerator`) and its shorthand aliases are automatically available as `#(<format>)` functions:
- Matching is **case- and punctuation-insensitive** (e.g. `#(cardnumber)` and `#(card-number)` resolve to the same generator).
- Examples: `#(cardnumber)`, `#(iban)`, `#(bic)`, `#(currencyCode)`, `#(firstName)`, `#(lastName)`, `#(phoneNumber)`, `#(ipv4)`, `#(ipv6)`, `#(jwt)`, `#(ssn)`, `#(vin)`, `#(semver)`, `#(hostname)`, `#(uri)`.
- Built-in shorthand functions above always take precedence when a name overlaps.
- Composes with all string, encoding, and hashing helpers below (for example `#(substring(cardnumber, 0, 6))`, `#(upper(iban))`, or `#(sha256(jwt))`).
- Run `cats list --formats` to see all available OpenAPI format names.

### Dates, Timestamps & Epoch
- `#(now)` — current UTC `OffsetDateTime` (`ISO-8601`)
- `#(nowPlusDays(days))`, `#(nowMinusDays(days))`, `#(nowPlusHours(hours))`, `#(nowMinusHours(hours))` — UTC `OffsetDateTime` offset from now
- `#(today)` — current UTC `LocalDate` (`YYYY-MM-DD`)
- `#(todayPlus(days))`, `#(todayMinus(days))` — `LocalDate` offset by `days`
- `#(epoch)` (aliases `#(epochSeconds)`, `#(timestamp)`) — current Unix epoch timestamp in seconds
- `#(epochMillis)` (alias `#(timestampMillis)`) — current Unix epoch timestamp in milliseconds

### Composable String, Encoding & Hashing Helpers
String and encoding helpers accept a literal, a saved context variable, a JSON context expression (`${request.name}`, `response.code`, `${path.slug}`), an embedded template (`pre-#(alpha(4))-post`), or a nested shorthand function (such as `#(upper(replace(${request.id}, '-', '_')))`):
- `#(upper(expr))` / `#(uppercase(expr))` — converts the resolved value to uppercase (e.g. `#(upper(alphabetic))`, `#(upper(alpha(6)))`, `#(upper(uuid))`)
- `#(lower(expr))` / `#(lowercase(expr))` — converts the resolved value to lowercase (e.g. `#(lower(alphanumeric(10)))`)
- `#(capitalize(expr))` — capitalizes the first character and lowercases the remainder (e.g. `#(capitalize(alphabetic(6)))`)
- `#(trim(expr))` — trims leading and trailing whitespace
- `#(reverse(expr))` — reverses the resolved string
- `#(substring(expr, start))` / `#(substring(expr, start, end))` (alias `#(substr(...))`) — slices a string from `start` (inclusive) to `end` (exclusive, clamped to the string length; e.g. `#(substring(${request.id}, 0, 3))`)
- `#(replace(expr, target, replacement))` — replaces all literal occurrences of `target` with `replacement` (e.g. `#(replace(${request.phone}, '-', ''))`)
- `#(length(expr))` / `#(len(expr))` — returns the character length of the resolved value
- `#(base64(expr))` — standard UTF-8 Base64 encoding
- `#(base64Url(expr))` — URL-safe UTF-8 Base64 encoding without padding
- `#(sha256(expr))` — lowercase hexadecimal SHA-256 digest (can be combined with `upper`, e.g. `#(upper(sha256(cats)))`)
- `#(md5(expr))` — lowercase hexadecimal MD5 digest
- `#(urlEncode(expr))` — UTF-8 URL encoding

### Type Conversion Helpers
Explicit type conversion helpers are useful when coercing string `$$ENV_VAR` values into JSON numbers/booleans or forcing a numeric variable back to a JSON string:
- `#(int(expr))` (aliases `#(toInt(expr))`, `#(long(expr))`) — parses a trimmed integer into a JSON integer (e.g. `#(int($$EXPIRY_MONTH))`)
- `#(float(expr))` (aliases `#(toFloat(expr))`, `#(double(expr))`, `#(number(expr))`) — parses a trimmed decimal/floating-point value into a JSON number (e.g. `#(float($$RATE))`)
- `#(bool(expr))` (aliases `#(toBool(expr))`, `#(boolean(expr))`) — parses `true` / `false` (case-insensitive) into a JSON boolean (e.g. `#(bool($$DRY_RUN))`; note `#(bool)` without arguments still generates a random boolean)
- `#(str(expr))` (aliases `#(string(expr))`, `#(toString(expr))`) — keeps the resolved value as a JSON string without automatic numeric/boolean coercion (e.g. `#(str(${numericCode}))`)

### Flow Variables (`${var}` & Optional `${var?}`)
- `${varName}` — substitutes a variable defined in `variables:`, `forEach:`, or captured by an earlier step's `save:`. Native YAML types (`number`, `boolean`, `null`, lists, maps) are preserved when referenced standalone.
- `${varName?}` — optional variant in functional flows: omits the body field, nested field, list element, query parameter, or header when `varName` is `null` or unset (and resolves to `""` when embedded in a larger string).

### Environment Variables (`$$ENV_VAR`)
- `$$ENV_VAR` — reads `ENV_VAR` from the process environment (or `--envFile` / `./.env`) and automatically masks its value in console output and HTML/JSON reports. `$$ENV_VAR` resolves both as a standalone value (`"$$API_AUTH"`) and embedded inside larger strings (`"Bearer $$API_TOKEN"`). Always single-quote `$$ENV_VAR` in shell commands (`-H 'Authorization=Bearer $$API_TOKEN'`) so bash does not expand `$$` to its process ID.

## Context Expressions (`${var}`, `request.*`, `path.*`, `response.*`)

CATS resolves context lookups and embedded `${...}` placeholders using a zero-reflection `ContextExpressionParser`, supporting saved variables (`${subName}`), request fields (`${request.plan}` / `request.plan`), path parameters (`${path.id}` / `path.id`), and response fields (`${response.id}` / `response.id`).

```yaml
steps:
  - name: "createSubscription"
    description: "Create a subscription expiring in 10 days"
    POST: "/subscriptions"
    body:
      plan: "PRO"
      billing.expiresAt: "#(nowPlusDays(10))"
    save:
      - subName: "name"
    expect:
      status: 201
      that:
        - "response.expiry > '#(today)'"
```

## Legacy `T(...)` SpEL Expressions (Removed in 16.0.0)

:::warning Removed in CATS 16.0.0
Legacy reflective `T(java.time....)` and `T(org.apache.commons.lang3....)` SpEL expressions (`MiniDslParser`) were **removed in CATS 16.0.0** and are no longer evaluated. Migrate them to zero-reflection `#(...)` shorthand functions and native `expect.that:` expressions. See the [16.0.0 migration table](../upgrading-to-16.md#retirement-of-legacy-t-spel-reflection--dot-notation-standardization).
:::

Method calls on context values (for example `${name}.toUpperCase()` or `response.code.trim()`) were evaluated by the same reflective parser and are no longer invoked either; use shorthand functions such as `#(upper(${name}))` or `#(trim(response.code))` instead. When `headers`, `queryParams`, `refData`, `correlations`, or functional/security flow files still contain `T(...)` expressions, CATS sends them as literal values and lists them in a notice at the end of the run.
