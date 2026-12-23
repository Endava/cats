---
name: cats
description: "End-to-end REST API testing, contract analysis, functional workflow authoring, fuzzing, and bug triage using the CATS CLI. Invoke when the user asks to test an API end-to-end, audit an OpenAPI spec and fuzz its live server, or orchestrate a full CATS testing pipeline."
argument-hint: "[-c <openapi.yml>] [-s <server-url>]"
allowed-tools:
  - read
  - edit
  - grep
  - glob
  - exec
triggers:
  - user
  - model
---

# CATS — End-to-End REST API Testing Orchestrator

Use this orchestrator skill to run a complete, closed-loop API quality and security workflow with CATS. For focused tasks, delegate to or follow the specialized CATS skills:

1. **`/cats-analyze-api`** — Validate the OpenAPI contract, compute the 0–100 Fuzzability Score & Producer $\rightarrow$ Consumer dependency chains, and run the built-in contract & portfolio linters (`cats validate`, `cats analyze`, `cats stats`, `cats lint`).
2. **`/cats-write-lint-rules`** — Author and verify custom declarative OpenAPI lint rulesets (`--rules` / `--rulesOnly`) for single contracts and multi-contract service portfolios.
3. **`/cats-fuzz-api`** — Run a pre-flight smoke probe (`cats smoke`), configure auth/headers, and execute stateful negative, boundary, and security fuzzing (`cats`, `cats random`, `cats template`, `cats run security.yml`).
4. **`/cats-triage-results`** — Triage the problems of `cats-report` per operation, walk the per-occurrence decision tree, mine `refData.yml` / `correlations.yml`, replay reproducers, verify fixes live (`cats triage --verify`), and compare baselines (`cats compare`).
5. **`/cats-write-tests`** — Generate schema-valid payloads (`cats generate`), write stateful multi-step functional flows (`cats run flows.yml`), cross-field correlation rules (`correlations:`), and reference data (`refData.yml`).

---

## Standard End-to-End Agent Workflow

### Phase 1: Discover Contract & Inspect Fuzzability (Offline)
*(Exit codes across CATS: `0` pass, `1` findings/quality-gate/regression failure, `2` usage/input error, `3` runtime/I/O error (including an unreachable server in `cats smoke`), `130` cancelled by Ctrl+C or SIGTERM, with partial reports written. Progress/logs go to `stderr`; `-j`/`--json` emits pure JSON to `stdout` on all commands including root `cats`, `lint`, `run`, `random`, `template`, and `smoke`; `-q`/`--quiet` suppresses console progress; `-v`/`-vv`/`-vvv` increases console verbosity from full config + per-path summary to per-test log to full debug trace.)*
1. Locate the OpenAPI/Swagger specification in the workspace (`*.yaml`, `*.yml`, `*.json`).
2. Validate and analyze the contract using JSON output (`-j`):
   ```bash
   cats validate -c <spec> -j
   cats analyze -c <spec> -j
   cats lint -c <spec> -j
   ```
3. Review `fuzzabilityScore`, `orphanPathParameters` (path variables without a `POST` producer), `producerConsumerChains`, and `recommendations`.

### Phase 2: Pre-Flight Smoke Probe Against the Live Server
Never launch a full fuzzing run before verifying reachability, authentication, and seed requirements:
```bash
cats smoke -c <spec> -s <server_url> -j
```
- **`UNREACHABLE_SERVER`** / **`NO_OPERATIONS_EXECUTED`**: Start the target service, fix `-s <server_url>`, or check path/method filters.
- **`AUTH_FAILURE_ALL_ENDPOINTS`**: Configure credentials and re-run `cats smoke`. `$$VAR` placeholders resolve both standalone and embedded (`"Bearer $$API_TOKEN"`), and must be single-quoted in the shell: `export API_TOKEN='eyJ...'` then `-H 'Authorization=Bearer $$API_TOKEN'` (or `headers:` in `cats.yml`, `--headers headers.yml`, `--wfcAuth auth.yml [--wfcAuthName <entry> | --wfcAuthUsers <u1,u2|all>]`, `--basicAuth user:pass`).
- **`NEEDS_SEED_OR_AUTH_CONFIG`**: Run `cats init -c <spec>` to scaffold a unified `cats.yml` (with detected security `headers:`, unresolved path params in `refData:`, and `profile: ci`) plus `functionalTests.yml`. CATS auto-discovers `cats.yml` / `cats.yaml` from the contract directory or walking upward to `.git` (CLI flags always take precedence).
- **`READY`** only means at least one `2XX` and no `5XX`; still inspect `redirects3xx`, `notFound404`, and `validation4xx`. CATS does not follow redirects by default (use `--followRedirects` / `--maxRedirects <N>` for same-origin trailing-slash redirects, or fix auth/scheme for login and `http -> https` redirects).

