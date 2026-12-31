---
hide_table_of_contents: true
---

# Alternate Media Types

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `AlternateMediaTypesFuzzer` |
| **Description** | Tests the request and response media types which an operation declares in addition to the one used by the other fuzzers. For example, when an operation accepts JSON, XML and YAML, the other fuzzers send JSON, and this one sends XML and YAML. |
| **Enabled by default?** | Yes (included in `security`, `ci`, `coverage`, `crash`, and `full` profiles) |
| **Expected result** | `2XX` or `4XX` for valid requests, `4XX` for malformed ones |
| **Fuzzing logic** | For each additional request format (JSON, XML, YAML, form, plain text or NDJSON), sends the valid request encoded in that format. For JSON, XML, YAML and form, it also sends malformed bodies, including an XML document with a `DOCTYPE` entity and a YAML document with a Java type tag. For each additional format declared by `2XX` responses (JSON, XML, YAML or plain text), sends the valid request with the matching `Accept` header. |
| **Conditions when this fuzzer will be skipped** | When the operation does not declare another supported format. Only the first media type of each format is tested. |
| **HTTP methods that will be skipped** | None. Request formats are only tested for methods with a body. |
| **Reporting** | Reports `error` if a malformed body is accepted with `2XX`, or if any of the requests fails with `5XX`. Other results follow normal CATS reporting. |

See [Content Negotiation](/docs/advanced-topics/content-negociation#selecting-the-request-content-type) for how CATS selects the media type used by the other fuzzers.
