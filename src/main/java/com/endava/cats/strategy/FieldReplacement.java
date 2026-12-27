package com.endava.cats.strategy;

import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.FuzzingResult;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.WordUtils;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import net.minidev.json.JSONArray;
import org.apache.commons.lang3.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Replaces a field in an already parsed document, so that several fields can be replaced without parsing the document again.
 *
 * @param field               the field to be replaced
 * @param strategy            the strategy producing the new value
 * @param mergeFuzzing        whether to merge the fuzzed value with the valid value
 * @param preserveStringValue whether strings are kept as they are instead of being read as JSON
 */
public record FieldReplacement(String field, FuzzingStrategy strategy, boolean mergeFuzzing, boolean preserveStringValue) {

    /**
     * Replaces the field in a JSON payload, unless its fuzzed value must be kept.
     *
     * @param payload the JSON payload
     * @return the changed payload and the value of the field, or an empty result for blank payloads
     */
    public FuzzingResult replaceIn(String payload) {
        if (StringUtils.isBlank(payload)) {
            return FuzzingResult.empty();
        }
        DocumentContext document = JsonPath.parse(payload);
        if (keepsOldValue(document)) {
            return new FuzzingResult(payload, readOldValue(document));
        }
        Object newValue = applyTo(document);
        return new FuzzingResult(document.jsonString(), newValue);
    }

    /**
     * Replaces the field, unless its fuzzed value must be kept.
     *
     * @param document the document to change
     * @return true if the content of the document is different
     */
    public boolean replaceIn(DocumentContext document) {
        if (keepsOldValue(document)) {
            return false;
        }
        String path = JsonUtils.sanitizeToJsonPath(writePath(document));
        String before = snapshot(document, path);
        applyTo(document);
        return !before.equals(snapshot(document, path));
    }

    private static String snapshot(DocumentContext document, String path) {
        return document.configuration().jsonProvider().toJson(Collections.singletonList(document.read(path)));
    }

    private boolean isRootArrayItem(DocumentContext document) {
        return document.json() instanceof List<?> && !CatsUtil.isRootArray(field);
    }

    private String readPath(DocumentContext document) {
        return isRootArrayItem(document) ? JsonUtils.FIRST_ELEMENT_FROM_ROOT_ARRAY + field : field;
    }

    private String writePath(DocumentContext document) {
        return isRootArrayItem(document) ? JsonUtils.ALL_ELEMENTS_ROOT_ARRAY + field : field;
    }

    private Object readOldValue(DocumentContext document) {
        return document.read(JsonUtils.sanitizeToJsonPath(readPath(document)));
    }

    private boolean keepsOldValue(DocumentContext document) {
        return mergeFuzzing && (CatsDSLWords.isFileReference(strategy.getData())
                || shouldPreserveFuzzedStructuralValue(readOldValue(document), strategy.getData()));
    }

    private Object applyTo(DocumentContext document) {
        String readPath = readPath(document);
        String writePath = writePath(document);
        Object oldValue = readOldValue(document);
        if (oldValue instanceof JSONArray && !readPath.contains("[*]")) {
            oldValue = document.read(JsonUtils.sanitizeToJsonPath("$." + readPath + "[0]"));
            writePath = "$." + writePath + "[*]";
        }
        Object newValue = newValue(oldValue);
        CatsUtil.replaceOldValueWithNewOne(writePath, document, newValue, preserveStringValue);
        return newValue;
    }

    private Object newValue(Object oldValue) {
        Object processed = strategy.process(oldValue);
        if (!mergeFuzzing) {
            return processed;
        }
        Object fuzzed = oldValue instanceof Number || oldValue instanceof Boolean ? oldValue : WordUtils.nullOrValueOf(oldValue);
        return FuzzingStrategy.mergeFuzzing(fuzzed, strategy.getData());
    }

    private static boolean shouldPreserveFuzzedStructuralValue(Object oldValue, Object replacementData) {
        if (oldValue instanceof Map<?, ?>) {
            return true;
        }
        if (oldValue instanceof List<?> list) {
            return list.isEmpty()
                    || replacementData instanceof List<?>
                    || replacementData instanceof Map<?, ?>
                    || list.stream().anyMatch(item -> item == null || item instanceof Map<?, ?> || item instanceof List<?>)
                    || list.stream().distinct().count() > 1;
        }
        return false;
    }
}