### Phase 3: Stateful Fuzzing & Triage Loop

For an initial high-signal view, `-b` retains 5XX except 501 and high-severity security findings with explicit `CONFIRMED` confidence. `FIRM`, `TENTATIVE` and unassessed findings are suppressed, even with an ordinary error verdict or `--strict`. Keyword matches alone cannot promote a security finding. Confirmation remains heuristic; inspect the evidence. `-k` drops suppressed results and ordinary successes. Run without `-b` for all findings. This changes error counts/CI gates; use `-i 2xx,4xx,501` without `-b` for the former code filter. Explicit `-i` still applies with `-b`; exceptional-response, response-time and server-error leak handling remain. Keep the unfiltered run below for reference-data triage. Blackbox uses CATS security types independently of WFC codes. Findings without a matching standard WFC category use tool-specific exports: SSTI `913 CATS_SSTI`, XXE `914 CATS_XXE`, and path traversal `915 CATS_PATH_TRAVERSAL`; their confidence requirement is unchanged.
1. Run fuzzing using the root `cats` command. Stateful resource reuse, breadth-first waves, and bounded collection-GET preseeding (`--preseedCollectionGets`, disable with `--no-preseedCollectionGets`) are **on by default**:
   ```bash
   cats -c <spec> -s <server_url> --profile ci -o cats-report
   ```
   Keep successful results for this configuration-mining workflow: `--srs` removes the `2XX` exchanges needed by `triage --exportRefData` and successful setup steps in `replay --stateful`; `--srw` additionally removes warnings. Ordinary triage still works on retained findings. `-b -k` also filters results, and filtered reports can leave comparison coverage unavailable.
2. Triage the report and auto-extract configuration fixes (`--exportContractPatch` emits an OpenAPI Overlay 1.0.0 document covering undocumented status codes, undocumented response `Content-Type`s, and optionally undeclared `2XX` response properties with `--includeResponseFields`):
   ```bash
   cats triage -r cats-report -c <spec> -j \
     --exportRefData refData.yml \
     --exportCorrelations correlations.yml \
     --exportContractPatch contract-overlay.yml \
     --exportReproducers reproducers.sh
   ```
   *(Apply OpenAPI Overlay 1.0/1.1 files directly back on any contract-loading command via `--overlay contract-overlay.yml [--strictOverlay]` or `overlay: [...]` in `cats.yml`. For fast PR CI runs, scope fuzzing to OpenAPI contract changes with `--changedSince git:main:openapi.yml [--failOnBreakingChanges]` — note `--changedSince` scopes to OpenAPI spec changes, so pair it with full nightly runs — and generate a PR-ready Markdown diff via `cats compare --baseline base-report --target pr-report --markdown [--markdownOut pr-comment.md]`. For CI/security tooling, pass `--reportFormat HTML_JS,JUNIT,SARIF,HAR` during fuzzing to also emit `junit.xml`, OASIS SARIF 2.1.0 `cats-report.sarif`, and HAR 1.2 `cats-report.har`, or export selected tests offline via `cats replay TestN --exportHar reproducer.har`.)*
3. Open `cats-report/index.html`: the **Problems** tab lists the distinct problems ranked (crashes first), each with its operations × mutated fields; **All tests** keeps the full table with a Problem column. Then walk the per-occurrence decision tree in `/cats-triage-results` to choose between a backend fix, `--refData`, `--correlations`, a contract fix, or a CLI flag. Never pass exported files back unreviewed: synthesized correlation rules carry placeholder values (typed from the contract when `-c` is passed) and heuristic `when:` triggers, and mined refData pins disable runtime resource reuse for those parameters.
4. For **`SERVER_CRASH_5XX`** occurrences (`SERVER_ERROR` problems): inspect the representative `Test*.json` and `curlReproducer`, fix the backend bug, and verify:
   ```bash
   export Authorization='Bearer eyJ...'   # reports mask headers as $$<HeaderNameAlphanumeric>
   cats triage -r cats-report --verify -s <server_url>
   ```
   `INCONCLUSIVE` means the replay proved nothing (missing masked variable, unreachable server, unrelated `401`/`403`, or stale-ID `404`); check `verificationNote` and confirm with `cats replay TestN --stateful`.
5. Re-run CATS with the reviewed `--refData refData.yml` and `--correlations correlations.yml`.

### Phase 4: Stateful Functional Flows
Author end-to-end business workflows in `flows.yml` (see `/cats-write-tests`) and execute them:
```bash
cats run -c <spec> -s <server_url> flows.yml
```
