---
sidebar_position: 9
description: Test APIs which return the real status in the body of an HTTP 200 response
---

# Response Status Mapping

Some APIs answer with HTTP `200` even when a request fails, and return the real status in the response body:

```json
{
  "result": {
    "providerCode": 400,
    "message": "name is required"
  }
}
```

By default, CATS evaluates the HTTP status, so a correctly rejected request is reported as accepted. Response status mapping tells CATS where to read the real status.

## Reading an HTTP status from the body

When the field holds an HTTP status, pass its path with `--responseStatusField`:

```bash
cats -c openapi.yml -s http://localhost:8080 --responseStatusField result.providerCode
```

- The path uses dots for nested fields and indices for arrays, such as `errors[0].status`.
- The value must be a number, or a text with three digits, between `100` and `599`. For any other value, CATS keeps the HTTP status.
- The field is only read from HTTP `200` responses with a JSON body.

The option is available for `cats`, `cats run`, `cats random`, `cats template`, `cats smoke`, `cats replay` and `cats triage --verify`.

## Mapping application codes

When the API uses its own codes, or wraps errors in other statuses than `200`, configure `responseStatusMapping:` in [`cats.yml`](../getting-started/project-config.md):

```yaml
responseStatusMapping:
  field: "result.code"
  whenHttpStatus: [200, 202]
  values:
    OK: 200
    E42: 422
    NOT_FOUND: 404
```

| Key | Required | Description |
| --- | --- | --- |
| `field` | Yes | Path of the field with the status. |
| `whenHttpStatus` | No | HTTP statuses for which the field is read. Default: `[200]`. |
| `values` | No | HTTP status for each value of the field. Values which are not listed are used directly when they are HTTP statuses. |

`--responseStatusField` replaces only `field`. The `whenHttpStatus` and `values` entries from `cats.yml` still apply.

## What changes in a run

- Fuzzers evaluate the mapped status. The contract response is looked up by the mapped status first, and then by the HTTP status.
- Reports show both statuses, for example `400 (wire: 200 via result.providerCode)`. The JSON files keep the original status in `wireResponseCode` (`TestN.json`) and `wireHttpResponseCode` (`cats-summary-report.json`).
- [Runtime resource reuse](./runtime-resource-reuse.md) and `cats triage --exportRefData` only learn values when both statuses are successful.
- `cats triage --exportContractPatch` uses the HTTP status, because this is what the contract documents.

:::note HEAD requests
`HEAD` responses have no body, so their real status is not known. When a rejection is expected and `HEAD` returns a `2XX`, the result is reported as inconclusive (`info`) instead of an error.
:::

## Replay and triage

CATS saves the field used by each test, so `cats replay` and `cats triage --verify` read it again without other options. If your API uses its own codes, keep `responseStatusMapping.values` in `cats.yml`. CATS cannot translate a new code without it.

When the status cannot be determined, for example because the field is missing or its value is unknown, `cats triage --verify` reports `INCONCLUSIVE`. `cats replay` prints a warning and does not write the result to the `--output` folder.
