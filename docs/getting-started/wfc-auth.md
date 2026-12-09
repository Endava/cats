---
sidebar_position: 22
description: Use Web Fuzzing Commons authentication configurations with CATS
---

# Web Fuzzing Commons Authentication

CATS can load authentication configurations in the Web Fuzzing Commons format
with `--wfcAuth`:

- **Automatic rotation & access-policy oracles (default)**: When neither `--wfcAuthName` nor `--wfcAuthUsers` is passed, CATS starts with the first entry, rotates to subsequent entries per operation when unmutated baseline requests return HTTP `401` or `403` (locking in a working entry once `2XX` is observed), **and** automatically activates multi-identity access-policy oracles (`ResourceExistenceLeakage` WFC `304`, `AuthenticatedRejectedAsAnonymous` WFC `305`, `AnonymousAccessWhereDenied` WFC `307`) across all entries in the file.
- **Single identity (`--wfcAuthName <name>`)**: Restricts CATS to one named entry.
- **Explicit primary + secondary pinning (`--wfcAuthUsers <u1,u2|all>`)**: Disables per-operation fallback rotation so the first listed entry is strictly pinned as the **primary** for all fuzzing while the remaining entries act strictly as **secondaries** for cross-identity access-policy oracles (mutually exclusive with `--wfcAuthName`; also configurable under `options.wfcAuthUsers` in `cats.yml`).

```bash
# Single named entry
cats -c openapi.yml -s http://localhost:8080 \
  --wfcAuth=wfc-auth.yml --wfcAuthName=login-bearer

# Multi-identity pinning (alice = primary fuzzer user; bob = secondary access-policy user)
cats -c openapi.yml -s http://localhost:8080 \
  --wfcAuth=wfc-auth.yml --wfcAuthUsers=alice,bob
```

When WFC authentication is active, each recorded test case stores its `identity` in HTML test pages, `cats-summary-report.json`, SARIF property bags, HAR `_cats` metadata, and the TUI detail view.

A static authentication entry can provide fixed headers:

```yaml
auth:
  - name: static-api-key
    fixedHeaders:
      - name: X-API-Key
        value: change-me
```

For a login flow, define the endpoint and credentials, then extract the token
from the response and send it with later requests:

```yaml
auth:
  - name: login-bearer
    loginEndpointAuth: {}

authTemplate:
  loginEndpointAuth:
    endpoint: /login
    verb: POST
    contentType: application/json
    payloadUserPwd:
      usernameField: username
      username: cats
      passwordField: password
      password: secret
    token:
      extractFrom: body
      extractSelector: /accessToken
      sendIn: header
      sendName: Authorization
      sendTemplate: Bearer {token}
```

WFC authentication can provide headers, cookies, or query parameters. When a
login endpoint is configured with `expectCookies: true`, CATS captures
`Set-Cookie` headers directly from `3XX` login redirect responses without
following the redirect (while rejecting redirects whose `Location` indicates a
login error). WFC authentication is also available to `cats replay`, `cats run`,
and `cats random`.
