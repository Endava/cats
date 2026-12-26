package com.endava.cats.io;

import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.io.RefDataMapSchema.EntryRule;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.JsonUtils;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.JsonProvider;
import net.minidev.json.parser.JSONParser;
import net.minidev.json.parser.ParseException;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;

/** Adds missing refData map entries without changing existing values or restoring omitted paths. */
final class RefDataMapInserter {
    private static final Configuration MATCHES = Configuration.builder()
            .options(Option.ALWAYS_RETURN_LIST, Option.SUPPRESS_EXCEPTIONS).build();

    private record EntryPath(String parent, String key) {
        private static EntryPath split(String path) {
            int separator = path.lastIndexOf('#');
            return new EntryPath(separator < 0 ? "" : path.substring(0, separator), path.substring(separator + 1));
        }
    }

    record CoercedValue(Object value, boolean preserveString) {
    }

    private final ServiceData data;
    private final RefDataMapSchema schema;
    private final RefDataOmissions omissions = new RefDataOmissions();

    RefDataMapInserter(ServiceData data) {
        this.data = data;
        schema = new RefDataMapSchema(data);
    }

    String omit(String payload, String target, String field) {
        return omissions.omit(payload, target, normalize(field));
    }

    static boolean selectsRootArrayEntry(String path, String payload) {
        return path.contains("#") && RefDataPath.startsWithArraySelector(normalize(path)) && JsonUtils.isJsonArray(payload);
    }

    String insert(String payload, String field, Object value) {
        String path = normalize(field);
        if (isProtected(path, true)) {
            return payload;
        }
        EntryPath entry = EntryPath.split(path);
        DocumentContext document = JsonPath.parse(payload);
        EntryRule rule = ruleFor(document, entry);
        if (rule == null) {
            return payload;
        }
        Slots parents = new Slots();
        createParents(document, entry.parent(), entry.key(), parents);
        Slots leaves = new Slots();
        leaves.putMissing(document, entry, rule, () -> copyValue(document, coerce(value, rule)));
        return hasRetainedAdditions(document, parents, leaves) ? document.jsonString() : payload;
    }

    CoercedValue coerceExisting(String payload, String target, String field, Object value) {
        if (value == null || !JsonUtils.isValidJson(payload)) {
            return new CoercedValue(value, false);
        }
        DocumentContext document = JsonPath.parse(payload);
        EntryRule rule = existingRuleFor(document, target, field);
        return rule == null
                ? new CoercedValue(value, false)
                : new CoercedValue(coerce(value, rule), rule.requiresString());
    }

    private EntryRule existingRuleFor(DocumentContext document, String target, String field) {
        EntryRule rule = ruleFor(document, EntryPath.split(normalize(field)));
        if (rule == null && target != null && !target.equals(field) && !target.contains("#")
                && !RefDataPath.startsWithArraySelector(target)) {
            return ruleFor(document, new EntryPath("", target));
        }
        return rule;
    }

    private void createParents(DocumentContext document, String path, String childKey, Slots parents) {
        if (path.isEmpty()) {
            return;
        }
        EntryPath entry = EntryPath.split(path);
        EntryRule rule = ruleFor(document, entry);
        if (rule != null && schema.canCreateParent(rule, childKey)) {
            createParents(document, entry.parent(), entry.key(), parents);
            parents.putMissing(document, entry, rule, LinkedHashMap::new);
        }
    }

    private EntryRule ruleFor(DocumentContext document, EntryPath entry) {
        if (entry.key().isBlank() || entry.key().contains("[")) {
            return null;
        }
        return schema.newEntry(entry.parent(), entry.key(), document.json() instanceof List<?>).orElse(null);
    }

    private boolean hasRetainedAdditions(DocumentContext document, Slots parents, Slots leaves) {
        if (leaves.isEmpty()) {
            return false;
        }
        Slots omitted = new Slots();
        omissions.collect(document.json(), leaves::contains, omitted::add);
        return (omitted.isEmpty() && parents.isEmpty())
                || new InsertionEdits(parents, leaves, omitted).trimChildren(document.json(), Scope.EXISTING);
    }

