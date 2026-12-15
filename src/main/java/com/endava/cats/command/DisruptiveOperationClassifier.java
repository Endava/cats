package com.endava.cats.command;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.WordUtils;
import com.google.common.base.Splitter;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Identifies write operations likely to invalidate the active session or disrupt server availability
 * (e.g. logout, password change, token revocation, self-account deletion, or maintenance-mode toggles)
 * so wave execution can defer them until non-disruptive operations have been exercised.
 */
final class DisruptiveOperationClassifier {
    private static final Splitter PATH_SEGMENT_SPLITTER = Splitter.on('/').omitEmptyStrings();
    private static final Splitter SUB_TOKEN_SPLITTER = Splitter.on(Pattern.compile("[-_]+")).omitEmptyStrings();
    private static final Splitter FIELD_SEGMENT_SPLITTER = Splitter.on(Pattern.compile("[.#\\[\\]]+")).omitEmptyStrings();

    private static final Set<String> ANYWHERE_DISRUPTIVE_WRITE_SEGMENTS = Set.of(
            "logout", "signout", "logoff",
            "password", "passwd", "changepassword", "resetpassword",
            "revoke", "maintenance", "shutdown", "restart", "reboot");

    private static final Set<String> TERMINAL_DISRUPTIVE_WRITE_SEGMENTS = Set.of(
            "invalidate", "deactivate",
            "closeaccount", "deleteaccount", "unregister", "unsubscribe",
            "reset", "purge", "wipe", "truncate", "flush", "kill", "stop",
            "seal", "stepdown", "lock", "freeze", "suspend", "drain");

    private static final Set<String> SELF_OR_SESSION_DELETE_SEGMENTS = Set.of(
            "me", "self", "current", "whoami", "profile",
            "session", "sessions", "token", "tokens",
            "apikey", "apikeys", "account", "credential", "credentials");

    private static final Set<String> MAINTENANCE_TOGGLE_FIELDS = Set.of(
            "maintenancemode", "maintenanceenabled", "readonlymode", "readonlyenabled");

    private static final Set<String> MAINTENANCE_CHILD_FLAGS = Set.of("enabled", "active", "mode");

    private DisruptiveOperationClassifier() {
    }

    static boolean isDisruptive(FuzzingData data) {
        if (data == null || !isMutatingMethod(data.getMethod())) {
            return false;
        }
        return isDisruptivePath(data.getPath(), data.getMethod()) || hasMaintenanceToggleSchema(data);
    }

    private static boolean isMutatingMethod(HttpMethod method) {
        return method == HttpMethod.POST || method == HttpMethod.PUT
                || method == HttpMethod.PATCH || method == HttpMethod.DELETE;
    }

    private static boolean isDisruptivePath(String path, HttpMethod method) {
        List<String> rawStaticSegments = rawStaticSegments(path);
        if (rawStaticSegments.isEmpty()) {
            return false;
        }
        if (rawStaticSegments.stream().anyMatch(DisruptiveOperationClassifier::matchesAnywhereDisruptiveSegment)) {
            return true;
        }
        String lastSegment = WordUtils.normalizeAlphaNumeric(rawStaticSegments.getLast());
        if (TERMINAL_DISRUPTIVE_WRITE_SEGMENTS.contains(lastSegment)) {
            return true;
        }
        return method == HttpMethod.DELETE && SELF_OR_SESSION_DELETE_SEGMENTS.contains(lastSegment);
    }

    private static boolean matchesAnywhereDisruptiveSegment(String rawSegment) {
        String normalized = WordUtils.normalizeAlphaNumeric(rawSegment);
        if (ANYWHERE_DISRUPTIVE_WRITE_SEGMENTS.contains(normalized)) {
            return true;
        }
        return SUB_TOKEN_SPLITTER.splitToStream(rawSegment)
                .map(WordUtils::normalizeAlphaNumeric)
                .anyMatch(ANYWHERE_DISRUPTIVE_WRITE_SEGMENTS::contains);
    }

    private static List<String> rawStaticSegments(String path) {
        if (StringUtils.isBlank(path)) {
            return List.of();
        }
        return PATH_SEGMENT_SPLITTER.splitToStream(path)
                .filter(segment -> !segment.startsWith("{") || !segment.endsWith("}"))
                .filter(segment -> StringUtils.isNotBlank(WordUtils.normalizeAlphaNumeric(segment)))
                .toList();
    }

    private static boolean hasMaintenanceToggleSchema(FuzzingData data) {
        if (!HttpMethod.requiresBody(data.getMethod()) || data.getRequestPropertyTypes() == null) {
            return false;
        }
        return data.getRequestPropertyTypes().keySet().stream()
                .anyMatch(DisruptiveOperationClassifier::isMaintenanceToggleField);
    }

    private static boolean isMaintenanceToggleField(String fieldPath) {
        if (StringUtils.isBlank(fieldPath)) {
            return false;
        }
        boolean sawMaintenanceParent = false;
        for (String rawPart : FIELD_SEGMENT_SPLITTER.split(fieldPath)) {
            String normalized = WordUtils.normalizeAlphaNumeric(rawPart);
            if (MAINTENANCE_TOGGLE_FIELDS.contains(normalized)) {
                return true;
            }
            if (sawMaintenanceParent && MAINTENANCE_CHILD_FLAGS.contains(normalized)) {
                return true;
            }
            sawMaintenanceParent = "maintenance".equals(normalized);
        }
        return false;
    }
}
