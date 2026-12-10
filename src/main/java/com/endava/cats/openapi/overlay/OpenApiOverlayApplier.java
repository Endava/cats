package com.endava.cats.openapi.overlay;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.InvalidPathException;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.JacksonJsonNodeJsonProvider;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Applies OpenAPI Overlay 1.0/1.1 documents ({@code overlay}, {@code info}, {@code actions}) onto a parsed
 * OpenAPI Jackson {@link JsonNode} tree using RFC 9535 / Jayway JSONPath targeting.
 */
public final class OpenApiOverlayApplier {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(OpenApiOverlayApplier.class);
    private static final Pattern SUPPORTED_OVERLAY_VERSION = Pattern.compile("^1\\.[01](\\.\\d+)?$");
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final Configuration PATH_LIST_CONFIG = Configuration.builder()
            .jsonProvider(new JacksonJsonNodeJsonProvider())
            .mappingProvider(new JacksonMappingProvider())
            .options(Option.AS_PATH_LIST, Option.SUPPRESS_EXCEPTIONS)
            .build();

    private OpenApiOverlayApplier() {
    }

    /**
     * Applies all supplied overlay files in order onto a deep copy of {@code baseDocument}.
     *
     * @param baseDocument the parsed OpenAPI document root
     * @param overlays     overlay YAML/JSON files to apply sequentially
     * @param strict       when {@code true}, throw {@link CatsUsageException} if any action target matches zero nodes
     * @return the updated document and application summary statistics
     */
    public static OverlayApplyResult apply(JsonNode baseDocument, List<File> overlays, boolean strict) {
        if (baseDocument == null || !baseDocument.isObject()) {
            throw new CatsUsageException("Cannot apply OpenAPI overlays to an empty or non-object OpenAPI document");
        }
        if (overlays == null || overlays.isEmpty()) {
            return new OverlayApplyResult(baseDocument, 0, 0, 0, List.of());
        }
        JsonNode working = baseDocument.deepCopy();
        int totalActions = 0;
        int totalTargets = 0;
        List<String> zeroMatchWarnings = new ArrayList<>();
        for (File overlayFile : overlays) {
            SingleOverlayOutcome outcome = applyOverlayFile(working, overlayFile, strict);
            working = outcome.document();
            totalActions += outcome.actionsProcessed();
            totalTargets += outcome.targetsMatched();
            zeroMatchWarnings.addAll(outcome.zeroMatchWarnings());
        }
        return new OverlayApplyResult(working, overlays.size(), totalActions, totalTargets, zeroMatchWarnings);
    }

    private record SingleOverlayOutcome(JsonNode document, int actionsProcessed, int targetsMatched,
                                        List<String> zeroMatchWarnings) {
    }

    private static SingleOverlayOutcome applyOverlayFile(JsonNode document, File overlayFile, boolean strict) {
        JsonNode overlayRoot = parseAndValidateOverlay(overlayFile);
        boolean overlay11 = overlayRoot.get("overlay").asText().trim().startsWith("1.1");
        JsonNode actionsNode = overlayRoot.get("actions");
        int actionCount = actionsNode.size();
        int targetsMatched = 0;
        List<String> warnings = new ArrayList<>();
        JsonNode current = document;
        for (int index = 0; index < actionCount; index++) {
            ActionOutcome outcome = applyAction(current, actionsNode.get(index), index, overlayFile.getName(), overlay11, strict);
            current = outcome.document();
            targetsMatched += outcome.matchedCount();
            if (outcome.warning() != null) {
                warnings.add(outcome.warning());
            }
        }
        LOGGER.config("Applied overlay {} ({} actions, {} targets updated)",
                overlayFile.getName(), actionCount, targetsMatched);
        return new SingleOverlayOutcome(current, actionCount, targetsMatched, warnings);
    }

    private static JsonNode parseAndValidateOverlay(File overlayFile) {
        if (overlayFile == null || !overlayFile.isFile()) {
            throw new CatsUsageException("OpenAPI overlay file not found: " + overlayFile);
        }
        JsonNode root = readTree(overlayFile);
        if (root == null || !root.isObject()) {
            throw new CatsUsageException("Invalid OpenAPI overlay in %s: root must be a YAML/JSON object".formatted(overlayFile));
        }
        validateOverlayVersion(root, overlayFile);
        validateActionsList(root, overlayFile);
        return root;
    }

