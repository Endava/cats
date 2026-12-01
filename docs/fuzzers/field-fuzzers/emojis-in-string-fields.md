---
hide_table_of_contents: true
---

# Emojis In String Fields

This fuzzer adapts its expected HTTP status dynamically based on `--sanitizationStrategy` (`SANITIZE_AND_VALIDATE` by default, or `VALIDATE_AND_SANITIZE`).

:::info Unified in CATS 16.0.0
In CATS 16.0.0, `EmojisInStringFieldsSanitizeValidateFuzzer` and `EmojisInStringFieldsValidateSanitizeFuzzer` were collapsed into the single canonical fuzzer **`EmojisInStringFieldsFuzzer`**. Update any `--fuzzers`, `--skipFuzzers`, custom `profiles:`, or `fuzzersConfig:` entries that used the removed 15.x names.
:::

| Item | Description |
|:-----|:------------|
| **Full Fuzzer Name** | `EmojisInStringFieldsFuzzer` |
| **Log Key** | **EISFSV** |
| **Description** | Sends 4-byte supplementary plane and ZWJ sequence emojis in fields when `--sanitizationStrategy=SANITIZE_AND_VALIDATE` (default). When `--sanitizationStrategy=VALIDATE_AND_SANITIZE` is configured, the API is expected to validate before sanitizing/trimming and reject the request with `4XX`. |
| **Enabled by default?** | Yes |
| **Target field types** | String fields |
| **Expected result when fuzzed field is required** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed field is optional** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Expected result when fuzzed value is not matching field pattern** | `2XX` with `SANITIZE_AND_VALIDATE` (default); `4XX` with `VALIDATE_AND_SANITIZE` |
| **Fuzzing logic** | Inserts 4-byte supplementary plane emojis into field values while respecting length constraints. |
| **Conditions when this fuzzer will be skipped** | When field is a `discriminator`, an `enum`, or present in `--refData`. |
| **HTTP methods that will be skipped** | None |
| **Reporting** | Standard CATS reporting against the expected `2XX` response family. |
