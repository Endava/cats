--- 
hide_table_of_contents: true
---

# Within Single Code Point Emojis

This fuzzer adapts its expected HTTP status dynamically based on `--sanitizationStrategy` (`SANITIZE_AND_VALIDATE` by default, or `VALIDATE_AND_SANITIZE`).

:::info Unified in CATS 16.0.0
In CATS 16.0.0, `WithinSingleCodePointEmojisInStringFieldsTrimValidateFuzzer` and `WithinSingleCodePointEmojisInStringFieldsValidateTrimFuzzer` were collapsed into the single canonical fuzzer **`WithinSingleCodePointEmojisInStringFieldsFuzzer`**. Update any `--fuzzers`, `--skipFuzzers`, custom `profiles:`, or `fuzzersConfig:` entries that used the removed 15.x names.
:::

| Item | Description |
|:-----|:------------|
| **Full Fuzzer Name** | `WithinSingleCodePointEmojisInStringFieldsFuzzer` |
| **Log Key** | **WSCPEIF** |
| **Description** | This fuzzer inserts single-codepoint emojis within fields. The expectation is that APIs will sanitize the input values, thus removing emojis and handle the request as a happy path. When `--sanitizationStrategy=VALIDATE_AND_SANITIZE` is configured, the API is expected to validate before sanitizing/trimming and reject the request with `4XX`. |
| **Enabled by default?** | No. You need to supply `--includeEmojis` argument |
| **Target field types** | All |
| **Expected result when fuzzed field is required** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed field is optional** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed value is not matching field pattern** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Fuzzing logic** | Iteratively **inserts** single-codepoint emojis: 👾 within fields |
| **Conditions when this fuzzer will be skipped** | When field is a `discriminator` |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` if: *1.* response code is `404`; *2.* response code is documented, but not expected; *3.* any unexpected exception. <br/><br/> Reports `warn` if: *1.* response code is expected and documented, but not matches response schema; *2.* response code is expected, but not documented; *3.* response code is `501`. <br/><br/> Reports `success` if: *1.* response code is expected, documented and matches response schema. |
