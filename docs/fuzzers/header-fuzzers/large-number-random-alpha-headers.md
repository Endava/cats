--- 
hide_table_of_contents: true
---

# Large Number of Random Alphanumeric Headers

| Item                                               | Description                                                                                                                                                                         |
|:---------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Full Fuzzer Name**                               | LargeNumberOfRandomAlphanumericHeadersFuzzer                                                                                                                                        |
| **Log Key**                                        | **LNORAH**                                                                                                                                                                          |
| **Description**                                    | Adds `1000` extra random alphanumeric headers to the request by default (controlled by `--randomHeadersNumber`, or `10000` with `--extremePayloads`). Header values are random alphanumeric strings. |
| **Enabled by default?**                            | Yes                                                                                                                                                                                 |
| **Target header types**                            | N/A                                                                                                                                                                                 |
| **Expected result when fuzzed header is required** | `2XX` or `4XX`                                                                                                                                                                      |
| **Expected result when fuzzed header is optional** | `2XX` or `4XX`                                                                                                                                                                      |
| **Fuzzing logic**                                  | Add `--randomHeadersNumber` extra random alphanumeric headers (default `1000`, or `10000` with `--extremePayloads`) to every request path and HTTP method. |
| **Conditions when this fuzzer will be skipped**    | None                                                                                                                                                                                |
| **HTTP methods that will be skipped**              | None                                                                                                                                                                                |
| **Reporting**                                      | Reports `error` if: *1.* response code is other than `4XX` or `2XX`; <br/><br/> Reports `success` if: *1.* response code is `4XX` or `2XX`.                                         | 
