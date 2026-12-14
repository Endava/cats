---
sidebar_position: 19
description: Select a predefined or custom set of CATS fuzzers
---

# Fuzzer Profiles

Profiles select a useful set of fuzzers without requiring a long
`--fuzzers` value. List the built-in profiles with:

```bash
cats list --profiles
```

You can also inspect a specific profile and see the description of each fuzzer it includes with:

```bash
cats explain --type profile security
```

Use a profile with the OpenAPI fuzzing command:

```bash
cats -c openapi.yml -s http://localhost:8080 --profile security
cats -c openapi.yml -s http://localhost:8080 --profile quick
cats -c openapi.yml -s http://localhost:8080 --profile coverage
cats -c openapi.yml -s http://localhost:8080 --profile crash
```

The built-in profiles are:

- `health-check` runs `HappyPath` to verify that endpoints are reachable.
- `coverage` runs a fast positive, field-removal, and error-guided repair blitz (`HappyPath`, `OnlyRequiredFields`, `DummyContentTypeHeaders`, `EmptyJsonBody`, `DefaultValuesInFields`, `ExamplesFields`, `AlternativeDateTimeFormatsFields`, `QueryObjectAsRequestBody`, `RemoveFields`, `NumericValuesInStringFields`, `ErrorGuidedInputRepair`) to maximize operation and code coverage.
- `crash` runs high-impact boundary, OpenAPI constraint (`exclusiveMinimum`/`exclusiveMaximum`, `multipleOf`, `minItems`, `minProperties`, `oneOf`, `const`/`not`, simultaneous max boundaries), type-coercion, injection, mass-assignment (`readOnly`), HTTP parameter pollution, verb-override tunneling, control-character, Unicode, and resource fuzzers targeting `5XX` server crashes.
- `type-coercion` runs type-coercion fuzzers (along with `HappyPath` and `OnlyRequiredFields`) targeting automatic type conversion issues in frameworks and libraries.
- `security` focuses on OWASP-style injection (SQLi, NoSQLi, LDAP, XXE, SSTI, Command, Path Traversal, XSS, SSRF, ORM sort-column leak, HTTP Parameter Pollution), authentication & access-policy oracles (`BypassAuthentication`, `HeadGetParityAndAuthBypass`, `PathNormalizationAclBypass`, `AuthenticatedRejectedAsAnonymous`, `ResourceExistenceLeakage`, `AnonymousAccessWhereDenied`), IDOR, mass assignment (including `readOnly` and `additionalProperties`), verb-override tunneling, idempotency conflicts, sensitive data exposure, resource lifecycle, and security-header checks.
- `quick` is a fast, **app-focused CI/CD smoke suite** (54 fuzzers) targeting application-level negative validation, numeric/string/collection boundaries, format/enum/schema constraints, query/search/cursor/code-domain crash finders, cross-field domain rules, app auth essentials (`BypassAuthentication`, `ReadOnlyFieldsMassAssignment`, `SensitiveDataExposure`), and stateful CRUD/collection behavior (`PatchOmittedFieldsClobber`, `PartialUpdatePut`, `PaginationLimitHonored`, `FilterParameterHonored`, `CheckDeletedResourcesNotAvailable`, `RejectedUpdateSideEffects`, `CheckReadsStillWork`). It deliberately omits server/framework plumbing and multi-payload security/coercion scanners so runs stay fast even on large APIs.
- `compliance` focuses on OWASP API Security Top 10 (2023) (including access-policy, HEAD parity, and path-normalization ACL checks) and contract-related checks.
- `ci` provides a deeper suite for CI/CD pipelines covering functional correctness, boundaries, OpenAPI constraints, business logic, parser robustness, and security essentials (including `AuthenticatedRejectedAsAnonymous`).
- `full` runs all fuzzers and is the default.

The `security`, `ci`, and `crash` profiles include the decoder, parser,
Unicode normalization, content-type parameter, and combined header and body
checks. The `ci` profile also includes the OPTIONS Allow and collection filter
checks and the PUT and rejected-update consistency checks. See the
[Field Fuzzers](../fuzzers/field-fuzzers/index.md),
[Header Fuzzers](../fuzzers/header-fuzzers/index.md), and
[HTTP Fuzzers](../fuzzers/http-fuzzers/index.md) for individual profile membership.

The `Multipart*` fuzzers run only on operations that send `multipart/form-data` and are part of the following profiles:

- `security`: `MultipartDuplicateParts`, `MultipartOversizedFile`, `MultipartHostileFileNames`
- `quick`: `MultipartEmptyFile`
- `compliance`: `MultipartOversizedFile`
- `ci`: `MultipartMalformedBoundary`, `MultipartMissingPartHeaders`, `MultipartEmptyFile`, `MultipartHostileFileNames`
- `crash`: `MultipartDuplicateParts`, `MultipartMalformedBoundary`, `MultipartMissingPartHeaders`, `MultipartEmptyFile`
- `full`: all of them

The active fuzzer profile is also displayed in the generated HTML summary report (`cats-report/index.html`).

Use `cats smoke` or `--profile health-check` to run the minimal `health-check`
profile before the full fuzzing run:

```bash
cats smoke -c openapi.yml -s http://localhost:8080
cats -c openapi.yml -s http://localhost:8080 --profile health-check
```

You can provide additional profiles either inline under `profiles:` in [`cats.yml`](./project-config.md) or in a standalone YAML file with `--profileFile`. Custom profiles defined in `cats.yml` are also displayed by `cats list --profiles` and `cats explain --type profile <name>`. The format is:

```yaml
profiles:
  api-smoke:
    description: Smoke tests for the public API
    fuzzers:
      - HappyPath
      - OnlyRequiredFields
      - InvalidValuesInEnumsFields
```

If `--fuzzers` is supplied explicitly, it takes precedence over `--profile`.
