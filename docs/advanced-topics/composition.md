---
sidebar_position: 4
description: How CATS deals with `oneOf`, `anyOf` and `allOf`
---

# Schema Composition
CATS supports schema composition with `oneOf`, `allOf` and `anyOf`. CATS will consider all possible combinations when creating the fuzzed payloads.

## Discriminators

For schemas with a `discriminator`, CATS creates a payload for each mapped subtype. This includes nested subtypes, aliases (several mapping names for the same schema), and mappings declared on a parent schema which is extended using `allOf`.

Use `--oneOfSelection` to test only some of them, and `--limitXxxOfCombinations` to limit the number of combinations.

## Combined constraints

A generated payload respects all the parts of a composed schema:

- properties, `required` fields and `additionalProperties` declared next to `oneOf`, `anyOf` or `allOf` apply to each alternative
- when several `allOf` parts limit the same field, the value respects all of them, including `enum`, `pattern`, `multipleOf`, and inclusive or exclusive limits
- in OpenAPI 3.1, keywords declared next to a `$ref` are combined with the referenced schema
- `minProperties`, `maxProperties` and `uniqueItems` are respected for nested objects and arrays

When an optional string matches several `oneOf` alternatives regardless of its value, no value is valid, so CATS leaves it out. A required one is sent with a value which fits one of the alternatives.

## Examples

Examples from the contract are used for generated requests only when they match their schema. For the other ones, CATS generates a value instead. `ExamplesFieldsFuzzer` still sends all the declared request examples, and `cats lint` reports the invalid ones using `SchemaValueConformanceLinter`.

## Recursive schemas

`--selfReferenceDepth` limits how deep recursive schemas are generated. When a required object is at this limit, CATS sends it as an empty object (`{}`) instead of leaving it out.
