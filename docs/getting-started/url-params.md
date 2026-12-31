---
sidebar_position: 11
description: How to supply custom path parameters
---

# URL Parameters
There are cases when certain parts of the request URL are parameterized but have fixed values. For example a case like: `/{version}/pets`. `{version}` is supposed to have the same value for all requests.
You can replace such parameters using `--urlParams`, repeatable `-P` / `--urlParam`, or `urlParams:` in [`cats.yml`](./project-config.md).
With `--urlParams`, supply a `,` separated list of `name:value` or `name=value` pairs to replace the `name` parameters with their corresponding `value`:

```bash
cats -c openapi.yml -s http://localhost:8080 --urlParams="version:v1.0,tenantId:acme"
cats -c openapi.yml -s http://localhost:8080 -P version=v1.0 -P tenantId=acme
```

:::note
You can achieve similar per-path or global behaviour using `refData:` in `cats.yml` or `--refData` (using `all` for global scope). See [Path and query parameters](./reference-data-file.md#path-and-query-parameters) for parameters with the same name.
:::
