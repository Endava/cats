package com.endava.cats.openapi.stats;

import io.swagger.v3.oas.models.parameters.Parameter;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class StatsVersionEvidence {
    private static final Pattern PATH_VERSION = Pattern.compile("(?i)(?:v|version)\\d+(?:\\.\\d+){0,2}");
    private static final Pattern MEDIA_PARAM_VERSION = Pattern.compile("(?i);\\s*(?:v|version)\\s*=\\s*\"?([\\w.-]+)");
    private static final Pattern MEDIA_SUBTYPE_VERSION = Pattern.compile("(?i)[.+-](v\\d[\\d.]*)(?=[+;]|$)");
    private static final Set<String> VERSION_HEADERS = Set.of("api-version", "x-api-version", "accept-version", "x-version");
    private static final Set<String> VERSION_QUERY = Set.of("api-version", "api_version", "apiversion");

    private StatsVersionEvidence() {
    }

    static Map<String, Set<String>> collect(StatsInventory inventory) {
        return new TreeMap<>(Map.of("pathSegments", segments(inventory.paths().stream().map(op -> op.site().name())),
                "serverSegments", segments(inventory.servers().stream().map(StatsVersionEvidence::serverPath)),
                "mediaTypes", mediaVersions(inventory),
                "headerNames", parameters(inventory, "header", VERSION_HEADERS),
                "queryNames", parameters(inventory, "query", VERSION_QUERY)));
    }

    static Set<String> labels(StatsInventory inventory) {
        var evidence = collect(inventory);
        Set<String> mediaTypes = evidence.remove("mediaTypes");
        var mediaVersions = mediaTypes.stream().flatMap(StatsVersionEvidence::extractMediaVersions);
        return StatsInventory.sorted(Stream.concat(evidence.values().stream().flatMap(Set::stream), mediaVersions));
    }

    private static Stream<String> extractMediaVersions(String media) {
        List<MatchResult> paramMatches = MEDIA_PARAM_VERSION.matcher(media).results().toList();
        Stream<String> subtypeVersions = MEDIA_SUBTYPE_VERSION.matcher(media).results()
                .filter(match -> isDottedVersion(match.group(1)))
                .filter(match -> paramMatches.stream().noneMatch(param -> overlaps(match, param)))
                .map(match -> match.group(1));
        return Stream.concat(paramMatches.stream().map(match -> match.group(1)), subtypeVersions);
    }

    private static boolean isDottedVersion(String token) {
        return !token.endsWith(".") && !token.contains("..");
    }

    private static boolean overlaps(MatchResult first, MatchResult second) {
        return first.start() < second.end() && second.start() < first.end();
    }

    private static Set<String> mediaVersions(StatsInventory inventory) {
        return StatsInventory.sorted(inventory.operations().stream().flatMap(op -> Stream.concat(op.consumes(), op.produces()))
                .filter(StatsVersionEvidence::hasMediaVersion));
    }

    private static boolean hasMediaVersion(String media) {
        return MEDIA_PARAM_VERSION.matcher(media).find()
                || MEDIA_SUBTYPE_VERSION.matcher(media).results().anyMatch(match -> isDottedVersion(match.group(1)));
    }

    private static Set<String> segments(Stream<String> paths) {
        return StatsInventory.sorted(paths.flatMap(path -> Arrays.stream(path.split("/", -1)))
                .filter(StatsVersionEvidence::isVersionSegment));
    }

    static boolean isVersionSegment(String value) {
        return PATH_VERSION.matcher(value).matches();
    }

    private static String serverPath(String url) {
        int authority = url.indexOf("://");
        if (authority < 0) {
            return url;
        }
        int pathStart = url.indexOf('/', authority + 3);
        return pathStart < 0 ? "" : url.substring(pathStart);
    }

    private static Set<String> parameters(StatsInventory inventory, String in, Set<String> names) {
        return StatsInventory.sorted(inventory.operations().stream().flatMap(op -> op.effective().parameters().stream())
                .filter(p -> in.equals(p.getIn())).map(Parameter::getName)
                .map(name -> name.toLowerCase(Locale.ROOT)).filter(names::contains));
    }
}
