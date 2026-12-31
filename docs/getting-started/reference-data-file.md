---
sidebar_position: 9
description: Supplying context to CATS
---

# Reference Data File
Most of the time some fields need to contain relevant data in order for a request to succeed. CATS considers this type of data `reference data`. 
You can provide such values inline under `refData:` in [`cats.yml`](./project-config.md) or via a standalone YAML file using the `--refData` argument (with CLI `--refData` / `-R` overriding `cats.yml`).
The reference data file is a YAML file that specifies fixed values for different request paths. The file structure is as follows:

```yaml
path1:
  prop1: value1
  prop2: value2
path2:
  prop21: value21
```

:::note
Reference data values have priority over values supplied by the Fuzzers.
:::

Consider this request payload:

```json

{
    "address": {
        "phone": "123",
        "postCode": "408",
        "street": "cool street"    
    },
    "name": "Joe"
}

```

and the following reference data file:


```yaml
/path/0.1/auth:
    address.street: "My Street"
    name: "John"
```

This will result in any fuzzed request to the `/path/0.1/auth` endpoint being updated to contain the supplied fixed values:

```json

{
    "address": {
        "phone": "123",
        "postCode": "408",
        "street": "My Street"    
    },
    "name": "John"
}
```

:::info
Although reference data values takes precedence over fuzzed values, CATS will try to merge fuzzed values with the ref data values when possible. 
This means that even if fields will get replaced with their reference data value, they will still get properly fuzzed, thus letting CATS do its magic as expected.
:::

Use **dot notation** (`address.street`) for nested property paths (`#` notation such as `address#street` is also accepted for backward compatibility).

You can use environment (system) variables in a ref data file using: `$$VARIABLE_NAME`. Fields populated from `$$VARIABLE_NAME` are automatically masked in console logs and report files (keeping `$$VARIABLE_NAME` in requests for replay and replacing echoed secret values in responses with `[REDACTED]`, unless `--showSecrets` is passed).

:::caution
Notice double `$$` when supplying environment variables.
:::

## Adding keys to maps
Reference data can also add new keys to objects which accept any key, i.e. the ones declared with `additionalProperties`. Use the name of the map followed by the new key:

```yaml
/orders:
  labels.region: "EU"
  labels.priority: 5
  items[*].labels.source: "web"
```

The same works from the command line: `-R labels.region=EU`.

- Keys which the map does not allow are not added.
- Values are converted to the type declared by the map when possible. For a map of integers, `labels.priority: "5"` is sent as `5`.
- Use an index (`items[0]`) or `[*]` to add keys to the existing items of an array.
- The other keys of the map are kept.
- Supply the whole value when a missing parent needs several properties, or when an array has to be created.

## Setting additionalProperties
You can also supply all the entries of a map at once. As additional properties are maps i.e. they don't actually have a schema, CATS cannot generate valid values. If the elements within such a data structure are essential for a request,
you can supply them via the `--refData` file using the `additionalProperties` element:

```yaml
/path/0.1/auth:
    address.street: "My Street"
    name: "John"
    additionalProperties:
      topElement: metadata
      mapValues:
        test: "value1"
        anotherTest: "value2"
```

The `additionalProperties` element must contain the actual key-value pairs to be sent within the requests and also a `topElement` if needed (not mandatory). `topElement` will be the name of the map.

The above example will output the following json (considering also the above examples):

```json
{
    "address": {
        "phone": "123",
        "postCode": "408",
        "street": "My Street"    
    },
    "name": "John",
    "metadata": {
        "test": "value1",
        "anotherTest": "value2"
    }   
}
```

You can have multiple `additionalProperties` entries that can be suffixed. For example:

```yaml
/path/0.1/auth:
    address.street: "My Street"
    name: "John"
    additionalProperties_1:
      topElement: metadata
      mapValues:
        test: "value1"
        anotherTest: "value2"
    additionalProperties_2:
      topElement: genericData
      mapValues:
        myKey: "myData"
        anotherKey: "anotherData"
```

Which will output:

