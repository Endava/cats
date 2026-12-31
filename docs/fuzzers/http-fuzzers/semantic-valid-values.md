---
hide_table_of_contents: true
---

# Semantic Valid Values

| Item | Description |
|:--|:--|
| **Full Fuzzer Name** | `SemanticValidValuesFuzzer` |
| **Description** | Sends valid requests with realistic values, in order to reach code which generated values do not reach. |
| **Enabled by default?** | Yes (included in `coverage` and `full` profiles) |
| **Target field types** | String and numeric fields from the request body, query and path parameters |
| **Expected result** | `2XX` or `4XX` |
| **Fuzzing logic** | *1.* **Known values**: replaces up to 2 fields with values from previous `2XX` responses, such as the language codes returned by `GET /languages` for a field named `language` (up to 12 values per field). <br/> *2.* **Natural text**: replaces up to 2 free-text fields, such as `text`, `description` or `comment`, with sentences containing dates, prices, links and several languages. <br/> *3.* **Related numbers**: changes up to 4 numeric fields together, using small values such as equal, increasing, zero or negative numbers. <br/> All values respect the type and the limits declared by the contract. |
| **Conditions when this fuzzer will be skipped** | When the request has no matching known values, no free-text fields, and fewer than 2 numeric fields. Fields with an `enum` or `const`, discriminators, and fields not declared by the contract are not replaced. |
| **HTTP methods that will be skipped** | `DELETE`, because known values include IDs of existing resources |
| **Reporting** | Reports `error` if a request fails with `5XX`. Other results follow normal CATS reporting. |

See [Runtime Resource Reuse](/docs/advanced-topics/runtime-resource-reuse#known-values-from-responses) for how CATS learns these values.
