---
hide_table_of_contents: true
---

# Zero-Width Characters in Field Values


Zero-width characters (such as `\u200B`, `\u200C`, `\u200D`, `\uFEFF`) are invisible Unicode characters that can be abused to bypass validation, filtering, deduplication, authorization checks, or create visually deceptive values while remaining byte-wise different.

This fuzzer adapts its expected HTTP status dynamically based on `--sanitizationStrategy` (`SANITIZE_AND_VALIDATE` by default, or `VALIDATE_AND_SANITIZE`).

:::info Unified in CATS 16.0.0
In CATS 16.0.0, `ZeroWidthCharsInValuesFieldsSanitizeValidateFuzzer` and `ZeroWidthCharsInValuesFieldsValidateSanitizeFuzzer` were collapsed into the single canonical fuzzer **`ZeroWidthCharsInValuesFieldsFuzzer`**. Update any `--fuzzers`, `--skipFuzzers`, custom `profiles:`, or `fuzzersConfig:` entries that used the removed 15.x names.
:::

| Item | Description |
|:-----|:------------|
| **Full Fuzzer Name** | `ZeroWidthCharsInValuesFieldsFuzzer` |
| **Log Key** | **ZWCIV** |
| **Description** | This fuzzer inserts **zero-width Unicode characters** (e.g. `\u200B`, `\u200C`, `\u200D`, `\uFEFF`) into otherwise valid field values. With **sanitize-then-validate** semantics, the expectation is that APIs **sanitize away zero-width characters first**, leaving a valid value that then passes validation. When `--sanitizationStrategy=VALIDATE_AND_SANITIZE` is configured, the API is expected to validate before sanitizing/trimming and reject the request with `4XX`. |
| **Enabled by default?** | Yes |
| **Target field types** | All fields (primarily effective on `string` fields) |
| **Expected result when fuzzed field is required** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed field is optional** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed value is not matching field pattern** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Fuzzing logic** | Iteratively **inserts** zero-width characters at various positions inside field values using insertion-based fuzzing strategies. The inserted characters are invisible but change the underlying Unicode sequence. |
| **Conditions when this fuzzer will be skipped** | When the field is a **discriminator** (zero-width characters are not meaningful for discriminator logic). |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` if: *1.* response code is `404`; *2.* response code is documented but not expected; *3.* any unexpected exception. <br/><br/> Reports `warn` if: *1.* response code is expected and documented but does not match response schema; *2.* response code is expected but not documented; *3.* response code is `501`. <br/><br/> Reports `success` if: *1.* response code is expected, documented, and matches response schema. |