    private static JsonNode readTree(File overlayFile) {
        try {
            String content = Files.readString(overlayFile.toPath(), StandardCharsets.UTF_8);
            if (StringUtils.isBlank(content)) {
                throw new CatsUsageException("OpenAPI overlay file is empty: " + overlayFile);
            }
            ObjectMapper mapper = content.stripLeading().startsWith("{") ? JSON_MAPPER : YAML_MAPPER;
            return mapper.readTree(content);
        } catch (IOException e) {
            throw new CatsUsageException("Failed to parse OpenAPI overlay %s: %s".formatted(overlayFile, e.getMessage()), e);
        }
    }

    private static void validateOverlayVersion(JsonNode root, File overlayFile) {
        JsonNode versionNode = root.get("overlay");
        if (versionNode == null || !versionNode.isTextual()
                || !SUPPORTED_OVERLAY_VERSION.matcher(versionNode.asText().trim()).matches()) {
            String found = versionNode == null ? "missing" : versionNode.asText();
            throw new CatsUsageException(
                    "Invalid OpenAPI overlay in %s: unsupported or missing 'overlay' version '%s' (expected 1.0.x or 1.1.x)"
                            .formatted(overlayFile, found));
        }
    }

    private static void validateActionsList(JsonNode root, File overlayFile) {
        boolean overlay11 = root.get("overlay").asText().trim().startsWith("1.1");
        JsonNode actionsNode = root.get("actions");
        if (actionsNode == null || !actionsNode.isArray()) {
            throw new CatsUsageException("Invalid OpenAPI overlay in %s: 'actions' must be a YAML/JSON array".formatted(overlayFile));
        }
        for (int i = 0; i < actionsNode.size(); i++) {
            validateActionObject(actionsNode.get(i), i, overlayFile, overlay11);
        }
    }

    private static void validateActionObject(JsonNode action, int index, File overlayFile, boolean overlay11) {
        if (action == null || !action.isObject()) {
            throw new CatsUsageException("Invalid OpenAPI overlay in %s: action[%d] must be an object".formatted(overlayFile, index));
        }
        JsonNode targetNode = action.get("target");
        if (targetNode == null || !targetNode.isTextual() || StringUtils.isBlank(targetNode.asText())) {
            throw new CatsUsageException("Invalid OpenAPI overlay in %s: action[%d] requires a non-empty string 'target'".formatted(overlayFile, index));
        }
        JsonNode removeNode = action.get("remove");
        if (removeNode != null && !removeNode.isBoolean()) {
            throw new CatsUsageException("Invalid OpenAPI overlay in %s: action[%d] 'remove' must be boolean".formatted(overlayFile, index));
        }
        boolean isRemove = removeNode != null && removeNode.asBoolean();
        boolean hasUpdate = action.has("update");
        boolean hasCopy = action.has("copy");
        if (hasCopy) {
            validateCopyField(action.get("copy"), index, overlayFile, overlay11, isRemove, hasUpdate);
        }
        if (!isRemove && !hasUpdate && !hasCopy) {
            throw new CatsUsageException(
                    "Invalid OpenAPI overlay in %s: action[%d] must specify 'update', 'copy' (1.1), or 'remove: true'"
                            .formatted(overlayFile, index));
        }
    }

    private static void validateCopyField(JsonNode copyNode, int index, File overlayFile,
                                          boolean overlay11, boolean isRemove, boolean hasUpdate) {
        if (!overlay11) {
            throw new CatsUsageException(
                    "Invalid OpenAPI overlay in %s: action[%d] uses 'copy' which requires overlay version 1.1.x"
                            .formatted(overlayFile, index));
        }
        if (copyNode == null || !copyNode.isTextual() || StringUtils.isBlank(copyNode.asText())) {
            throw new CatsUsageException(
                    "Invalid OpenAPI overlay in %s: action[%d] 'copy' must be a non-empty JSONPath string"
                            .formatted(overlayFile, index));
        }
        if (!isRemove && hasUpdate) {
            throw new CatsUsageException(
                    "Invalid OpenAPI overlay in %s: action[%d] cannot specify both 'copy' and 'update'"
                            .formatted(overlayFile, index));
        }
    }

