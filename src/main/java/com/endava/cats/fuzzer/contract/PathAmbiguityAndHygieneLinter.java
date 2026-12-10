package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.servers.Server;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Linter
@Singleton
public class PathAmbiguityAndHygieneLinter extends BaseLinter {
    private static final Pattern TEMPLATE_VAR = Pattern.compile("\\{[^/]+}");
    private static final Pattern EMPTY_TEMPLATE = Pattern.compile("\\{\\s*}");

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    public PathAmbiguityAndHygieneLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check OpenAPI paths for identical/ambiguous templates, empty placeholders, embedded query strings, and trailing slashes");
        testCaseListener.addExpectedResult(log, "Paths must be unambiguous, free of empty placeholders or query strings, and avoid trailing slashes");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null || openAPI.getPaths() == null) {
            testCaseListener.skipTest(log, "No paths found in OpenAPI contract");
            return;
        }

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> paths = new ArrayList<>(openAPI.getPaths().keySet());

        inspectSinglePaths(paths, errors, warnings);
        detectIdenticalTemplates(paths, errors);
        detectAmbiguousTemplates(paths, errors);
        inspectServerTrailingSlashes(openAPI.getServers(), warnings);

        reportFindings(data, errors, warnings);
    }

    private void reportFindings(FuzzingData data, List<String> errors, List<String> warnings) {
        if (!errors.isEmpty()) {
            List<String> all = new ArrayList<>(errors);
            all.addAll(warnings);
            testCaseListener.reportResultError(log, data, "Invalid or ambiguous path templates detected", String.join("\n", all));
        } else if (!warnings.isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Path or server URL hygiene issues detected", String.join("\n", warnings));
        } else {
            testCaseListener.reportResultInfo(log, data, "All OpenAPI paths are unambiguous and well-formed");
        }
    }

    private static void inspectSinglePaths(List<String> paths, List<String> errors, List<String> warnings) {
        for (String path : paths) {
            if (EMPTY_TEMPLATE.matcher(path).find()) {
                errors.add("Path '%s' contains an empty template variable '{}'".formatted(path));
            }
            if (path.indexOf('?') >= 0) {
                errors.add("Path '%s' embeds a query string; declare query parameters using 'in: query' instead".formatted(path));
            }
            if (path.length() > 1 && path.endsWith("/")) {
                warnings.add("Path '%s' has a trailing slash".formatted(path));
            }
        }
    }

    private static void detectIdenticalTemplates(List<String> paths, List<String> errors) {
        Map<String, List<String>> normalizedToOriginals = new LinkedHashMap<>();
        for (String path : paths) {
            String normalized = normalizePath(path);
            normalizedToOriginals.computeIfAbsent(normalized, _ -> new ArrayList<>()).add(path);
        }
        normalizedToOriginals.values().stream()
                .filter(group -> group.size() > 1)
                .forEach(group -> errors.add("Identical path templates collide: %s".formatted(group)));
    }

    private static void detectAmbiguousTemplates(List<String> paths, List<String> errors) {
        Map<Integer, List<ParsedPath>> byDepth = new LinkedHashMap<>();
        for (String path : paths) {
            List<String> segments = splitSegments(path);
            if (!segments.isEmpty()) {
                byDepth.computeIfAbsent(segments.size(), _ -> new ArrayList<>()).add(new ParsedPath(path, segments));
            }
        }
        byDepth.values().forEach(group -> detectAmbiguousWithinDepth(group, errors));
    }

    private static void detectAmbiguousWithinDepth(List<ParsedPath> group, List<String> errors) {
        for (int i = 0; i < group.size(); i++) {
            for (int j = i + 1; j < group.size(); j++) {
                if (areMutuallyAmbiguous(group.get(i).segments(), group.get(j).segments())) {
                    errors.add("Ambiguous path templates '%s' and '%s' have mutually overlapping concrete and templated segments"
                            .formatted(group.get(i).path(), group.get(j).path()));
                }
            }
        }
    }

    private record ParsedPath(String path, List<String> segments) {
    }

    static boolean areMutuallyAmbiguous(List<String> first, List<String> second) {
        if (first.isEmpty() || first.size() != second.size()) {
            return false;
        }
        boolean firstMoreConcrete = false;
        boolean secondMoreConcrete = false;
        for (int i = 0; i < first.size(); i++) {
            boolean firstTpl = isTemplate(first.get(i));
            boolean secondTpl = isTemplate(second.get(i));
            if (!firstTpl && !secondTpl && !first.get(i).equals(second.get(i))) {
                return false;
            }
            firstMoreConcrete |= !firstTpl && secondTpl;
            secondMoreConcrete |= firstTpl && !secondTpl;
        }
        return firstMoreConcrete && secondMoreConcrete;
    }

    private static void inspectServerTrailingSlashes(List<Server> servers, List<String> warnings) {
        if (CatsUtil.isEmpty(servers)) {
            return;
        }
        for (Server server : servers) {
            if (server != null && StringUtils.isNotBlank(server.getUrl())
                    && server.getUrl().length() > 1 && server.getUrl().endsWith("/")) {
                warnings.add("Server URL '%s' has a trailing slash".formatted(server.getUrl()));
            }
        }
    }

    private static String normalizePath(String path) {
        String stripped = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int queryIdx = stripped.indexOf('?');
        String withoutQuery = queryIdx >= 0 ? stripped.substring(0, queryIdx) : stripped;
        return TEMPLATE_VAR.matcher(withoutQuery).replaceAll("{}");
    }

    private static List<String> splitSegments(String path) {
        int queryIdx = path.indexOf('?');
        String clean = queryIdx >= 0 ? path.substring(0, queryIdx) : path;
        String[] raw = clean.split("/", -1);
        List<String> segments = new ArrayList<>();
        for (String seg : raw) {
            if (!seg.isEmpty()) {
                segments.add(seg);
            }
        }
        return List.copyOf(segments);
    }

    private static boolean isTemplate(String segment) {
        return segment.startsWith("{") && segment.endsWith("}");
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "path-ambiguity-and-hygiene-linter";
    }

    @Override
    public String description() {
        return "detects identical or mutually ambiguous path templates, empty path placeholders, query strings embedded in paths, and trailing slashes on paths or servers";
    }
}
