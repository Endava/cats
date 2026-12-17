---
sidebar_position: 13
description: Running CATS behind a proxy
---

# Running Behind Proxy

Starting in CATS 16.0.0, CATS automatically honors standard HTTP proxy environment variables and the JVM default `ProxySelector` whenever `--proxyHost` is not set.

## Automatic proxy discovery (default)

When `--proxyHost` is unset, CATS resolves proxies in this order:

1. **Environment variables** (lowercase takes precedence over uppercase, matching `curl` and standard HTTP CLIs):
   - `http_proxy` / `HTTP_PROXY` for `http://` targets
   - `https_proxy` / `HTTPS_PROXY` for `https://` targets
   - `all_proxy` / `ALL_PROXY` as a fallback for any scheme
   - Supports `http://`, `https://`, and `socks5://` / `socks://` proxy URLs, including embedded credentials (`http://user:pass@proxy:8080`)
2. **`no_proxy` / `NO_PROXY` exclusions**:
   - Comma-separated hostnames, domain suffixes (`example.com` or `.example.com`), wildcards (`*`), explicit ports (`localhost:8080`), IPv6 literals (`[::1]`), and IPv4/IPv6 CIDR blocks (`10.0.0.0/8`, `127.0.0.0/8`)
3. **JVM `ProxySelector.getDefault()`**:
   - Falls back to JVM system properties (`-Dhttp.proxyHost`, `-Dhttps.proxyHost`, `-Dhttp.nonProxyHosts`) or OS proxy settings when no proxy environment variable matches

## Explicit proxy override (`--proxyHost`, `--proxyPort`)

Pass `--proxyHost` and `--proxyPort` to direct traffic through a specific proxy, overriding environment variables and JVM defaults:

```shell
cats --contract=YAML_FILE --server=SERVER_URL --proxyHost=localhost --proxyPort=8080
```

## Bypassing all proxies (`--noProxy`)

To bypass all environment variables, JVM proxy settings, and `--proxyHost` (for example in CI runners that export `HTTP_PROXY` globally while testing a local or internal target), pass `--noProxy`:

```shell
cats --contract=YAML_FILE --server=http://localhost:8080 --noProxy
```

You can also set `NO_PROXY=*` (or `NO_PROXY=localhost,127.0.0.1`) in the environment.