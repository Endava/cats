package com.endava.cats.io;

import com.endava.cats.util.JsonUtils;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.InvalidPathException;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.JsonPathException;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.JsonSmartJsonProvider;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/** Reapplies omissions to proposed map entries using the array positions each omission originally saw. */
final class RefDataOmissions {
    private record Omission(String field, List<ArrayRemoval> removals) {
    }

    private record ArrayRemoval(List<Object> path, int remainingSize, List<Integer> indices) {
        private Optional<List<?>> resolve(Object root, BiPredicate<Object, Object> isNewSlot) {
            Object value = root;
            for (Object key : path) {
                if (isNewSlot.test(value, key)) {
                    return Optional.empty();
                }
                value = childAt(value, key);
            }
            return value instanceof List<?> list && list.size() == remainingSize ? Optional.of(list) : Optional.empty();
        }

        private static Object childAt(Object container, Object key) {
            if (container instanceof Map<?, ?> map) {
                return map.get(key);
            }
            return container instanceof List<?> list && key instanceof Integer index && index < list.size()
                    ? list.get(index) : null;
        }
    }

    private record ArrayRewind(List<?> array, List<Integer> indices) {
        private void restorePositions() {
            // Null placeholders restore the earlier positions for selector evaluation.
            indices.reversed().forEach(index -> array.add(index, null));
        }

        private void undo() {
            indices.forEach(index -> array.remove(index.intValue()));
        }
    }

    private final List<Omission> history = new ArrayList<>();

    String omit(String payload, String target, String field) {
        String path = RefDataPath.escapeWhitespaceKeys(target);
        if (StringUtils.isNotBlank(payload) && path.endsWith("]")) {
            return omitWithArrayTracking(payload, path, field);
        }
        history.add(new Omission(field, List.of()));
        return JsonUtils.deleteNode(payload, path);
    }

    private String omitWithArrayTracking(String payload, String path, String field) {
        ArrayRemovalProvider provider = new ArrayRemovalProvider();
        try {
            DocumentContext document = JsonPath.using(Configuration.defaultConfiguration().jsonProvider(provider)).parse(payload);
            document.delete(JsonUtils.sanitizeToJsonPath(path));
            history.add(new Omission(field, provider.removalsIn(document.json())));
            return document.jsonString();
        } catch (InvalidPathException _) {
            history.add(new Omission(field, List.of()));
            return JsonUtils.deleteNode(payload, path);
        }
    }

    void collect(Object root, BiPredicate<Object, Object> isNewSlot, BiConsumer<Object, Object> slots) {
        if (history.isEmpty()) {
            return;
        }
        Configuration configuration = Configuration.builder().options(Option.SUPPRESS_EXCEPTIONS)
                .jsonProvider(new OmissionProvider(slots)).build();
        DocumentContext document = JsonPath.using(configuration).parse(root);
        List<ArrayRewind> rewinds = new ArrayList<>();
        try {
            for (Omission omission : history.reversed()) {
                rewind(root, omission, isNewSlot, rewinds);
                collectSlots(document, omission.field());
            }
        } finally {
            for (ArrayRewind rewind : rewinds.reversed()) {
                rewind.undo();
            }
        }
    }

    private static void rewind(Object root, Omission omission, BiPredicate<Object, Object> isNewSlot, List<ArrayRewind> rewinds) {
        // Resolve every array against the same post-omission shape before shifting any parent array.
        List<ArrayRewind> step = new ArrayList<>();
        for (ArrayRemoval removal : omission.removals()) {
            removal.resolve(root, isNewSlot).ifPresent(array -> step.add(new ArrayRewind(array, removal.indices())));
        }
        step.forEach(ArrayRewind::restorePositions);
        rewinds.addAll(step);
    }

    private static void collectSlots(DocumentContext document, String field) {
        try {
            document.delete(RefDataPath.selector(document.json(), field));
        } catch (JsonPathException _) {
            // An invalid selector has no matching slots.
        }
    }

    private static final class ArrayRemovalProvider extends JsonSmartJsonProvider {
        private final IdentityHashMap<Object, List<Integer>> removed = new IdentityHashMap<>();

        @Override
        public void removeProperty(Object container, Object key) {
            super.removeProperty(container, key);
            if (container instanceof List<?> && key instanceof Integer index) {
                removed.computeIfAbsent(container, _ -> new ArrayList<>()).add(index);
            }
        }

        private List<ArrayRemoval> removalsIn(Object root) {
            List<ArrayRemoval> removals = new ArrayList<>();
            if (!removed.isEmpty()) {
                collect(root, new ArrayList<>(), removals);
            }
            return removals;
        }

        private void collect(Object node, List<Object> path, List<ArrayRemoval> removals) {
            switch (node) {
                case List<?> array -> {
                    if (removed.containsKey(array)) {
                        removals.add(new ArrayRemoval(List.copyOf(path), array.size(), removed.get(array)));
                    }
                    for (int index = 0; index < array.size(); index++) {
                        collectChild(array.get(index), index, path, removals);
                    }
                }
                case Map<?, ?> object -> object.forEach((key, child) -> collectChild(child, key, path, removals));
                case null, default -> {
                    // Primitives and null cannot contain removed array elements.
                }
            }
        }

        private void collectChild(Object node, Object key, List<Object> path, List<ArrayRemoval> removals) {
            path.add(key);
            collect(node, path, removals);
            path.removeLast();
        }
    }

    private static final class OmissionProvider extends JsonSmartJsonProvider {
        private final BiConsumer<Object, Object> slots;

        private OmissionProvider(BiConsumer<Object, Object> slots) {
            this.slots = slots;
        }

        @Override
        public void removeProperty(Object container, Object key) {
            slots.accept(container, key);
        }
    }
}
