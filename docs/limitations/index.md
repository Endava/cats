# Limitations

## Native Binaries and Dynamic Expressions
Starting with CATS 16.0.0, all dynamic values (`#(...)` shorthand functions, `${...}` / `request.*` / `path.*` / `response.*` context expressions, and `$$ENV_VAR` placeholders) are evaluated with zero reflection, so GraalVM native binaries and the uber-JAR behave identically. Legacy reflective `T(...)` SpEL expressions were removed in 16.0.0 (see [Dynamic Values](../advanced-topics/dynamic-values.md)).

## API specs
CATS primarily targets OpenAPI 3.0 and 3.1 specifications (as well as Swagger 2.0, which is converted to OpenAPI 3.0 when it is read). For endpoints without an OpenAPI specification, CATS provides request-template fuzzing through the `cats template` subcommand.

## Media types and HTTP methods
The Fuzzers have the following support for media types and HTTP methods:
- JSON (`application/json`, `*+json`), `application/x-www-form-urlencoded`, XML (`application/xml`, `text/xml`, `*+xml`), YAML (`application/yaml`, `text/yaml`, `*+yaml`), `text/plain`, NDJSON (`application/x-ndjson`, `application/ndjson`), `application/octet-stream`, and `multipart/form-data` request bodies (see [Content Negotiation](../advanced-topics/content-negociation.md))
- HTTP methods: `POST`, `PUT`, `PATCH`, `GET`, `DELETE`, `HEAD` (and `TRACE` when explicitly enabled via `--httpMethods`)

## Additional Parameters
If a response contains a free-form map declared with `additionalProperties`, CATS may flag response schema validation as `warn` when concrete property schemas cannot be verified.

## Regexes within `pattern`
CATS uses a mix of regex and data/format-driven generators in order to generate strings based on `pattern` and `format` (including intersecting multiple `allOf` patterns). Extremely complex or backreference-heavy regular expressions may still have limitations.
