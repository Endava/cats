---
sidebar_position: 2
description: Fuzz non-OpenAPI endpoints
---

# Template Fuzzer

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `TemplateFuzzer` |
| **Log Key** | N/A; the selected mutator is included in each scenario. |
| **Description** | Fuzzes non-OpenAPI endpoints from a request template. |
| **Enabled by default?** | No. Enable it with `cats template`. |
| **Target fields** | Targets supplied with `--targetFields`; these may be body fields, path/query parameters, or headers. |
| **Expected result** | Responses are evaluated with the configured match or ignore conditions. |
| **Fuzzing logic** | Iteratively replaces selected template targets with built-in mutator payloads or values from `-w`/`--words`. |
| **Conditions when this fuzzer will be skipped** | When no target is supplied, a target is not present in the template request, or the request cannot be parsed. |
| **HTTP methods that will be skipped** | Body mutation is skipped for methods without bodies; path/query/header mutation remains available. |
| **Reporting** | Reports responses according to the configured response-code and match conditions. |

The `TemplateFuzzer` can be used to fuzz non-OpenAPI endpoints using the `cats template` subcommand *(note: the legacy `cats fuzz` alias and short flags `-d`/`-t` were removed in CATS 16.0.0)*.
If the target API does not have an OpenAPI spec available, you can use a request template to run a targeted set of payloads:

```shell
cats template -H header=value -X POST --data '{"field1":"value1","field2":"value2","field3":"value3"}' --targetFields "field1,field2,header" -i "2XX,4XX" http://service-url
```

:::tip
For nested objects supply dot-notation paths: `field.subfield`. You can also load the request body from a file with `--data @payload.json`.
:::

The command will:
- send a `POST` (`-X` argument) request to `http://service-url`
- use `{"field1":"value1","field2":"value2","field3":"value3"}` (`--data` argument) as a template
- iteratively replace each of the `field1,field2,header` elements (`--targetFields` argument) with fuzz data and send each request to the service endpoint
- ignore `2XX,4XX` response codes (`-i` argument) and report an `error` when the received response code is not in this list

:::info
It was a deliberate choice to limit the fields for which the `TemplateFuzzer` will run by supplying them using the `--targetFields` argument.
:::

The `TemplateFuzzer` sends the following types of data:
- null values
- empty values
- zalgo text
- abugidas characters
- large random unicode data
- very large strings
- single and multi code point emojis
- unicode control characters
- unicode separators
- unicode whitespaces

For a full list of arguments run `cats template -h`.

:::note
You can also supply your own dictionary of data using the `-w file` (`--words`) argument, pass `-j` / `--json` for structured JSON output on `stdout`, pass `-q` / `--quiet`, and enforce quality gates (`--failOn`, `--qualityGate`, `--baseline`, `--failOnNewWarnings`, `--failOnNewVariants`, `--failOnNotComparable`). `cats template` exits with code `1` when findings violate the configured quality gate (and includes `exitCode` and `baselineComparison` in `-j` JSON output).
:::

:::info
HTTP methods with bodies are fuzzed at the request payload and headers level.
HTTP methods without bodies are fuzzed at path parameters, query parameters, and headers level. In this case you don't need to supply `--data`.
:::

This is an example for a `GET` request:

```shell
cats template -X GET --targetFields "path1,query1" -i "2XX,4XX" http://service-url/path1?query1=test&query2
```

# TemplateFuzzer with continuous fuzzing
You can also run the `TemplateFuzzer` in continuous mode using the `--random` argument.
It runs similarly to [Continuous Fuzzing Mode](/docs/getting-started/running-cats#continuous-fuzzing-mode) based on the registered mutators.
Provide a match condition using `--matchResponse*` (`--mc`, `--ms`, `--mw`, `--ml`, `--mr`, `--mi`) or an ignore condition using `--ignoreResponse*` (`-i`, `--is`, `--iw`, `--il`, `--ir`, optionally with `-k`).

```shell
cats template -X GET --targetFields "path1,query1" -i "2XX,4XX" http://service-url/path1?query1=test&query2 --random --stopAfterTimeInSec 5
```
