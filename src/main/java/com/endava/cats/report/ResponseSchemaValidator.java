package com.endava.cats.report;

import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.DiscriminatorValueInference;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.WordUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class ResponseSchemaValidator {
    private static final String SCHEMAS_URI = "https://cats.invalid/schemas/";
    private static final String COMPONENTS_REF_PREFIX = "#/components/schemas/";

    private final IdentityHashMap<OpenAPI, DocumentSchemas> documentCaches = new IdentityHashMap<>();

    private record DocumentSchemas(ObjectMapper mapper, SchemaRegistry registry,
                                   IdentityHashMap<Schema<?>, com.networknt.schema.Schema> compiledByIdentity,
                                   Map<String, com.networknt.schema.Schema> compiledByKey,
                                   DiscriminatorValidationContext discriminatorContext) {
    }

    private record DiscriminatorValidationContext(Map<String, Set<String>> directChildrenByParent,
                                                  Map<String, Set<String>> allChildrenByParent,
                                                  DiscriminatorValueInference inference) {
    }

    ValidationResult validate(CatsResponse response, FuzzingData data) {
        return validate(response, data, response.responseCodeAsString(), response.responseCodeAsResponseRange());
    }

    ValidationResult validate(CatsResponse response, FuzzingData data, String statusCode, String statusRange) {
        if (data == null || data.getOpenApi() == null) {
            return ValidationResult.notPerformed();
        }
        Optional<Schema<?>> responseSchema = data.getResponseSchema(statusCode, statusRange, response.getResponseContentType());
        if (responseSchema.isEmpty()) {
            return ValidationResult.notPerformed();
        }

        try {
            com.networknt.schema.Schema compiledSchema = compiledSchema(responseSchema.get(), data);
            String jsonInstance = toJsonValidationInput(response, responseSchema.get());
            List<String> errors = compiledSchema.validate(jsonInstance, InputFormat.JSON,
                            executionContext -> executionContext.executionConfig(config -> config.formatAssertionsEnabled(true)))
                    .stream()
                    .map(this::formatError)
                    .distinct()
                    .toList();
            return errors.isEmpty() ? ValidationResult.valid() : ValidationResult.invalid(errors);
        } catch (RuntimeException | IOException e) {
            return ValidationResult.invalid(List.of("Response schema validation failed: " + e.getMessage()));
        }
    }

    private static String toJsonValidationInput(CatsResponse response, Schema<?> schema) throws IOException {
        if (!isJsonLikeContentType(response.getResponseContentType()) && CatsModelUtils.isStringSchema(schema)) {
            return Json.mapper().writeValueAsString(response.getBody());
        }
        return response.getBody();
    }

    private static boolean isJsonLikeContentType(String contentType) {
        if (StringUtils.isBlank(contentType) || CatsResponse.unknownContentType().equalsIgnoreCase(contentType)) {
            return true;
        }
        return contentType.toLowerCase(Locale.ROOT).contains("json");
    }

    private com.networknt.schema.Schema compiledSchema(Schema<?> schema, FuzzingData data) {
        OpenAPI openAPI = data.getOpenApi();
        DocumentSchemas docSchemas = documentCaches.computeIfAbsent(openAPI, ignored -> {
            boolean openApi31 = openAPI.getSpecVersion() == SpecVersion.V31;
            ObjectMapper mapper = openApi31 ? Json31.mapper() : Json.mapper();
            Map<String, Set<String>> childrenByParent = CatsModelUtils.findAllOfChildrenByParent(data.getSchemaMap());
            Map<String, Set<String>> directChildrenByParent = CatsModelUtils.findDirectAllOfChildrenByParent(data.getSchemaMap());
            DiscriminatorValidationContext discCtx = new DiscriminatorValidationContext(
                    directChildrenByParent, childrenByParent, new DiscriminatorValueInference(data.getSchemaMap()));
            SchemaRegistry registry = SchemaRegistry.withDialect(openApi31
                            ? Dialects.getOpenApi31() : Dialects.getOpenApi30(),
                    builder -> builder.schemas(schemaDocuments(mapper, data.getSchemaMap(), SCHEMAS_URI, discCtx))
                            .schemaLoader(loader -> loader.fetchRemoteResources(false)));
            return new DocumentSchemas(mapper, registry, new IdentityHashMap<>(), new LinkedHashMap<>(), discCtx);
        });
        com.networknt.schema.Schema byIdentity = docSchemas.compiledByIdentity().get(schema);
        if (byIdentity != null) {
            return byIdentity;
        }
        String refKey = schema.get$ref() != null && schema.get$ref().startsWith(COMPONENTS_REF_PREFIX)
                ? "$ref:" + CatsModelUtils.getSimpleRef(schema.get$ref())
                : null;
        if (refKey != null) {
            com.networknt.schema.Schema cached = docSchemas.compiledByKey().get(refKey);
            if (cached != null) {
                docSchemas.compiledByIdentity().put(schema, cached);
                return cached;
            }
        }
        JsonNode serializedSchema = docSchemas.mapper().valueToTree(schema);
        if (!(serializedSchema instanceof ObjectNode schemaDocument)) {
            throw new IllegalArgumentException("OpenAPI response schema is not an object");
        }
        ObjectNode root = schemaDocument.deepCopy();
        rewriteSchemaReferences(root, COMPONENTS_REF_PREFIX, SCHEMAS_URI, docSchemas.discriminatorContext(), docSchemas.mapper());
        try {
            String serializedRoot = docSchemas.mapper().writeValueAsString(root);
            String cacheKey = refKey != null ? refKey : serializedRoot;
            com.networknt.schema.Schema compiled = docSchemas.compiledByKey().computeIfAbsent(cacheKey, ignored -> {
                com.networknt.schema.Schema created = docSchemas.registry().getSchema(serializedRoot);
                created.initializeValidators();
                return created;
            });
            docSchemas.compiledByIdentity().put(schema, compiled);
            return compiled;
        } catch (IOException e) {
            throw new IllegalArgumentException("Unable to serialize OpenAPI response schema", e);
        }
    }

    @SuppressWarnings("rawtypes")
    private Map<String, String> schemaDocuments(ObjectMapper mapper, Map<String, Schema> schemaMap,
                                                String schemasUri, DiscriminatorValidationContext discCtx) {
        if (schemaMap == null || schemaMap.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        schemaMap.forEach((name, schema) -> {
            if (name == null || schema == null) {
                return;
            }
            String simpleName = CatsModelUtils.getSimpleRef(name);
            JsonNode schemaNode = mapper.valueToTree(schema);
            if (schemaNode instanceof ObjectNode objectNode) {
                enrichPolymorphicSchemaNode(objectNode, simpleName, schema, schemaMap, discCtx, mapper);
            }
            rewriteSchemaReferences(schemaNode, "#/components/schemas/", schemasUri, discCtx, mapper);
            try {
                result.putIfAbsent(schemasUri + simpleName, mapper.writeValueAsString(schemaNode));
            } catch (IOException e) {
                throw new IllegalArgumentException("Unable to serialize OpenAPI schema " + name, e);
            }
        });
        return result;
    }

    @SuppressWarnings("rawtypes")
    private static void enrichPolymorphicSchemaNode(ObjectNode objectNode, String simpleName, Schema<?> schema,
                                                    Map<String, Schema> schemaMap,
                                                    DiscriminatorValidationContext discCtx, ObjectMapper mapper) {
        removeUnmappedDiscriminator(objectNode, simpleName, schema, discCtx.allChildrenByParent());
        constrainChildDiscriminatorValues(objectNode, simpleName, schema, schemaMap, discCtx, mapper);
    }

    private static void removeUnmappedDiscriminator(ObjectNode objectNode, String simpleName, Schema<?> schema,
                                                    Map<String, Set<String>> childrenByParent) {
        Discriminator discriminator = schema.getDiscriminator();
        Set<String> children = childrenByParent.get(simpleName);
        if (discriminator == null || StringUtils.isBlank(discriminator.getPropertyName())
                || children == null || children.isEmpty()) {
            return;
        }
        if (discriminator.getMapping() == null || discriminator.getMapping().isEmpty()) {
            objectNode.remove("discriminator");
        }
    }

    @SuppressWarnings("rawtypes")
    private static void constrainChildDiscriminatorValues(ObjectNode objectNode, String simpleName, Schema<?> schema,
                                                          Map<String, Schema> schemaMap,
                                                          DiscriminatorValidationContext discCtx,
                                                          ObjectMapper mapper) {
        if (!(objectNode.get("allOf") instanceof ArrayNode allOfArray)) {
            return;
        }
        for (String parentSimple : findTransitiveAllOfParents(schema, schemaMap)) {
            Schema<?> parentSchema = schemaMap.get(parentSimple);
            Discriminator parentDisc = parentSchema != null ? parentSchema.getDiscriminator() : null;
            if (parentDisc != null && StringUtils.isNotBlank(parentDisc.getPropertyName())) {
                ObjectNode constraint = mapper.createObjectNode();
                ArrayNode enumNode = constraint.putObject("properties")
                        .putObject(parentDisc.getPropertyName())
                        .putArray("enum");
                DiscriminatorValueInference.DiscriminatorContext inferCtx = new DiscriminatorValueInference.DiscriminatorContext(
                        parentSchema, parentSimple, parentDisc.getPropertyName(), List.of());
                Set<String> allowedValues = new LinkedHashSet<>(
                        discriminatorValuesForChild(simpleName, parentDisc, inferCtx, discCtx.inference()));
                for (String descendant : discCtx.allChildrenByParent().getOrDefault(simpleName, Set.of())) {
                    allowedValues.addAll(discriminatorValuesForChild(descendant, parentDisc, inferCtx, discCtx.inference()));
                }
                allowedValues.forEach(enumNode::add);
                allOfArray.add(constraint);
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static Set<String> findTransitiveAllOfParents(Schema<?> schema, Map<String, Schema> schemaMap) {
        Set<String> visited = new LinkedHashSet<>();
        collectTransitiveParents(schema, schemaMap, visited);
        return visited;
    }

    @SuppressWarnings("rawtypes")
    private static void collectTransitiveParents(Schema<?> schema, Map<String, Schema> schemaMap, Set<String> visited) {
        for (String parent : CatsModelUtils.findAllOfParents(schema)) {
            if (visited.add(parent) && schemaMap != null) {
                collectTransitiveParents(schemaMap.get(parent), schemaMap, visited);
            }
        }
    }

    private static Set<String> discriminatorValuesForChild(String childSimpleName, Discriminator discriminator,
                                                           DiscriminatorValueInference.DiscriminatorContext inferCtx,
                                                           DiscriminatorValueInference inference) {
        Set<String> values = new LinkedHashSet<>();
        if (discriminator.getMapping() != null) {
            discriminator.getMapping().forEach((key, target) -> {
                if (childSimpleName.equalsIgnoreCase(CatsModelUtils.getSimpleRef(target))) {
                    values.add(key);
                }
            });
        }
        if (values.isEmpty()) {
            inference.inferValue(childSimpleName, inferCtx).ifPresent(values::add);
            values.addAll(defaultDiscriminatorValues(childSimpleName));
        }
        return values;
    }

    private void rewriteSchemaReferences(JsonNode node, String sourcePrefix, String targetPrefix,
                                         DiscriminatorValidationContext discCtx, ObjectMapper mapper) {
        if (node instanceof ObjectNode objectNode) {
            prunePolymorphicBaseRefs(objectNode.get("oneOf"), discCtx.directChildrenByParent());
            prunePolymorphicBaseRefs(objectNode.get("anyOf"), discCtx.directChildrenByParent());
            constrainCompositionDiscriminatorBranches(objectNode, discCtx, mapper);
            JsonNode reference = objectNode.get("$ref");
            if (reference != null && reference.isTextual() && reference.textValue().startsWith(sourcePrefix)) {
                objectNode.put("$ref", targetPrefix + reference.textValue().substring(sourcePrefix.length()));
            }
            rewriteDiscriminatorMapping(objectNode, sourcePrefix, targetPrefix);
            if (objectNode.path("pattern").isTextual()) {
                objectNode.put("pattern", CatsModelUtils.portablePattern(objectNode.get("pattern").textValue()));
            }
            objectNode.elements().forEachRemaining(child ->
                    rewriteSchemaReferences(child, sourcePrefix, targetPrefix, discCtx, mapper));
        } else if (node instanceof ArrayNode arrayNode) {
            arrayNode.elements().forEachRemaining(child ->
                    rewriteSchemaReferences(child, sourcePrefix, targetPrefix, discCtx, mapper));
        }
    }

    private static void constrainCompositionDiscriminatorBranches(ObjectNode objectNode,
                                                                  DiscriminatorValidationContext discCtx,
                                                                  ObjectMapper mapper) {
        if (!(objectNode.get("discriminator") instanceof ObjectNode discriminatorNode)) {
            return;
        }
        JsonNode propertyNameNode = discriminatorNode.get("propertyName");
        if (propertyNameNode == null || !propertyNameNode.isTextual() || StringUtils.isBlank(propertyNameNode.textValue())) {
            return;
        }
        String propertyName = propertyNameNode.textValue();
        Map<String, Set<String>> mappedKeysByTarget = extractDiscriminatorMappingByTarget(discriminatorNode);
        Schema<?> descriptionHolder = extractDescriptionSchema(objectNode);
        boolean constrained = false;
        for (String keyword : List.of("oneOf", "anyOf")) {
            if (objectNode.get(keyword) instanceof ArrayNode branches && branches.size() > 1) {
                constrained |= constrainDiscriminatorArray(branches, propertyName, mappedKeysByTarget, descriptionHolder, discCtx, mapper);
            }
        }
        if (constrained) {
            objectNode.remove("discriminator");
        }
    }

    private static Schema<?> extractDescriptionSchema(ObjectNode objectNode) {
        JsonNode descriptionNode = objectNode.get("description");
        if (descriptionNode != null && descriptionNode.isTextual() && StringUtils.isNotBlank(descriptionNode.textValue())) {
            return new Schema<>().description(descriptionNode.textValue());
        }
        return null;
    }

    private static Map<String, Set<String>> extractDiscriminatorMappingByTarget(ObjectNode discriminatorNode) {
        if (!(discriminatorNode.get("mapping") instanceof ObjectNode mappingNode)) {
            return Map.of();
        }
        Map<String, Set<String>> byTarget = new LinkedHashMap<>();
        mappingNode.properties().forEach(entry -> {
            if (entry.getValue() != null && entry.getValue().isTextual()) {
                String targetSimpleName = CatsModelUtils.getSimpleRef(entry.getValue().textValue());
                byTarget.computeIfAbsent(targetSimpleName.toLowerCase(Locale.ROOT), _ -> new LinkedHashSet<>())
                        .add(entry.getKey());
            }
        });
        return byTarget;
    }

    private static boolean constrainDiscriminatorArray(ArrayNode branches, String propertyName,
                                                       Map<String, Set<String>> mappedKeysByTarget,
                                                       Schema<?> descriptionHolder,
                                                       DiscriminatorValidationContext discCtx,
                                                       ObjectMapper mapper) {
        List<String> branchNames = List.copyOf(collectCompositionRefNames(branches));
        DiscriminatorValueInference.DiscriminatorContext inferCtx = new DiscriminatorValueInference.DiscriminatorContext(
                descriptionHolder, null, propertyName, branchNames);
        boolean constrained = false;
        for (int i = 0; i < branches.size(); i++) {
            if (branches.get(i) instanceof ObjectNode branch) {
                JsonNode refNode = branch.get("$ref");
                if (refNode != null && refNode.isTextual()) {
                    String branchSimpleName = CatsModelUtils.getSimpleRef(refNode.textValue());
                    Set<String> allowedValues = discriminatorValuesForBranch(
                            branchSimpleName, mappedKeysByTarget, discCtx, inferCtx);
                    branches.set(i, wrapWithDiscriminatorConstraint(branch, propertyName, allowedValues, mapper));
                    constrained = true;
                }
            }
        }
        return constrained;
    }

    private static Set<String> discriminatorValuesForBranch(String branchSimpleName,
                                                            Map<String, Set<String>> mappedKeysByTarget,
                                                            DiscriminatorValidationContext discCtx,
                                                            DiscriminatorValueInference.DiscriminatorContext inferCtx) {
        Set<String> values = new LinkedHashSet<>(
                mappedOrDefaultDiscriminatorValues(branchSimpleName, mappedKeysByTarget, discCtx.inference(), inferCtx));
        for (String descendant : discCtx.allChildrenByParent().getOrDefault(branchSimpleName, Set.of())) {
            values.addAll(mappedOrDefaultDiscriminatorValues(descendant, mappedKeysByTarget, discCtx.inference(), inferCtx));
        }
        return values;
    }

    private static Set<String> mappedOrDefaultDiscriminatorValues(String schemaName,
                                                                  Map<String, Set<String>> mappedKeysByTarget,
                                                                  DiscriminatorValueInference inference,
                                                                  DiscriminatorValueInference.DiscriminatorContext inferCtx) {
        Set<String> mapped = mappedKeysByTarget.get(schemaName.toLowerCase(Locale.ROOT));
        if (mapped != null && !mapped.isEmpty()) {
            return mapped;
        }
        Set<String> values = new LinkedHashSet<>();
        inference.inferValue(schemaName, inferCtx).ifPresent(values::add);
        values.addAll(defaultDiscriminatorValues(schemaName));
        return values;
    }

    private static Set<String> defaultDiscriminatorValues(String schemaName) {
        Set<String> values = new LinkedHashSet<>();
        values.add(schemaName);
        values.add(WordUtils.convertToDetectedCasing(schemaName, "UPPER_SNAKE_CASE"));
        values.add(WordUtils.convertToDetectedCasing(schemaName, "lower_snake_case"));
        values.add(WordUtils.convertToDetectedCasing(schemaName, "camelCase"));
        values.add(WordUtils.convertToDetectedCasing(schemaName, "kebab-case"));
        values.add(WordUtils.convertToDetectedCasing(schemaName, "UPPERCASE"));
        values.add(WordUtils.convertToDetectedCasing(schemaName, "lowercase"));
        return values;
    }

    private static ObjectNode wrapWithDiscriminatorConstraint(ObjectNode branch, String propertyName,
                                                              Set<String> allowedValues, ObjectMapper mapper) {
        ObjectNode wrapper = mapper.createObjectNode();
        ArrayNode allOf = wrapper.putArray("allOf");
        allOf.add(branch);
        ObjectNode constraint = mapper.createObjectNode();
        ArrayNode enumNode = constraint.putObject("properties")
                .putObject(propertyName)
                .putArray("enum");
        allowedValues.forEach(enumNode::add);
        allOf.add(constraint);
        return wrapper;
    }

    private static void prunePolymorphicBaseRefs(JsonNode compositionNode, Map<String, Set<String>> childrenByParent) {
        if (!(compositionNode instanceof ArrayNode arrayNode) || arrayNode.size() <= 1 || childrenByParent.isEmpty()) {
            return;
        }
        Set<String> refNames = collectCompositionRefNames(arrayNode);
        Set<String> parentsToPrune = findParentsWithAllChildrenReferenced(refNames, childrenByParent);
        if (parentsToPrune.isEmpty() || parentsToPrune.size() >= arrayNode.size()) {
            return;
        }
        removeCompositionRefs(arrayNode, parentsToPrune);
    }

    private static Set<String> collectCompositionRefNames(ArrayNode arrayNode) {
        Set<String> refNames = new LinkedHashSet<>();
        for (JsonNode element : arrayNode) {
            JsonNode refNode = element != null ? element.get("$ref") : null;
            if (refNode != null && refNode.isTextual()) {
                refNames.add(CatsModelUtils.getSimpleRef(refNode.textValue()));
            }
        }
        return refNames;
    }

    private static Set<String> findParentsWithAllChildrenReferenced(Set<String> refNames, Map<String, Set<String>> childrenByParent) {
        Set<String> parentsToPrune = new LinkedHashSet<>();
        for (String refName : refNames) {
            Set<String> children = childrenByParent.get(refName);
            if (children != null && !children.isEmpty() && refNames.containsAll(children)) {
                parentsToPrune.add(refName);
            }
        }
        return parentsToPrune;
    }

    private static void removeCompositionRefs(ArrayNode arrayNode, Set<String> parentsToPrune) {
        for (int i = arrayNode.size() - 1; i >= 0; i--) {
            JsonNode refNode = arrayNode.get(i) != null ? arrayNode.get(i).get("$ref") : null;
            if (refNode != null && refNode.isTextual()
                    && parentsToPrune.contains(CatsModelUtils.getSimpleRef(refNode.textValue()))) {
                arrayNode.remove(i);
            }
        }
    }

    private void rewriteDiscriminatorMapping(ObjectNode objectNode, String sourcePrefix, String targetPrefix) {
        JsonNode discriminator = objectNode.get("discriminator");
        if (!(discriminator instanceof ObjectNode discriminatorNode)) {
            return;
        }
        JsonNode defaultMapping = discriminatorNode.get("defaultMapping");
        if (defaultMapping != null && defaultMapping.isTextual()) {
            discriminatorNode.put("defaultMapping", rewriteDiscriminatorTarget(defaultMapping.textValue(), sourcePrefix, targetPrefix));
        }
        JsonNode mapping = discriminatorNode.get("mapping");
        if (!(mapping instanceof ObjectNode mappingNode)) {
            return;
        }
        List<String> keys = new ArrayList<>();
        mappingNode.fieldNames().forEachRemaining(keys::add);
        for (String key : keys) {
            JsonNode target = mappingNode.get(key);
            if (target != null && target.isTextual()) {
                mappingNode.put(key, rewriteDiscriminatorTarget(target.textValue(), sourcePrefix, targetPrefix));
            }
        }
    }

    private String rewriteDiscriminatorTarget(String value, String sourcePrefix, String targetPrefix) {
        if (value.startsWith(sourcePrefix)) {
            return targetPrefix + value.substring(sourcePrefix.length());
        }
        if (!value.contains("/") && !value.contains(":")) {
            return targetPrefix + value;
        }
        return value;
    }

    private String formatError(Error error) {
        String location = String.valueOf(error.getInstanceLocation());
        if (location.isBlank()) {
            location = "$";
        }
        return location + ": " + error.getMessage();
    }

    record ValidationResult(boolean performed, boolean matches, List<String> errors) {
        static ValidationResult notPerformed() {
            return new ValidationResult(false, true, List.of());
        }

        static ValidationResult valid() {
            return new ValidationResult(true, true, List.of());
        }

        static ValidationResult invalid(List<String> errors) {
            return new ValidationResult(true, false, List.copyOf(new LinkedHashSet<>(errors)));
        }

        boolean isValid() {
            return matches;
        }

        String details() {
            if (errors.isEmpty()) {
                return "";
            }
            int displayed = Math.min(5, errors.size());
            List<String> result = new ArrayList<>(errors.subList(0, displayed));
            if (errors.size() > displayed) {
                result.add("... and " + (errors.size() - displayed) + " more validation errors");
            }
            return String.join("; ", result);
        }
    }
}
