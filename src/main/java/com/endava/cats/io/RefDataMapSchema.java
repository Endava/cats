package com.endava.cats.io;

import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/** Resolves the shape, key constraints and coercion rules for new refData map entries. */
final class RefDataMapSchema {
    private static final Schema<?> OPEN_VALUE = new Schema<>();
    private static final String COMPONENT_POINTER = "#/components/schemas/";
    private static final String DEFINITIONS_POINTER = "#/$defs/";
    private static final Pattern ARRAY_SELECTOR = Pattern.compile("\\[(\\d+|\\*)]");
    private static final SchemaRegistry NAME_SCHEMAS = SchemaRegistry.withDialect(Dialects.getDraft202012(),
            builder -> builder.schemaCacheEnabled(false).schemaLoader(loader -> loader.fetchRemoteResources(false)));

    private enum JsonType {
        OBJECT, ARRAY, STRING, INTEGER, NUMBER, BOOLEAN, NULL
    }

    record EntryRule(Set<JsonType> types, int maxProperties, List<Schema<?>> valueSchemas) {
        EntryRule {
            types = Set.copyOf(types);
        }

        boolean requiresString() {
            return types.contains(JsonType.STRING) && Set.of(JsonType.STRING, JsonType.NULL).containsAll(types);
        }

        boolean expectsNumericOrBoolean() {
            return !types.equals(Set.of(JsonType.NULL))
                    && Set.of(JsonType.INTEGER, JsonType.NUMBER, JsonType.BOOLEAN, JsonType.NULL).containsAll(types);
        }
    }

    private record KeyRule(boolean allowed, boolean evaluated, List<Schema<?>> values, int maxProperties) {
        private static final KeyRule FORBIDDEN = new KeyRule(false, false, List.of(), 0);
        private static final KeyRule UNSPECIFIED = new KeyRule(true, false, List.of(), Integer.MAX_VALUE);
        private static final KeyRule IMPLICIT_MAP = new KeyRule(true, false, List.of(OPEN_VALUE), Integer.MAX_VALUE);

        private KeyRule intersect(KeyRule other) {
            if (!allowed || !other.allowed) {
                return FORBIDDEN;
            }
            List<Schema<?>> combined = Stream.concat(values.stream(), other.values.stream()).toList();
            return new KeyRule(true, evaluated || other.evaluated, combined, Math.min(maxProperties, other.maxProperties));
        }

        private KeyRule withLimit(Integer limit) {
            return limit == null ? this : new KeyRule(allowed, evaluated, values, Math.min(maxProperties, limit));
        }
    }

    private record Segment(String key, List<String> selectors) {
        private static Segment parse(String segment) {
            int bracket = segment.indexOf('[');
            if (bracket == -1) {
                return new Segment(segment, List.of());
            }
            String suffix = segment.substring(bracket);
            if (!ARRAY_SELECTOR.matcher(suffix).replaceAll("").isEmpty()) {
                return null;
            }
            return new Segment(segment.substring(0, bracket),
                    ARRAY_SELECTOR.matcher(suffix).results().map(match -> match.group(1)).toList());
        }
    }

    private final ServiceData data;
    private final Schema<?> rootSchema;
    private final Map<String, Schema> components;
    private final Map<String, Optional<Schema<?>>> references = new HashMap<>();
    private final IdentityHashMap<Schema<?>, Predicate<String>> nameValidators = new IdentityHashMap<>();
    private JsonNode rootDocument;

    RefDataMapSchema(ServiceData data) {
        this.data = data;
        rootSchema = data.getRequestBodySchema() != null ? data.getRequestBodySchema() : data.getReqSchema();
        components = Objects.requireNonNullElse(data.getSchemaMap(), Map.of());
    }

    Optional<EntryRule> newEntry(String parentPath, String key, boolean rootArray) {
        KeyRule rule = keyRules(resolveParent(parentPath, rootArray), key, false);
        if (!rule.allowed() || rule.values().isEmpty()) {
            return Optional.empty();
        }
        return possibleTypes(rule.values())
                .filter(Predicate.not(Set::isEmpty))
                .map(types -> new EntryRule(types, rule.maxProperties(), rule.values()));
    }

    boolean canCreateParent(EntryRule rule, String childKey) {
        return rule.types().contains(JsonType.OBJECT)
                && rule.valueSchemas().stream().allMatch(value -> acceptsSyntheticParent(value, childKey, identitySet()));
    }