```json
{
    "address": {
        "phone": "123",
        "postCode": "408",
        "street": "My Street"    
    },
    "name": "John",
    "metadata": {
        "test": "value1",
        "anotherTest": "value2"
    },
    "genericData": {
        "myKey": "myData",
        "anotherKey": "anotherData"
    }
}
```



## Sending files in multipart requests
For operations with a `multipart/form-data` request body, properties declared as `type: string` and `format: binary` are sent as file parts. Use the `cats_file:<path>` reference to send the content of a real file:

```yaml
/documents/{documentId}/attachments:
  file: "cats_file:samples/contract.pdf"
  checksum: "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
```

- the path is relative to the directory CATS is run from (absolute paths also work)
- the file name sent in the part is the name of the file in the path (`contract.pdf` above), and the part `Content-Type` is detected from the file, falling back to `application/octet-stream`
- the file content is sent byte for byte; a missing file is an error
- a value that is not a `cats_file:` reference is sent as a file named `<property>.bin`: the default generated Base64 value is decoded, any other string is sent as its UTF-8 bytes

The same reference also works in `cats run` functional flows. See [Functional Flow Fuzzer](../fuzzers/special-fuzzers/functional-fuzzer.md#multipart-operations).

## Sending Reference Data for ALL Paths
You can also have the ability to send the same reference data for ALL paths (just like you do with the headers). You can achieve this by using `all` as a key in the `--refData` file:

```yaml
all:
  address.zip: 123
```
This will try to replace `address.zip` in **all** requests (if the field is present).

## Wildcard Paths and HTTP Method Scoping
In addition to exact contract paths and `all`, `--refData` (and `--headers`) keys support:
- **Wildcard path prefixes** ending with `*` (for example `"/customers*"`), which apply to all matching sub-paths.
- **HTTP method scoping** by prefixing the path or wildcard with the HTTP verb (for example `"POST /customers"` or `"PUT /customers*"`).
- **Dot notation** (`address.street`, preferred; `#`-notation `address#street` is also accepted) for nested properties, and dynamic expressions (`#(...)` shorthands and `$$ENV_VAR`).

Precedence order (most specific to least specific):
1. Exact `"METHOD /path"`
2. Exact `"/path"`
3. Wildcard `"METHOD /prefix*"`
4. Wildcard `"/prefix*"`
5. `all`

### Pinning & Value Replacement
Every key scope (`all`, `"/path*"`, `"/path"`, `"METHOD /path*"`, `"METHOD /path"`) and field notation (`.` or `#`) replaces values in outgoing requests and protects the pinned field from boundary fuzzers (`MinLengthExactValuesInStringFields`, `MaxLengthExactValuesInStringFields`, `AllFieldsAtMaxBoundary`, and numeric boundary fuzzers) as well as `RuntimeResourcePool` correlation on the matched scope. Standalone `#(...)` expressions preserve numeric and boolean JSON types automatically.

### Path and query parameters
Reference data also applies to path and query parameters. An optional query parameter with a pinned value is always sent, including for requests with a body.

When a path and a query parameter have the same name, prefix the name with its location to set them separately:

```yaml
"/orders/{id}/items":
  path.id: "7"
  query.id: "8"
```

- Without a prefix, `id` applies to the path parameter and to a field with the same name from the body.
- Prefixed entries take precedence over the ones without a prefix.
- Values pinned for path and query parameters are not added as extra fields to bodies which accept any field.

## Removing Fields (`omit` and `cats_remove_field`)
There are cases when some fields may not make sense together (for example, if you send `firstName` and `lastName`, you are not allowed to also send `name`).
You can instruct CATS to remove fields from the generated payload (and skip fuzzing them) using an `omit` list or the `"cats_remove_field"` sentinel value:

```yaml
all:
  omit:
    - "internalTrace"

"POST /customers":
  address.country: "DE"
  omit:
    - "name"
    - "address.legacyCode"
```

You can also set a field directly to `"cats_remove_field"`:

```yaml
all:
  name: "cats_remove_field"
```

## Reference Data Reserved Keywords
The following keywords are reserved in a reference data file: `all`, `omit`, `additionalProperties`, `topElement`, `mapValues` and `cats_remove_field`.
