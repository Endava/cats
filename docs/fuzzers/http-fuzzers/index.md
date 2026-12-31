# HTTP Fuzzers

See `cats list --fuzzers` for the full list in your installed version.

- `AlternateMediaTypes` - send valid and malformed requests using the other request formats declared by an operation (such as XML or YAML next to JSON), and request its other response formats
- `AnonymousAccessWhereDenied` - second-phase access-policy oracle (WFC 307) checking that removing credentials never grants `2XX` access to an endpoint that denied proven-valid credentials with `401`/`403`
- `AuthenticatedRejectedAsAnonymous` - second-phase access-policy oracle (WFC 305) checking that proven-valid credentials are not answered with `401 Unauthorized` instead of `403 Forbidden`
- `BypassAuthentication` - remove all configured authentication headers, `--basicAuth`, and WFC query-param auth and check access control
- `CheckDeletedResourcesNotAvailable` - verify resources are unavailable after successful deletes
- `CheckReadsStillWork` - repeat GET requests that succeeded before fuzzing, after all fuzzers finished for a path, to detect fuzzed writes that break reads
- `ConditionalEtag` - test `If-None-Match` on GET and stale `If-Match` on PUT/PATCH with previously observed ETags
- `CreatedResourceLocation` - retrieve a newly created resource from a same-origin `Location` pointing to a documented GET
- `CrossParentResourceIsolation` - probe a known child resource under another observed parent, reporting only confirmed identity exposure as a warning
- `CustomHttpMethods` - send hypothetical methods not expected for REST APIs
- `DummyRequest` - send a dummy JSON request
- `EmptyBody` - send an empty-string body
- `EmptyJsonArrayBody` - send an empty JSON array body
- `EmptyJsonBody` - send an empty JSON object body
- `ErrorGuidedInputRepair` - repair failing operations during the coverage wave using error-body feedback, unconstrained-string domain projection, and optional-field partitioning to unlock `2XX` baselines
- `HappyPath` - send a request with all fields and headers populated
- `HeadGetParityAndAuthBypass` - probe documented `GET` endpoints with authenticated and unauthenticated `HEAD` to detect verb-based auth bypasses, non-empty `HEAD` bodies, crashes, and `Content-Type` divergence
- `HttpMethodOverrideTunneling` - send `POST` (and documented `GET`/`HEAD` when mutating verbs exist) requests with HTTP method-override headers to detect verb tunneling
- `HttpMethods` - send undocumented HTTP methods
- `IdempotencyKeyConflict` - replays the same Idempotency-Key header with a modified request payload to verify the server rejects conflicting replays with 4XX
- `InsecureDirectObjectReferences` - detect heuristic IDOR signals by replacing ID fields and verifying alternative IDs in successful responses
- `InsertRandomValuesInBody` - insert invalid data into a valid request body
- `MalformedJson` - send malformed JSON
- `MultipartDuplicateParts` - send `multipart/form-data` requests with each part duplicated, one part at a time
- `MultipartEmptyFile` - send `multipart/form-data` requests with each binary file part empty
- `MultipartHostileFileNames` - send `multipart/form-data` requests with hostile file names such as path traversal, absolute paths, control characters, very long names and double extensions
- `MultipartMalformedBoundary` - send `multipart/form-data` requests with a mismatched, unterminated or malformed boundary
- `MultipartMissingPartHeaders` - send `multipart/form-data` requests where a part has no `Content-Disposition` header or no name
- `MultipartOversizedFile` - send `multipart/form-data` requests with each binary file part above a configurable size
- `NonRestHttpMethods` - send WebDAV methods not expected for REST APIs
- `NullBody` - send a null body
- `NullUnicodeBody` - send a `\\u0000` body
- `NullUnicodeSymbolBody` - send a Unicode null-symbol body
- `PaginationLimitHonored` - sends `limit=1` (or `size=1` / `pageSize=1` / `per_page=1`) on GET collection endpoints and warns if the returned array contains more than 1 item
- `PatchOmittedFieldsClobber` - send a partial PATCH omitting a populated optional field on an owned resource and warn if the omitted field is wiped on a subsequent GET
- `PathNormalizationAclBypass` - probe protected endpoints (`401`/`403` on canonical path) with raw non-normalized path variants (`/../`, `/%2e%2e/`, `/..;/`, `//`, trailing/encoded slash) to detect router/gateway ACL bypasses
- `PutIdempotency` - repeat a successful PUT twice on a resource created in the current run and compare resulting GET state
- `RandomDummyInvalidJsonBody` - send dummy invalid JSON
- `RandomNegativeDecimalBody` - send a random negative decimal body
- `RandomNegativeIntegerBody` - send a random negative integer body
- `RandomPositiveDecimalBody` - send a random positive decimal body
- `RandomPositiveIntegerBody` - send a random positive integer body
- `RandomResources` - send random resource identifiers in path variables
- `RandomStringBody` - send a random string body
- `RandomUnicodeBody` - send a random Unicode string body
- `SemanticValidValues` - send realistic valid values: values known from previous responses, natural text, and related numbers
- `SensitiveDataExposure` - send a happy flow request and check that the response does not expose `writeOnly` fields or undeclared sensitive fields like passwords, secrets, or API keys
- `UpdateReadConsistency` - read back a created resource after a successful update and warn on differences in comparable writable fields
- `ZeroDecimalBody` - send a decimal zero body
- `ZeroIntegerBody` - send an integer zero body
- `CombinatorialBoundaryAndHeaderHavoc` - checks robustness when request headers and multiple body fields vary together.
- `JsonNestingDepth` - checks JSON parser behavior with bounded complete and incomplete nested bodies on JSON request operations.
- `FilterParameterHonored` - checks whether a GET collection honors a declared exact-match filter.
- `MisleadingCreatePut` - checks the status of a PUT on a resource created during the run and confirmed to exist via GET.
- `OptionsAllowConformance` - checks the Allow header from one OPTIONS request per contract path.
- `PartialUpdatePut` - checks replacement semantics for PUT on a resource created during the run.
- `RejectedUpdateSideEffects` - checks whether a rejected PUT or PATCH changed an owned resource.
- `ResourceExistenceLeakage` - second-phase access-policy oracle (WFC 304) checking that `GET` item endpoints do not leak resource existence via `403` vs. `404` under the same identity.

Run only these fuzzers with `--checkHttp`.

```mdx-code-block
import DocCardList from '@theme/DocCardList';

<DocCardList />
```