    private boolean acceptsSyntheticParent(Schema<?> schema, String childKey, Set<Schema<?>> visiting) {
        if (!visiting.add(schema)) {
            return true;
        }
        try {
            Optional<List<Schema<?>>> children = applicableSchemas(schema, JsonType.OBJECT);
            return children.isPresent() && allowsSingleProperty(schema, childKey)
                    && children.get().stream().allMatch(child -> acceptsSyntheticParent(child, childKey, visiting));
        } finally {
            visiting.remove(schema);
        }
    }

    private static boolean allowsSingleProperty(Schema<?> schema, String childKey) {
        return (schema.getMinProperties() == null || schema.getMinProperties() <= 1)
                && (schema.getMaxProperties() == null || schema.getMaxProperties() >= 1)
                && Optional.ofNullable(schema.getRequired()).orElse(List.of()).stream().allMatch(childKey::equals);
    }

    private List<Schema<?>> resolveParent(String path, boolean rootArray) {
        if (rootSchema == null) {
            return flattenedParent(path);
        }
        List<Schema<?>> current = List.of(rootSchema);
        if (rootArray && !path.startsWith("[")) {
            current = arrayItems(current, "*");
        }
        if (path.isEmpty()) {
            return current;
        }
        for (String segment : path.split("#", -1)) {
            current = enterSegment(current, Segment.parse(segment));
        }
        return current;
    }

    private List<Schema<?>> flattenedParent(String path) {
        String field = ARRAY_SELECTOR.matcher(path).replaceAll("").replaceFirst("^#", "");
        Schema<?> declared = data.lookupFieldSchema(field, RequestTarget.Location.BODY);
        Segment last = Segment.parse(path.substring(path.lastIndexOf('#') + 1));
        return declared == null || last == null ? List.of() : enterItems(List.of(declared), last.selectors());
    }

    private List<Schema<?>> enterSegment(List<Schema<?>> parents, Segment segment) {
        if (segment == null || parents.isEmpty()) {
            return List.of();
        }
        List<Schema<?>> shapes = segment.key().isEmpty() ? parents : keyRules(parents, segment.key(), true).values();
        return enterItems(shapes, segment.selectors());
    }

    private List<Schema<?>> enterItems(List<Schema<?>> shapes, List<String> selectors) {
        List<Schema<?>> current = shapes;
        for (String selector : selectors) {
            current = arrayItems(current, selector);
        }
        return current;
    }

    private KeyRule keyRules(List<Schema<?>> parents, String key, boolean allowDeclared) {
        return parents.stream().map(parent -> keyRule(parent, key, allowDeclared, identitySet()))
                .reduce(KeyRule.UNSPECIFIED, KeyRule::intersect);
    }

    private KeyRule keyRule(Schema<?> schema, String key, boolean allowDeclared, Set<Schema<?>> visiting) {
        if (!visiting.add(schema)) {
            return KeyRule.UNSPECIFIED;
        }
        try {
            return combinedKeyRule(schema, key, allowDeclared, visiting);
        } finally {
            visiting.remove(schema);
        }
    }

    private KeyRule combinedKeyRule(Schema<?> schema, String key, boolean allowDeclared, Set<Schema<?>> visiting) {
        Optional<List<Schema<?>>> children = applicableSchemas(schema, JsonType.OBJECT);
        boolean declared = declares(schema, key);
        if (children.isEmpty() || (declared && !allowDeclared) || !acceptsName(schema.getPropertyNames(), key)) {
            return KeyRule.FORBIDDEN;
        }
        KeyRule local = localKeyRule(schema, key, declared);
        KeyRule combined = children.get().stream().map(child -> keyRule(child, key, allowDeclared, visiting))
                .reduce(local, KeyRule::intersect);
        // Only property applicators at this scope and its successful subschemas mark a key evaluated.
        if (combined.allowed() && !combined.evaluated() && schema.getUnevaluatedProperties() != null) {
            combined = combined.intersect(evaluates(List.of(schema.getUnevaluatedProperties())));
        }
        return combined.withLimit(schema.getMaxProperties());
    }

