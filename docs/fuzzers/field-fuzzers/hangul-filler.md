---
hide_table_of_contents: true
---

# Hangul Filler Characters in Field Values


Hangul filler characters (such as `\u3164`, `\uFFA0`, `\u115F`, `\u1160`) are Unicode characters that are **visually empty or near-empty**, but still occupy code points. They can be abused to bypass validation, trimming, uniqueness checks, or authorization logic by creating values that *look empty or unchanged* while being different at the byte/Unicode level.

This fuzzer adapts its expected HTTP status dynamically based on `--sanitizationStrategy` (`SANITIZE_AND_VALIDATE` by default, or `VALIDATE_AND_SANITIZE`).

:::info Unified in CATS 16.0.0
In CATS 16.0.0, `HangulFillerFieldsSanitizeValidateFuzzer` and `HangulFillerFieldsValidateSanitizeFuzzer` were collapsed into the single canonical fuzzer **`HangulFillerFieldsFuzzer`**. Update any `--fuzzers`, `--skipFuzzers`, custom `profiles:`, or `fuzzersConfig:` entries that used the removed 15.x names.
:::

| Item | Description |
|:-----|:------------|
| **Full Fuzzer Name** | `HangulFillerFieldsFuzzer` |
| **Log Key** | **HFF** |
| **Description** | This fuzzer inserts **Hangul filler Unicode characters** into otherwise valid field values. With **sanitize-then-validate** semantics, the expectation is that APIs **sanitize away Hangul filler characters first**, resulting in a clean value that then passes validation. When `--sanitizationStrategy=VALIDATE_AND_SANITIZE` is configured, the API is expected to validate before sanitizing/trimming and reject the request with `4XX`. |
| **Enabled by default?** | Yes |
| **Target field types** | All fields (primarily effective on `string` fields) |
| **Expected result when fuzzed field is required** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed field is optional** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed value is not matching field pattern** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Fuzzing logic** | Iteratively **inserts** Hangul filler characters (`\u3164`, `\uFFA0`, `\u115F`, `\u1160`) into field values using insertion-based fuzzing strategies. These characters are visually blank but alter the Unicode representation of the value. |
| **Conditions when this fuzzer will be skipped** | When the field is **not suitable for special-character fuzzing** (shared base logic), such as discriminator or unsupported field types. |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Reports `error` if: *1.* response code is `404`; *2.* response code is documented but not expected; *3.* any unexpected exception. <br/><br/> Reports `warn` if: *1.* response code is expected and documented but does not match response schema; *2.* response code is expected but not documented; *3.* response code is `501`. <br/><br/> Reports `success` if: *1.* response code is expected, documented, and matches response schema. |
