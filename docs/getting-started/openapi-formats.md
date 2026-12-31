---
sidebar_position: 8
description: Formats recognized by CATS generators
---

# OpenAPI Formats
CATS has custom generators for the most common OpenAPI formats like `date-time`, `email`, `binary` and extends it with a lot more others so that it can generate
data as meaningful as possible. Below you can find the mapping between the values you can use in the `format` field and what CATS will generate.
This will also be very helpful for the consumers of your API, not only for CATS. Additionally, CATS might infer the data format from the property name.
This is explicitly mentioned in the mapping table.

| OpenAPI format              | Property Name                                                              | What CATS generates                    |
|-----------------------------|----------------------------------------------------------------------------|----------------------------------------|
| `bcp47`                     | N/A                                                                        | `en-US`                                | 
| `byte` or `binary`          | N/A                                                                        | base64 encoded string                  |
| `cardNumber`                | or name ends with`cardNumber`                                              | `4111111111111111`                     |
| `iso3166alpha2`             | N/A                                                                        | `US`                                   |
| `iso3166alpha3`             | N/A                                                                        | `USA`                                  |
| `iso-3166` or `countryCode` | or name ends with `countryCode`                                            | `USA`                                  |
| `iso-4217` or`currencyCode` | or name ends with `currencyCode`                                           | `USD`                                  |
| `date`                      | N/A                                                                        | `2022-10-25`                           |
| `date-time`                 | N/A                                                                        | `2011-12-03T10:15:30Z`                 |
| `duration`                  | N/A                                                                        | `P1DT30H4S`                            |
| `email`                     | or name ends with `email`or `emailAddress`                                 | `cool@cats.io`                         |
| `ean8` or `gtin8`           | N/A                                                                        | `40170725`                             |
| `gtin13` or `ean13`         | or `europeanArticleNumber`, `globalTradeItemNumber` or `globalTradeNumber` | `5710798389878`                        | 
| `hostname`                  | N/A                                                                        | `www.endava.com`                       | 
| `idn-email`                 | N/A                                                                        | `cööl.cats@cats.io`                    | 
| `idn-hostname`              | N/A                                                                        | `www.ëndava.com`                       | 
| `ip` or `ipv4`              | or name ends with `ip` or `ipAddress`                                      | `10.10.10.20`                          |
| `ipv6 `                     | or name ends with `ipv6`                                                   | `21DA:D3:0:2F3B:2AA:FF:FE28:9C5A`      |
| `iri`                       | N/A                                                                        | `http://ëxample.com/cats`              | 
| `iri-reference`             | N/A                                                                        | `/füzzing/`                            |
| `isbn` or `isbn10`          | or name equals `isbn` or `isbn10`                                          | `0439023481`                           |
| `isbn13`                    | or name equals `isbn13`                                                    | `9780439023481`                        |
| `json-pointer`              | N/A                                                                        | `/item/0/id`                           |
| `password`                  | N/A                                                                        | `catsISc00l?!useIt#`                   |
| `period`                    | N/A                                                                        | `P1DT30H4S`                            |
| `regex`                     | N/A                                                                        | `[a-z0-9]+`                            |
| `relative-json-pointer`     | N/A                                                                        | `1/id`                                 |
| `time`                      | N/A                                                                        | `10:15:30Z`                            |
| `timestamp`                 | or name ends with `timestamp`, `*At`, or `*_at`                            | `2021-07-21T10:22:01Z`                 |
| `uri` or `url`              | or name equals or ends with `url` or `uri`                                 | `http://example.com/cats`              |
| `uri-reference`             | N/A                                                                        | `/fuzzing/`                            |
| `uri-template`              | N/A                                                                        | `/fuzzing/{path}`                      |
| `uuid`                      | N/A                                                                        | `c58919de-3210-4549-87fa-c196324d0594` |
| `ulid`                      | N/A                                                                        | `01ARZ3NDEKTSV4RRFFQ69G5FAV`           |
| `base64url`                 | N/A                                                                        | URL-safe Base64 string                 |
| `char`                      | N/A                                                                        | Single character                       |
| `commonmark` or `markdown`  | N/A                                                                        | Markdown text                          |
| `html`                      | N/A                                                                        | Valid HTML snippet                     |
| `http-date`                 | N/A                                                                        | IMF-fixdate (RFC 9110)                 |
| `date-time-local` / `time-local` | N/A                                                                   | Local ISO-8601 date-time / time        |
| `decimal` or `decimal128`   | N/A                                                                        | Decimal string (e.g. `123.45`)         |
| `ipv6-cidr`                 | N/A                                                                        | `2001:db8::/32`                        |
| `jwt` or `jws`              | N/A                                                                        | Compact JWS/JWT token                  |
| `sha256`                    | N/A                                                                        | 64-char hex SHA-256 digest             |
| `arn` / `aws-arn`           | N/A                                                                        | AWS ARN                                |
| `doi` / `orcid`             | N/A                                                                        | Valid DOI / ORCID identifier           |
| `imei`                      | N/A                                                                        | Luhn-valid 15-digit IMEI               |
| `isin` / `lei` / `mcc`      | N/A                                                                        | Valid ISO 6166 / 17442 / 18245 code    |
| `aba` / `routingNumber`     | N/A                                                                        | Checksum-valid ABA routing number      |
| `iban` / `bic` / `swift` / `sortCode` / `accountNumber` | or matching property name                                      | Valid IBAN, BIC/SWIFT, sort code, or account number |
| `vat` / `vatNumber` / `gst` / `companyNumber` | or matching property name                                                | Valid VAT/GST or company registration number |
| `phone` / `phoneNumber` / `e164` | or name ends with `phone` or `phoneNumber`                                            | Valid phone number (E.164 / regional)  |
| `semver` / `version`        | or name matches `semver` / `semanticVersion`                               | `1.2.3`                                |
| `cron` / `cronExpression`   | or matching property name                                                  | `0 0 * * *`                            |
| `mac` / `macAddress`        | or matching property name                                                  | `00:1A:2B:3C:4D:5E`                    |
| `timeZone` / `unixtime`     | or matching property name                                                  | `Europe/Bucharest` / Unix epoch        |
| `userAgent` / `username` / `colorHex` | or matching property name                                                        | Browser UA, username, or `#1A2B3C`     |
| `airportCode` / `flightCode` / `iata` / `icao` / `licensePlate` | or matching property name                                      | Aviation & vehicle identifiers         |
| `mrn` / `passportNumber` / `dob` | or matching property name                                                             | Medical record, passport, or birth date |
| `firstName` / `lastName` / `fullName` / `city` / `state` / `postCode` / `companyName` | or matching property name                        | Realistic person, address, and company values |
| `sf-binary`, `sf-boolean`, `sf-string`, `sf-token` | N/A                                                         | RFC 8941 Structured Field values       |