    private KeyRule localKeyRule(Schema<?> schema, String key, boolean declared) {
        List<Schema<?>> matched = new ArrayList<>();
        if (declared) {
            matched.add(schema.getProperties().get(key));
        }
        Optional.ofNullable(schema.getPatternProperties()).orElse(Map.of()).entrySet().stream()
                .filter(entry -> matches(entry.getKey(), key)).map(Map.Entry::getValue).forEach(matched::add);
        if (!matched.isEmpty()) {
            return evaluates(matched);
        }
        return additionalKeyRule(schema);
    }

    private KeyRule additionalKeyRule(Schema<?> schema) {
        return switch (schema.getAdditionalProperties()) {
            case Schema<?> value -> evaluates(List.of(value));
            case Boolean allows -> Boolean.TRUE.equals(allows) ? evaluates(List.of(OPEN_VALUE)) : KeyRule.FORBIDDEN;
            case null, default -> allowsImplicitMap(schema) ? KeyRule.IMPLICIT_MAP : KeyRule.UNSPECIFIED;
        };
    }

    @SuppressWarnings("ReferenceEquality") // Structurally equal nested schemas are distinct from the parameter container.
    private boolean allowsImplicitMap(Schema<?> schema) {
        // An empty parameter container is synthetic. It does not declare arbitrary query parameters.
        return (schema != rootSchema || data.hasRequestBody() || data.getRequestBodySchema() != null)
                && isFreeFormObject(schema);
    }

    private static KeyRule evaluates(List<Schema<?>> values) {
        return new KeyRule(true, true, values, Integer.MAX_VALUE);
    }

    private List<Schema<?>> arrayItems(List<Schema<?>> arrays, String selector) {
        List<Schema<?>> items = new ArrayList<>();
        for (Schema<?> array : arrays) {
            if (!collectItems(array, selector, items, identitySet())) {
                return List.of();
            }
        }
        return items;
    }

    private boolean collectItems(Schema<?> array, String selector, List<Schema<?>> items, Set<Schema<?>> visiting) {
        if (!visiting.add(array)) {
            return true;
        }
        try {
            Optional<List<Schema<?>>> children = applicableSchemas(array, JsonType.ARRAY);
            Schema<?> item = itemAt(array, selector);
            if (children.isEmpty() || item == null) {
                return false;
            }
            items.add(item);
            return children.get().stream().allMatch(child -> collectItems(child, selector, items, visiting));
        } finally {
            visiting.remove(array);
        }
    }

    private static Schema<?> itemAt(Schema<?> schema, String selector) {
        if (!CatsUtil.isEmpty(schema.getPrefixItems())) {
            if ("*".equals(selector)) {
                return null;
            }
            int index = parseArrayIndex(selector);
            if (index < 0) {
                return null;
            }
            if (index < schema.getPrefixItems().size()) {
                return schema.getPrefixItems().get(index);
            }
        }
        return schema.getItems() != null ? schema.getItems()
                : schema.getUnevaluatedItems() == null ? OPEN_VALUE : null;
    }

    private static int parseArrayIndex(String selector) {
        try {
            return Integer.parseInt(selector);
        } catch (NumberFormatException _) {
            return -1;
        }
    }

    private Optional<List<Schema<?>>> applicableSchemas(Schema<?> schema, JsonType container) {
        if (!declaredTypes(schema).contains(container) || requiresInstanceSelection(schema) || definesNestedScope(schema)) {
            return Optional.empty();
        }
        List<Schema<?>> children = new ArrayList<>();
        if (schema.get$ref() != null) {
            Schema<?> referenced = referencedSchema(schema);
            if (referenced == null) {
                return Optional.empty();
            }
            children.add(referenced);
        }
        Optional.ofNullable(schema.getAllOf()).orElse(List.of()).forEach(children::add);
        return selectBranch(schema.getOneOf(), container, children) && selectBranch(schema.getAnyOf(), container, children)
                ? Optional.of(children) : Optional.empty();
    }

    private boolean selectBranch(List<Schema> alternatives, JsonType container, List<Schema<?>> children) {
        if (CatsUtil.isEmpty(alternatives)) {
            return true;
        }
        List<Schema<?>> candidates = new ArrayList<>();
        for (Schema<?> branch : alternatives) {
            Optional<EnumSet<JsonType>> types = possibleTypes(branch, identitySet());
            if (types.isEmpty()) {
                return false;
            }
            if (types.get().contains(container)) {
                candidates.add(branch);
            }
        }
        if (candidates.size() != 1) {
            return false;
        }
        children.add(candidates.getFirst());
        return true;
    }