    private record ActionOutcome(JsonNode document, int matchedCount, String warning) {
    }

    private static ActionOutcome applyAction(JsonNode document, JsonNode action, int actionIndex,
                                             String overlayName, boolean overlay11, boolean strict) {
        String target = action.get("target").asText();
        List<CanonicalJsonPath> matchedPaths = evaluateTargetPaths(document, target, actionIndex, overlayName);
        if (matchedPaths.isEmpty()) {
            String warning = "Overlay %s action[%d] matched 0 nodes for target: %s".formatted(overlayName, actionIndex, target);
            if (strict) {
                throw new CatsUsageException(warning);
            }
            LOGGER.warning(warning);
            return new ActionOutcome(document, 0, warning);
        }
        if (action.path("remove").asBoolean(false)) {
            int removed = applyRemovals(document, matchedPaths);
            return new ActionOutcome(document, removed, null);
        }
        if (overlay11 && action.has("copy")) {
            return applyCopyAction(document, matchedPaths, action.get("copy").asText(), actionIndex, overlayName, strict);
        }
        JsonNode updated = applyUpdates(document, matchedPaths, action.get("update"));
        return new ActionOutcome(updated, matchedPaths.size(), null);
    }

    private static ActionOutcome applyCopyAction(JsonNode document, List<CanonicalJsonPath> targetPaths,
                                                 String copySource, int actionIndex, String overlayName, boolean strict) {
        List<CanonicalJsonPath> sourcePaths = evaluateTargetPaths(document, copySource, actionIndex, overlayName);
        if (sourcePaths.isEmpty()) {
            String warning = "Overlay %s action[%d] 'copy' source matched 0 nodes: %s".formatted(overlayName, actionIndex, copySource);
            if (strict) {
                throw new CatsUsageException(warning);
            }
            LOGGER.warning(warning);
            return new ActionOutcome(document, 0, warning);
        }
        if (sourcePaths.size() > 1) {
            throw new CatsUsageException(
                    "Overlay %s action[%d] 'copy' source matched %d nodes (expected a single node): %s"
                            .formatted(overlayName, actionIndex, sourcePaths.size(), copySource));
        }
        JsonNode sourceNode = sourcePaths.getFirst().resolve(document)
                .orElseThrow(() -> new CatsUsageException("Overlay %s action[%d] could not resolve 'copy' source: %s"
                        .formatted(overlayName, actionIndex, copySource)));
        JsonNode updated = applyUpdates(document, targetPaths, sourceNode.deepCopy());
        return new ActionOutcome(updated, targetPaths.size(), null);
    }

    private static List<CanonicalJsonPath> evaluateTargetPaths(JsonNode document, String target,
                                                               int actionIndex, String overlayName) {
        JsonPath compiled = compileJsonPath(target, actionIndex, overlayName);
        JsonNode result = JsonPath.using(PATH_LIST_CONFIG).parse(document).read(compiled);
        if (result == null || !result.isArray()) {
            return List.of();
        }
        List<CanonicalJsonPath> paths = new ArrayList<>(result.size());
        result.forEach(item -> paths.add(CanonicalJsonPath.parse(item.asText())));
        return paths;
    }

    private static JsonPath compileJsonPath(String target, int actionIndex, String overlayName) {
        try {
            return JsonPath.compile(target);
        } catch (InvalidPathException e) {
            throw new CatsUsageException(
                    "Invalid JSONPath in overlay %s action[%d] ('%s'): %s".formatted(overlayName, actionIndex, target, e.getMessage()), e);
        }
    }

    private static int applyRemovals(JsonNode root, List<CanonicalJsonPath> matchedPaths) {
        List<CanonicalJsonPath> ordered = matchedPaths.stream()
                .filter(path -> !path.isRoot())
                .sorted(removalOrder())
                .toList();
        int removed = 0;
        for (CanonicalJsonPath path : ordered) {
            if (removeSingleTarget(root, path)) {
                removed++;
            }
        }
        return removed;
    }