:::info
Whenever you see a `camelCase` naming, CATS also checks for `snake_case` and `kebab-case`. For example, for `countryCode` CATS will also match properties ending in `country-code` and `country_code`. 
:::

In addition to `format` and property-name matching (over **100** built-in format generators, with active ISO 4217 currency codes and matching invalid-data generators for negative format fuzzing), CATS also:
- supports `x-extensible-enum` values when `enum` is not declared;
- intersects scalar `allOf` numeric bounds and regex patterns, and resolves inline string `oneOf`/`anyOf` choices;
- normalizes paired numeric properties (such as `min*`/`max*` or `start*`/`end*`) so generated lower bounds do not exceed upper bounds; and
- verifies that values produced by a format generator also satisfy any `pattern` regex declared on the same schema, falling back to pattern-driven string generation when they conflict.

CATS generators are continuously evolving so this page might not have listed all. You can see all formats supported by CATS by running `cats list --formats`.

## Numeric limits

CATS respects `minimum`, `maximum` and `multipleOf`, and both forms of exclusive limits: `exclusiveMinimum: true` from OpenAPI 3.0 and `exclusiveMinimum: 0` from OpenAPI 3.1. When a schema declares an inclusive and an exclusive limit together, the stricter one is used.

## Patterns

Patterns can also be written as JavaScript literals, such as `/^[a-z]+$/i`. CATS removes the delimiters and applies the flags.

## YAML values which look like other types

YAML can read words such as `OFF` or `no` as booleans, and `12:30` as a number. CATS keeps the declared text for:

- `enum` and `default` values, and property examples of string schemas
- names of parameters, headers, components and discriminator mappings
- names inside `example` and `examples` objects, and values which their schema declares as text, such as `country: NO`

Values are not changed when the schema also accepts a boolean or a number, or when it is in another file than the example. Quote them in these cases: `mode: "OFF"`.