    private static boolean requiresInstanceSelection(Schema<?> schema) {
        return schema.getIf() != null || schema.getNot() != null || schema.getConst() != null
                || !CatsUtil.isEmpty(schema.getEnum()) || !CatsUtil.isEmpty(schema.getDependentSchemas())
                || !CatsUtil.isEmpty(schema.getDependentRequired());
    }

    private Optional<EnumSet<JsonType>> possibleTypes(List<Schema<?>> schemas) {
        EnumSet<JsonType> types = EnumSet.allOf(JsonType.class);
        return intersectTypes(types, schemas, identitySet()) ? Optional.of(types) : Optional.empty();
    }

    private Optional<EnumSet<JsonType>> possibleTypes(Schema<?> schema, Set<Schema<?>> visiting) {
        if (schema == null || definesNestedScope(schema) || !visiting.add(schema)) {
            return Optional.empty();
        }
        try {
            EnumSet<JsonType> result = declaredTypes(schema);
            return intersectReferencedTypes(result, schema, visiting)
                    && intersectTypes(result, Optional.ofNullable(schema.getAllOf()).orElse(List.of()), visiting)
                    && restrictTypesToAlternatives(result, schema.getOneOf(), visiting)
                    && restrictTypesToAlternatives(result, schema.getAnyOf(), visiting)
                    ? Optional.of(result) : Optional.empty();
        } finally {
            visiting.remove(schema);
        }
    }

    private boolean intersectReferencedTypes(Set<JsonType> types, Schema<?> schema, Set<Schema<?>> visiting) {
        if (schema.get$ref() == null) {
            return true;
        }
        Optional<EnumSet<JsonType>> referenced = possibleTypes(referencedSchema(schema), visiting);
        if (referenced.isEmpty()) {
            return false;
        }
        types.retainAll(referenced.get());
        return true;
    }

    private boolean intersectTypes(Set<JsonType> types, List<? extends Schema> schemas, Set<Schema<?>> visiting) {
        for (Schema<?> schema : schemas) {
            Optional<EnumSet<JsonType>> branch = possibleTypes(schema, visiting);
            if (branch.isEmpty()) {
                return false;
            }
            types.retainAll(branch.get());
        }
        return true;
    }

    private boolean restrictTypesToAlternatives(Set<JsonType> types, List<Schema> alternatives, Set<Schema<?>> visiting) {
        if (CatsUtil.isEmpty(alternatives)) {
            return true;
        }
        EnumSet<JsonType> allowed = EnumSet.noneOf(JsonType.class);
        for (Schema<?> schema : alternatives) {
            Optional<EnumSet<JsonType>> branch = possibleTypes(schema, visiting);
            if (branch.isEmpty()) {
                return false;
            }
            allowed.addAll(branch.get());
        }
        types.retainAll(allowed);
        return true;
    }

    private static EnumSet<JsonType> declaredTypes(Schema<?> schema) {
        if (isFalseSchema(schema)) {
            return EnumSet.noneOf(JsonType.class);
        }
        Set<String> names = schema.getTypes();
        if (CatsUtil.isEmpty(names)) {
            return schema.getType() == null ? EnumSet.allOf(JsonType.class) : typesNamed(Set.of(schema.getType()));
        }
        return typesNamed(names);
    }

    private static EnumSet<JsonType> typesNamed(Set<String> names) {
        EnumSet<JsonType> types = EnumSet.noneOf(JsonType.class);
        for (JsonType type : JsonType.values()) {
            if (names.contains(type.name().toLowerCase(Locale.ROOT))) {
                types.add(type);
            }
        }
        if (types.contains(JsonType.NUMBER)) {
            types.add(JsonType.INTEGER);
        }
        return types;
    }

    private Schema<?> referencedSchema(Schema<?> schema) {
        return references.computeIfAbsent(schema.get$ref(), this::localReference).orElse(null);
    }

    private boolean definesNestedScope(Schema<?> schema) {
        return schema != rootSchema && schema.get$id() != null;
    }

    private Optional<Schema<?>> localReference(String ref) {
        try {
            if (ref.startsWith(COMPONENT_POINTER)) {
                return componentReference(ref.substring(COMPONENT_POINTER.length()));
            }
            if (ref.startsWith(DEFINITIONS_POINTER)) {
                return schemaNode(rootDocument().at(ref.substring(1)));
            }
        } catch (IllegalArgumentException | JsonProcessingException _) {
            // A reference without a resolvable local target provides no insertion rule.
        }
        return Optional.empty();
    }

