package com.endava.cats.openapi.diff;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Produces canonical, cycle-safe structural fingerprints for OpenAPI {@link Schema} graphs, resolving
 * {@code #/components/schemas/*} references transitively.
 */
final class SchemaFingerprinter {

    private SchemaFingerprinter() {
    }

    static String fingerprint(OpenAPI api, Schema<?> schema, Set<String> referencedSchemas) {
        return fingerprint(api, schema, new HashSet<>(), referencedSchemas);
    }

    static String fingerprintComponentSchema(OpenAPI api, String schemaName) {
        Schema<?> schema = lookupComponentSchema(api, schemaName);
        if (schema == null) {
            return "missing";
        }
        Set<String> active = new HashSet<>();
        active.add(schemaName);
        return fingerprintBody(api, schema, active, new HashSet<>());
    }

    static Schema<?> resolveSchema(OpenAPI api, Schema<?> schema) {
        if (schema == null) {
            return null;
        }
        String refName = extractRefName(schema.get$ref());
        if (refName == null) {
            return schema;
        }
        Schema<?> resolved = lookupComponentSchema(api, refName);
        return resolved != null ? resolved : schema;
    }

    static String extractRefName(String ref) {
        if (ref == null || !ref.contains("/")) {
            return null;
        }
        return ref.substring(ref.lastIndexOf('/') + 1);
    }

    @SuppressWarnings("rawtypes")
    static Schema<?> lookupComponentSchema(OpenAPI api, String name) {
        if (api == null || name == null) {
            return null;
        }
        Components components = api.getComponents();
        Map<String, Schema> schemas = components != null ? components.getSchemas() : null;
        return schemas != null ? schemas.get(name) : null;
    }

    private static String fingerprint(OpenAPI api, Schema<?> schema, Set<String> activeRefs, Set<String> referencedSchemas) {
        if (schema == null) {
            return "null";
        }
        String refName = extractRefName(schema.get$ref());
        if (refName != null) {
            referencedSchemas.add(refName);
            if (!activeRefs.add(refName)) {
                return "$cycle:" + refName;
            }
            try {
                Schema<?> target = lookupComponentSchema(api, refName);
                return target == null ? "$ref:" + refName : fingerprintBody(api, target, activeRefs, referencedSchemas);
            } finally {
                activeRefs.remove(refName);
            }
        }
        return fingerprintBody(api, schema, activeRefs, referencedSchemas);
    }

    private static String fingerprintBody(OpenAPI api, Schema<?> schema, Set<String> activeRefs, Set<String> referencedSchemas) {
        StringBuilder sb = new StringBuilder("{");
        appendScalarConstraints(sb, schema);
        appendProperties(sb, api, schema, activeRefs, referencedSchemas);
        appendItemsAndAdditional(sb, api, schema, activeRefs, referencedSchemas);
        appendComposed(sb, api, schema, activeRefs, referencedSchemas);
        appendDiscriminator(sb, schema.getDiscriminator());
        sb.append("}");
        return sb.toString();
    }

    private static void appendScalarConstraints(StringBuilder sb, Schema<?> schema) {
        sb.append("type=").append(schema.getType())
                .append("|types=").append(sortedStrings(schema.getTypes()))
                .append("|format=").append(schema.getFormat())
                .append("|nullable=").append(schema.getNullable())
                .append("|enum=").append(sortedValues(schema.getEnum()))
                .append("|const=").append(schema.getConst())
                .append("|default=").append(schema.getDefault())
                .append("|example=").append(schema.getExample())
                .append("|examples=").append(orderedValues(schema.getExamples()))
                .append("|required=").append(sortedStrings(schema.getRequired()))
                .append("|min=").append(schema.getMinimum())
                .append("|max=").append(schema.getMaximum())
                .append("|exMin=").append(schema.getExclusiveMinimum())
                .append("|exMinV=").append(schema.getExclusiveMinimumValue())
                .append("|exMax=").append(schema.getExclusiveMaximum())
                .append("|exMaxV=").append(schema.getExclusiveMaximumValue())
                .append("|mult=").append(schema.getMultipleOf())
                .append("|minLen=").append(schema.getMinLength())
                .append("|maxLen=").append(schema.getMaxLength())
                .append("|pat=").append(schema.getPattern())
                .append("|minItems=").append(schema.getMinItems())
                .append("|maxItems=").append(schema.getMaxItems())
                .append("|uniq=").append(schema.getUniqueItems())
                .append("|minProps=").append(schema.getMinProperties())
                .append("|maxProps=").append(schema.getMaxProperties())
                .append("|ro=").append(schema.getReadOnly())
                .append("|wo=").append(schema.getWriteOnly());
    }

    @SuppressWarnings("rawtypes")
    private static void appendProperties(StringBuilder sb, OpenAPI api, Schema<?> schema,
                                         Set<String> activeRefs, Set<String> referencedSchemas) {
        Map<String, Schema> properties = schema.getProperties();
        if (properties == null || properties.isEmpty()) {
            return;
        }
        Map<String, Schema> sorted = new TreeMap<>(properties);
        sb.append("|props={");
        sorted.forEach((name, propSchema) -> sb.append(name).append(':')
                .append(fingerprint(api, propSchema, activeRefs, referencedSchemas)).append(','));
        sb.append('}');
    }

    private static void appendItemsAndAdditional(StringBuilder sb, OpenAPI api, Schema<?> schema,
                                                 Set<String> activeRefs, Set<String> referencedSchemas) {
        if (schema.getItems() != null) {
            sb.append("|items=").append(fingerprint(api, schema.getItems(), activeRefs, referencedSchemas));
        }
        Object additional = schema.getAdditionalProperties();
        if (additional instanceof Schema<?> addSchema) {
            sb.append("|addProps=").append(fingerprint(api, addSchema, activeRefs, referencedSchemas));
        } else if (additional != null) {
            sb.append("|addProps=").append(additional);
        }
    }

    private static void appendComposed(StringBuilder sb, OpenAPI api, Schema<?> schema,
                                       Set<String> activeRefs, Set<String> referencedSchemas) {
        appendComposedList(sb, "allOf", schema.getAllOf(), api, activeRefs, referencedSchemas);
        appendComposedList(sb, "oneOf", schema.getOneOf(), api, activeRefs, referencedSchemas);
        appendComposedList(sb, "anyOf", schema.getAnyOf(), api, activeRefs, referencedSchemas);
        if (schema.getNot() != null) {
            sb.append("|not=").append(fingerprint(api, schema.getNot(), activeRefs, referencedSchemas));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void appendComposedList(StringBuilder sb, String keyword, List<Schema> list,
                                           OpenAPI api, Set<String> activeRefs, Set<String> referencedSchemas) {
        if (list == null || list.isEmpty()) {
            return;
        }
        List<String> parts = list.stream()
                .map(sub -> fingerprint(api, sub, activeRefs, referencedSchemas))
                .sorted()
                .toList();
        sb.append('|').append(keyword).append('=').append(parts);
    }

    private static void appendDiscriminator(StringBuilder sb, Discriminator discriminator) {
        if (discriminator == null) {
            return;
        }
        sb.append("|disc=").append(discriminator.getPropertyName());
        if (discriminator.getMapping() != null) {
            sb.append(':').append(new TreeMap<>(discriminator.getMapping()));
        }
    }

    private static String sortedStrings(Iterable<String> items) {
        if (items == null) {
            return "[]";
        }
        List<String> list = new java.util.ArrayList<>();
        items.forEach(item -> {
            if (item != null) {
                list.add(item);
            }
        });
        list.sort(Comparator.naturalOrder());
        return list.toString();
    }

    private static String sortedValues(List<?> values) {
        if (values == null) {
            return "[]";
        }
        return values.stream()
                .map(Objects::toString)
                .sorted()
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String orderedValues(List<?> values) {
        if (values == null) {
            return "[]";
        }
        return values.stream()
                .map(Objects::toString)
                .collect(Collectors.joining(",", "[", "]"));
    }

    static boolean isSchemaResolved(OpenAPI api, Schema<?> schema) {
        return CatsModelUtils.resolveSchema(schema,
                api != null && api.getComponents() != null ? api.getComponents().getSchemas() : null) != null;
    }
}
