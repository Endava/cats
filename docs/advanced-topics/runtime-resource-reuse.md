---
sidebar_position: 8
description: Reuse identifiers learned from successful responses in later requests
---

# Runtime Resource Reuse

Starting with CATS 14.1.0, CATS keeps a run-local pool of resources observed in
successful API responses and uses their identifiers and baselines to make later
requests more likely to address real resources. This behavior is enabled by
default (`--reuseSuccessfulResources`) and does not require manual configuration.

## How CATS learns and reuses values

CATS learns resources and baselines from `2XX` responses returned by:

- `POST`, `PUT`, and `PATCH` requests (including `2XX` JSON response bodies, nested objects/arrays, wrapper envelopes, and primitive identifier arrays);
- collection and item `GET` requests, including arrays nested in a response object; and
- the response `Location` and `ETag` headers.

CATS reuses matching identifiers in path parameters, query parameters, request
headers, and identifier-like request-body fields (for both JSON and
`application/x-www-form-urlencoded` requests). It matches common names such as
`id`, `uuid`, `guid`, `token`, `petId`, `pet_id`, qualified nested identifiers,
and semantically similar resource names, validates candidate pool values against
the target field's OpenAPI schema primitive type, `pattern`, `minLength`/`maxLength`,
`minimum`/`maximum`, `multipleOf`, and `format` constraints before injecting them, and cross-binds hierarchical path
parameters between leaf and parent paths. It also records successful request
baselines (`2XX`) so later mutations start from a proven valid request shape, and
passively learns `406 Not Acceptable` wildcard `Accept: */*` fallbacks when a
server rejects the negotiated media type.
A successful `DELETE` (or a transition to an inactive/terminal lifecycle status
such as `CANCELLED`, `CLOSED`, `ARCHIVED`, or `DELETED`) invalidates the
matching resource identifier so that it is not reused later, and CATS can
automatically replay a recorded `POST` producer on demand when a downstream step
needs a fresh identifier.

Explicit user data always takes precedence. Values supplied through `--refData`,
`--urlParams`, or `--queryParams` are not overwritten, and CATS preserves the
intent of fields deliberately changed by a fuzzer. Runtime reuse only lasts for
the current run; the pool is cleared before a new run starts.

When the API returns the real status in the response body, configure
[Response Status Mapping](./response-status-mapping.md), so CATS does not learn
values from failed requests.

## Known values from responses

In addition to identifiers, CATS remembers short values from `2XX` JSON responses,
such as language codes, categories or statuses. They are matched to request fields
by name: codes returned by `GET /languages` can be used for a field named
`language` or `targetLanguage`. Booleans, texts longer than 64 characters, and
fields with sensitive names, such as passwords and tokens, are not remembered.

These values are only used by
[`SemanticValidValuesFuzzer`](../fuzzers/http-fuzzers/semantic-valid-values.md) and
by continuous fuzzing, when they respect the schema of the field.

## Producer-first ordering and breadth-first execution waves

When `--reuseSuccessfulResources` is enabled and no `pathsRunOrder:` is
configured in [`cats.yml`](../getting-started/project-config.md), CATS automatically orders root collection `POST` producer paths before
paths whose parameters or request bodies reference those identifiers. You can
inspect this computed execution order with:

```shell
cats list --paths -c contract.yml --executionOrder
```

To maximize coverage and resource availability across the run, CATS executes
fuzzers in breadth-first waves across all selected paths:

1. **Collection `GET` preseeding (enabled by default)**: Unless `--no-preseedCollectionGets` is supplied, CATS calls up to `--maxPreseedCollectionGets` (default `20`) unparameterized collection `GET` operations without required query parameters before normal fuzzing to capture existing resource IDs.
2. **Seed wave (`1/4 Seed`)**: Runs `HappyPath` across all paths (`POST` and `GET` before `PUT`, `PATCH`, `HEAD`, and `OPTIONS`) and defers `OnlyRequiredFields` for already-seeded operations until the end of Wave 1 so runtime resources and baselines are populated across the entire contract as quickly as possible before negative mutations run. `HappyPath` `DELETE` requests and session/server-disrupting operations (such as logout, password-change, token-revocation, or admin maintenance-toggle writes) are postponed until the end of the run so created resources and active sessions stay intact.
3. **Coverage wave (`2/4 Coverage`)**: Runs the fuzzers from the `coverage` profile across all paths, including `SemanticValidValues` to send values known from previous responses, and `ErrorGuidedInputRepair` to repair unresolved operations using error-body feedback, unconstrained-string domain projection, and ddmin-style optional-field partitioning. If new resources are discovered during the coverage wave, CATS automatically retries `HappyPath` on safe seed operations that had not yet succeeded.
4. **Crash wave (`3/4 Crash`)**: Runs the fuzzers from the `crash` profile across all paths.
5. **Full wave & second-phase checks (`4/4 Full`)**: Runs the remaining first-phase fuzzers and second-phase stateful HTTP checks (`CheckReadsStillWork`, `CreatedResourceLocation`, `UpdateReadConsistency`, `PatchOmittedFieldsClobber`, `ConditionalEtag`, `PutIdempotency`, `PartialUpdatePut`, `MisleadingCreatePut`, `RejectedUpdateSideEffects`, `FilterParameterHonored`, `CrossParentResourceIsolation`, `ResourceExistenceLeakage`, `AuthenticatedRejectedAsAnonymous`, `AnonymousAccessWhereDenied`, and `CheckDeletedResourcesNotAvailable`). Throughout the run, CATS passively learns volatile response fields (timestamps, nonces, monotonic counters) so stateful comparison oracles ignore non-deterministic fields automatically.
6. **Optional Wave 5 (`--inferUndocumentedPaths`)**: When opted in (bounded by `--maxInferredPaths`, default `25`), CATS infers undocumented partial/ancestor and previous-version (`v(N-1)`) paths from the contract, filters soft-404/SPA catch-alls with sibling canaries backed by `RuntimeResourcePool`, reports live shadow endpoints (WFC `310`), and runs targeted high-confidence security and HTTP fuzzers on confirmed hits.
7. **Deferred `HappyPath` `DELETE` and disruptive operations**: Runs postponed `HappyPath` `DELETE` requests in reverse path order (child resources before parent resources), followed by `CheckDeletedResourcesNotAvailable` and any deferred session/server-disrupting operations.
8. **Time-bounded random continuation**: When `--stopAfterTimeInSec` is combined with `--fillTimeBudget` (`--withRandom`) or `-f RandomFuzzer` and time remains after all deterministic waves finish, CATS continues with `RandomFuzzer` rounds until the time budget expires. Operations without a `2XX` or a `5XX` response get more requests.

## Diagnostics and reporting

When CATS applies a learned value, the individual test report records the source
request and response location, the target request field, and the reused value.
The summary report also shows whether runtime resource reuse was enabled and
lists any passively learned `volatileFields`.

When running with `-v` (or `-vv`/`-vvv`), CATS prints an end-of-run summary of any
documented operations that never succeeded with unmodified requests because of
unresolved identifier parameters, along with a suggested `--refData` YAML
snippet.

To disable runtime resource reuse for a run, use:

```shell
cats -c contract.yml -s http://localhost:8080 --no-reuseSuccessfulResources
```

The `FunctionalFlowFuzzer` supports explicit step-to-step correlation through its
[`save` variables and `$steps` references](../fuzzers/special-fuzzers/functional-fuzzer#saving-variables-save-and-cross-step-references-steps-prev).
Use those when a functional flow needs to pass specific response values to a
later request.