    private Optional<Schema<?>> componentReference(String path) throws JsonProcessingException {
        JsonPointer pointer = JsonPointer.compile("/" + path);
        Schema<?> component = components.get(pointer.getMatchingProperty());
        if (component == null || pointer.tail().matches()) {
            return Optional.ofNullable(component);
        }
        return schemaNode(Json31.mapper().valueToTree(component).at(pointer.tail()));
    }

    private static Optional<Schema<?>> schemaNode(JsonNode node) throws JsonProcessingException {
        if (node.isBoolean()) {
            Schema<?> schema = new Schema<>();
            schema.setBooleanSchemaValue(node.booleanValue());
            return Optional.of(schema);
        }
        return node.isObject() ? Optional.of(Json31.mapper().treeToValue(node, Schema.class)) : Optional.empty();
    }

    private JsonNode rootDocument() {
        if (rootDocument == null) {
            rootDocument = definitionDocument();
        }
        return rootDocument;
    }

    private JsonNode definitionDocument() {
        Set<Schema<?>> visited = identitySet();
        Schema<?> current = rootSchema;
        // Swagger flattening can move the request body and its definitions into a component.
        while (current != null && visited.add(current)) {
            JsonNode document = Json31.mapper().valueToTree(current);
            String ref = current.get$ref();
            if (document.has("$defs") || ref == null || !ref.startsWith(COMPONENT_POINTER)) {
                return document;
            }
            current = rootComponentAlias(ref);
        }
        return MissingNode.getInstance();
    }

    private Schema<?> rootComponentAlias(String ref) {
        JsonPointer pointer = JsonPointer.compile("/" + ref.substring(COMPONENT_POINTER.length()));
        return pointer.tail().matches() ? components.get(pointer.getMatchingProperty()) : null;
    }

    private boolean acceptsName(Schema<?> schema, String key) {
        if (schema == null || Boolean.TRUE.equals(schema.getBooleanSchemaValue())) {
            return true;
        }
        if (isFalseSchema(schema)) {
            return false;
        }
        try {
            return nameValidators.computeIfAbsent(schema, this::compileNameValidator).test(key);
        } catch (RuntimeException _) {
            // An unresolvable or invalid name schema provides no basis for adding a key.
            return false;
        }
    }

    private Predicate<String> compileNameValidator(Schema<?> schema) {
        JsonNode serialized = Json31.mapper().valueToTree(schema);
        if (serialized instanceof ObjectNode document && !definesNestedScope(schema) && !document.findValues("$ref").isEmpty()) {
            addNameSchemaReferences(document);
        }
        var compiled = NAME_SCHEMAS.getSchema(serialized.toString());
        return key -> compiled.validate(TextNode.valueOf(key).toString(), InputFormat.JSON).isEmpty();
    }

    private void addNameSchemaReferences(ObjectNode document) {
        JsonNode definitions = rootDocument().path("$defs");
        if (!document.has("$defs") && definitions.isObject()) {
            document.set("$defs", definitions);
        }
        if (!components.isEmpty()) {
            ObjectNode schemas = document.putObject("components").putObject("schemas");
            components.forEach((name, component) -> schemas.set(
                    CatsModelUtils.getSimpleRef(name), Json31.mapper().valueToTree(component)));
        }
    }

    private static Set<Schema<?>> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static boolean declares(Schema<?> schema, String key) {
        return schema.getProperties() != null && schema.getProperties().containsKey(key);
    }

    private static boolean isFalseSchema(Schema<?> schema) {
        return schema != null && Boolean.FALSE.equals(schema.getBooleanSchemaValue());
    }

    private static boolean isFreeFormObject(Schema<?> schema) {
        return CatsModelUtils.isObjectSchema(schema) && CatsUtil.isEmpty(schema.getProperties())
                && CatsUtil.isEmpty(schema.getPatternProperties()) && CatsUtil.isEmpty(schema.getAllOf())
                && CatsUtil.isEmpty(schema.getOneOf()) && CatsUtil.isEmpty(schema.getAnyOf()) && schema.get$ref() == null;
    }

    private static boolean matches(String regex, String key) {
        try {
            return Pattern.compile(regex).matcher(key).find();
        } catch (PatternSyntaxException _) {
            return false;
        }
    }
}
