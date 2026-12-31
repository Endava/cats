# Troubleshooting

## CATS seems to be stuck

These are some of the common reasons why CATS might appear to be stuck:

- **Network issues**: CATS might be waiting for a response from the server. Check the network connection and the server status.
- **Server issues**: The server might be slow or unresponsive. Check the server logs and the server status.
- **Many fields inside the request(s)**: If the request has many fields, CATS might take longer to generate the tests, as many fuzzers are running for each field. You can limit the number of fields to be fuzzed using `--limitFuzzedFields`.
- **Usage of `anyOf`/`oneOf` in request schemas**: If the request schema contains `anyOf` or `oneOf`, CATS generates tests for possible combinations. Limit combinations with `--limitXxxOfCombinations=10`.
- **Self-reference in the request schema**: If the request schema contains self-references, limit the depth using `-L` / `--selfReferenceDepth` (default: `2`).

When running in default mode, CATS prints live hairline wave progress on `stderr` with the current path and fuzzer. If the same fuzzer appears stuck for a long time, press `Ctrl+C` (exits with `130`) and re-run with `-vv` (per-test execution log) or `-vvv` (full debug trace) to inspect details.

## CATS is not generating meaningful values in the request

CATS generates values based on the request schema using examples, field names, and/or formats. If the request schema is not well-defined, CATS might generate generic values.
Set examples for each property, add OpenAPI `format` values (list all supported formats with `cats list --formats`), or pin domain values in `refData:` inside `cats.yml` (or `--refData`).

## CATS is generating too many tests

CATS generates tests based on the request schema and enabled fuzzers. Check [Slicing Strategies](../getting-started/slicing-strategies.md), [Fuzzer Profiles](../getting-started/fuzzer-profiles.md), and [Filtering Reports](../getting-started/filtering-reports.md).

## CATS stops, saying it cannot generate values for a field

If a `pattern` regex on a property is too complex for the built-in regex and format generators, provide an `example`, declare a standard `format`, pin a value in `refData`, or simplify the `pattern`.

## CATS report takes too long to open

Check [Slicing Strategies](../getting-started/slicing-strategies.md) and [Filtering Reports](../getting-started/filtering-reports.md), or use `--srs` (`--skipReportingForSuccess`) / `-k` (`--skipReportingForIgnored`) to keep reports focused on findings. For large contracts, `--maxHtmlPerProblem 10` writes fewer HTML pages and `--summaryOnly` writes only the summary files. See [Reducing the report size](../getting-started/filtering-reports.md#reducing-the-report-size).

## CATS reports rejected requests as accepted, because the API always returns 200

If the API returns the real status in the response body, use `--responseStatusField` or `responseStatusMapping:` in `cats.yml`. See [Response Status Mapping](../advanced-topics/response-status-mapping.md).

## CATS stops, saying the contract does not declare the operations of all flow steps

A step from the file supplied to `cats run` or `--securityFlow` has a path or an HTTP method which is not in the contract. Compare the listed steps with the output of `cats list --paths -c openapi.yml`.

## Triage or replay cannot use a report

Both commands need the `TestXXX.json` files. These are missing from reports created with `--summaryOnly` and, by default, from the ones created by `cats lint`. Run CATS again without `--summaryOnly`, or run `cats lint` with `--reportFormat HTML_JS,HAR` for triage. Lint reports cannot be replayed, because linting does not send any requests.

## CATS generates the same number of tests in consecutive runs with the same configuration

Unlike purely random fuzzers, CATS uses deterministic fuzzers driven by the OpenAPI schema and `--seed`. For continuous random mutation fuzzing, use `cats random` (or `--stopAfterTimeInSec` + `--fillTimeBudget`). See [Continuous Fuzzing Mode](../getting-started/running-cats.md#continuous-fuzzing-mode).

## CATS doesn't generate any tests

CATS stops with exit code `2` and the message `No operations defined in the OpenAPI contract.` when the contract has no operations. Otherwise, check for:
- **Fuzzers are disabled**: Verify fuzzer names supplied to `--fuzzers` (`cats list --fuzzers`). Remember that in 16.0.0, legacy `*TrimValidate*` / `*SanitizeValidate*` suffixes were removed.
- **Filters are too restrictive**: Check `--ignoreResponse*` or `--matchResponse*` arguments.
- **Non-existent paths**: Verify paths supplied to `--paths` (`cats list --paths -c openapi.yml`).

## CATS generates tests that are not valid for your API

- **Ignore expected responses**: Use `--ignoreResponseCodes` (`-i`), `--ignoreResponseRegex` (`--ir`), etc., optionally with `-k` (`--skipReportingForIgnored`). *(Note: `--filterResponse*` flags were removed in 16.0.0.)*
- **Skip specific fuzzers**: `--skipFuzzers` (supports scoped skips like `"DELETE /orders*=RemoveFields"`).
- **Skip specific paths**: `--skipPaths`.
- **Skip specific HTTP methods**: `--skipHttpMethods`.
- **Skip specific request fields**: `--skipFields` (using dot notation, e.g., `address.city`).
- **Skip specific OpenAPI formats**: `--skipFieldFormats`.
- **Skip specific OpenAPI field types**: `--skipFieldTypes`.
- **Skip specific request headers**: `--skipHeaders`.

If you think there might be a bug in CATS, please open an issue on the [GitHub repository](https://github.com/Endava/cats/issues/new/choose).

## Change expected response code for specific fuzzers

Configure `fuzzersConfig:` inside [`cats.yml`](../getting-started/project-config.md). See [Customizing Expected HTTP Response Codes](../advanced-topics/fuzzers-config.md).

## CATS generates requests that are not valid

In rare cases, complex combinations of `anyOf`, `oneOf`, and `allOf` or cross-field business rules can require hints. Use `refData:` or `correlations:` in [`cats.yml`](../getting-started/project-config.md), or run `cats triage --exportCorrelations correlations.yml`. If it looks like a CATS bug, please open an issue on the [GitHub repository](https://github.com/Endava/cats/issues/new/choose).