    private static Object copyValue(DocumentContext document, Object value) {
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            JsonProvider provider = document.configuration().jsonProvider();
            return provider.parse(provider.toJson(value));
        }
        return value;
    }

    private static String normalize(String field) {
        String path = FieldCorrelationEvaluator.normalizeFieldPath(field);
        return path.startsWith("$[") ? path.substring(1) : path;
    }

    boolean protectsExistingValue(String fieldPath) {
        return isProtected(normalize(fieldPath), false);
    }

    private boolean isProtected(String path, boolean inserting) {
        String field = withoutIndices(path);
        return data.getAllMutationTargets().stream().anyMatch(target -> target.location() == RequestTarget.Location.REQUEST_BODY
                || (isPayloadTarget(target) && protectsTarget(path, field, targetPayloadPath(target), inserting)));
    }

    private String targetPayloadPath(RequestTarget target) {
        String normalized = normalize(target.name());
        if (target.location() != RequestTarget.Location.QUERY) {
            return normalized;
        }
        int sep = normalized.indexOf('#');
        String root = sep < 0 ? normalized : normalized.substring(0, sep);
        String payloadRoot = data.queryParamPayloadKey(root);
        return sep < 0 ? payloadRoot : payloadRoot + normalized.substring(sep);
    }

    private static boolean protectsTarget(String path, String field, String mutated, boolean inserting) {
        // Missing keys can represent deliberate omissions. Existing values at distinct indices are independent.
        String target = withoutIndices(mutated);
        boolean wholeItem = (field.isEmpty() && RefDataPath.startsWithArraySelector(path))
                || (target.isEmpty() && RefDataPath.startsWithArraySelector(mutated));
        return (wholeItem || overlaps(field, target)) && (inserting || !selectsDifferentItem(path, mutated));
    }

    private static boolean selectsDifferentItem(String path, String mutated) {
        Matcher left = RefDataPath.ARRAY_SELECTOR.matcher(path);
        Matcher right = RefDataPath.ARRAY_SELECTOR.matcher(mutated);
        while (left.find() && right.find() && left.start() == right.start()) {
            String selected = left.group();
            String target = right.group();
            if (!selected.equals(target)) {
                return !selected.equals("[*]") && !target.equals("[*]")
                        && !StringUtils.stripStart(selected, "[0").equals(StringUtils.stripStart(target, "[0"));
            }
        }
        return false;
    }

    private static String withoutIndices(String path) {
        return RefDataPath.ARRAY_SELECTOR.matcher(path).replaceAll("").replaceFirst("^#", "");
    }

    private static boolean isPayloadTarget(RequestTarget target) {
        return switch (target.location()) {
            case BODY, QUERY, PATH -> true;
            default -> false;
        };
    }

    private static boolean overlaps(String field, String mutated) {
        return StringUtils.isNotBlank(mutated) && (field.equalsIgnoreCase(mutated)
                || Strings.CI.startsWith(field, mutated + "#") || Strings.CI.startsWith(mutated, field + "#"));
    }

    private static Object coerce(Object value, EntryRule rule) {
        if (rule.requiresString()) {
            return value instanceof Map<?, ?> || value instanceof List<?>
                    ? JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(value) : Objects.toString(value, null);
        }
        return value instanceof String text && (rule.expectsNumericOrBoolean() || JsonUtils.isValidJson(text))
                ? parseJsonOrKeep(text) : value;
    }

    private static Object parseJsonOrKeep(String text) {
        if (text.isBlank()) {
            return text;
        }
        try {
            return new JSONParser(JSONParser.MODE_PERMISSIVE).parse(text.strip());
        } catch (ParseException _) {
            return text;
        }
    }

    private static final class Slots {
        private final IdentityHashMap<Object, Set<Object>> keys = new IdentityHashMap<>();

        void putMissing(DocumentContext document, EntryPath entry, EntryRule rule, Supplier<Object> value) {
            Object root = document.json();
            List<?> matches = JsonPath.using(MATCHES).parse(root).read(RefDataPath.selector(root, entry.parent()));
            for (Object match : matches) {
                if (match instanceof Map<?, ?> parent && parent.size() < rule.maxProperties()
                        && !parent.containsKey(entry.key())) {
                    document.configuration().jsonProvider().setProperty(parent, entry.key(), value.get());
                    add(parent, entry.key());
                }
            }
        }

        void add(Object container, Object key) {
            keys.computeIfAbsent(container, _ -> new HashSet<>()).add(key);
        }

        boolean contains(Object container, Object key) {
            return keys.getOrDefault(container, Set.of()).contains(key);
        }

        boolean isEmpty() {
            return keys.isEmpty();
        }

    }

    private enum Scope {
        EXISTING, INSERTED, OMITTED
    }

    private enum Edit {
        KEEP, KEEP_ADDITION, REMOVE
    }

    private record InsertionEdits(Slots parents, Slots leaves, Slots omissions) {
        private Edit trim(Object container, Object key, Object value, Scope scope) {
            boolean newLeaf = leaves.contains(container, key);
            boolean newParent = parents.contains(container, key);
            // Only a new value can recreate an omitted array element. Existing indices may have shifted.
            boolean omitted = scope == Scope.OMITTED || ((container instanceof Map<?, ?> || scope == Scope.INSERTED)
                    && omissions.contains(container, key));
            if (omitted && (scope == Scope.INSERTED || newLeaf || newParent)) {
                return Edit.REMOVE;
            }
            Scope childScope = omitted ? Scope.OMITTED : newLeaf ? Scope.INSERTED : scope;
            boolean hasAddition = trimChildren(value, childScope);
            if (newLeaf || hasAddition) {
                return Edit.KEEP_ADDITION;
            }
            return newParent ? Edit.REMOVE : Edit.KEEP;
        }

        private boolean trimChildren(Object node, Scope scope) {
            return switch (node) {
                case Map<?, ?> map -> trimObject(map, scope);
                case List<?> list -> trimArray(list, scope);
                case null, default -> false;
            };
        }

        private boolean trimObject(Map<?, ?> object, Scope scope) {
            boolean keptAddition = false;
            var entries = object.entrySet().iterator();
            while (entries.hasNext()) {
                Map.Entry<?, ?> entry = entries.next();
                Edit edit = trim(object, entry.getKey(), entry.getValue(), scope);
                if (edit == Edit.REMOVE) {
                    entries.remove();
                }
                keptAddition |= edit == Edit.KEEP_ADDITION;
            }
            return keptAddition;
        }

        private boolean trimArray(List<?> array, Scope scope) {
            boolean keptAddition = false;
            for (int index = array.size() - 1; index >= 0; index--) {
                Edit edit = trim(array, index, array.get(index), scope);
                if (edit == Edit.REMOVE) {
                    array.remove(index);
                }
                keptAddition |= edit == Edit.KEEP_ADDITION;
            }
            return keptAddition;
        }
    }
}