    private static Comparator<CanonicalJsonPath> removalOrder() {
        return Comparator.comparing(CanonicalJsonPath::parentPathKey)
                .thenComparing((a, b) -> Integer.compare(indexOrMinusOne(b), indexOrMinusOne(a)));
    }

    private static int indexOrMinusOne(CanonicalJsonPath path) {
        return path.lastSegment()
                .filter(CanonicalJsonPath.IndexSegment.class::isInstance)
                .map(s -> ((CanonicalJsonPath.IndexSegment) s).index())
                .orElse(-1);
    }

    private static boolean removeSingleTarget(JsonNode root, CanonicalJsonPath path) {
        JsonNode parent = path.resolveParent(root).orElse(null);
        CanonicalJsonPath.Segment last = path.lastSegment().orElse(null);
        if (parent instanceof ObjectNode obj && last instanceof CanonicalJsonPath.PropertySegment(String name)) {
            return obj.remove(name) != null;
        }
        if (parent instanceof ArrayNode arr && last instanceof CanonicalJsonPath.IndexSegment(int index)
                && index >= 0 && index < arr.size()) {
            arr.remove(index);
            return true;
        }
        return false;
    }

    private static JsonNode applyUpdates(JsonNode root, List<CanonicalJsonPath> matchedPaths, JsonNode updateNode) {
        JsonNode currentRoot = root;
        for (CanonicalJsonPath path : matchedPaths) {
            currentRoot = applySingleUpdate(currentRoot, path, updateNode);
        }
        return currentRoot;
    }

    private static JsonNode applySingleUpdate(JsonNode root, CanonicalJsonPath path, JsonNode updateNode) {
        if (path.isRoot()) {
            return mergeOrReplace(root, updateNode);
        }
        JsonNode existing = path.resolve(root).orElse(null);
        if (existing instanceof ObjectNode targetObj && updateNode instanceof ObjectNode updateObj) {
            deepMergeObjects(targetObj, updateObj);
            return root;
        }
        if (existing instanceof ArrayNode targetArr) {
            appendToArray(targetArr, updateNode);
            return root;
        }
        replaceInParent(root, path, updateNode.deepCopy());
        return root;
    }

    private static JsonNode mergeOrReplace(JsonNode existing, JsonNode updateNode) {
        if (existing instanceof ObjectNode targetObj && updateNode instanceof ObjectNode updateObj) {
            deepMergeObjects(targetObj, updateObj);
            return targetObj;
        }
        if (existing instanceof ArrayNode targetArr) {
            appendToArray(targetArr, updateNode);
            return targetArr;
        }
        return updateNode.deepCopy();
    }

    private static void deepMergeObjects(ObjectNode target, ObjectNode update) {
        update.properties().forEach(entry -> {
            String key = entry.getKey();
            JsonNode updateValue = entry.getValue();
            JsonNode existingValue = target.get(key);
            switch (existingValue) {
                case ObjectNode existingObj when updateValue instanceof ObjectNode updateObj ->
                        deepMergeObjects(existingObj, updateObj);
                case ArrayNode existingArr when updateValue instanceof ArrayNode updateArr ->
                        appendToArray(existingArr, updateArr);
                case null, default -> target.set(key, updateValue.deepCopy());
            }
        });
    }

    private static void appendToArray(ArrayNode target, JsonNode update) {
        if (update instanceof ArrayNode updateArray) {
            updateArray.forEach(item -> target.add(item.deepCopy()));
        } else {
            target.add(update.deepCopy());
        }
    }

    private static void replaceInParent(JsonNode root, CanonicalJsonPath path, JsonNode replacement) {
        JsonNode parent = path.resolveParent(root).orElse(null);
        CanonicalJsonPath.Segment last = path.lastSegment().orElse(null);
        if (parent instanceof ObjectNode obj && last instanceof CanonicalJsonPath.PropertySegment(String name)) {
            obj.set(name, replacement);
        } else if (parent instanceof ArrayNode arr && last instanceof CanonicalJsonPath.IndexSegment(int index)
                && index >= 0 && index < arr.size()) {
            arr.set(index, replacement);
        }
    }
}
