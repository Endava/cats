--- 
hide_table_of_contents: true
---

# Abugidas In Strings

This fuzzer adapts its expected HTTP status dynamically based on `--sanitizationStrategy` (`SANITIZE_AND_VALIDATE` by default, or `VALIDATE_AND_SANITIZE`).

:::info Unified in CATS 16.0.0
In CATS 16.0.0, `AbugidasInStringFieldsSanitizeValidateFuzzer` and `AbugidasInStringFieldsValidateSanitizeFuzzer` were collapsed into the single canonical fuzzer **`AbugidasInStringFieldsFuzzer`**. Update any `--fuzzers`, `--skipFuzzers`, custom `profiles:`, or `fuzzersConfig:` entries that used the removed 15.x names.
:::

| Item | Description |
|:-----|:------------|
| **Full Fuzzer Name** | `AbugidasInStringFieldsFuzzer` |
| **Log Key** | **AISF** |
| **Description** | This fuzzer inserts [abugida](https://en.wikipedia.org/wiki/Abugida) characters (జ్ఞ‌ా and স্র‌ু) in valid values. The expectation is that APIs will sanitize the `\u200c` character and leave only the `జ్ఞ` and `ా`. When `--sanitizationStrategy=VALIDATE_AND_SANITIZE` is configured, the API is expected to validate before sanitizing/trimming and reject the request with `4XX`. |
| **Enabled by default?** | Yes |
| **Target field types** | OpenAPI type `string` |
| **Expected result when fuzzed field is required** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed field is optional** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed value is not matching field pattern** | `4XX` |
| **Fuzzing logic** | Iteratively **inserts** abugigas characters in `string` fields |
| **Conditions when this fuzzer will be skipped** | When field is not of type `string` OR field is an `enum` OR field is a `discriminator` OR field is `reference data` |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` if: *1.* response code is `404`; *2.* response code is documented, but not expected; *3.* any unexpected exception. <br/><br/> Reports `warn` if: *1.* response code is expected and documented, but not matches response schema; *2.* response code is expected, but not documented; *3.* response code is `501`. <br/><br/> Reports `success` if: *1.* response code is expected, documented and matches response schema. |
