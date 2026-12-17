package com.endava.cats.report.problem;

import com.endava.cats.report.error.mask.GenericMasks;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the violation a response check reported in the result details, masked so that values which differ per test
 * (numbers, lengths, ids, UUIDs, timestamps) do not split one violation.
 */
final class Violations {
    private static final String VALIDATION_ERRORS = "Validation errors:";
    private static final String TRUNCATED_ERRORS_PREFIX = "... and ";
    private static final Pattern ACTUAL_VALUE = Pattern.compile("actual \\[([^\\]]*)]");
    private static final Pattern JSON_PATH_SEPARATOR = Pattern.compile(";\\s*(?=\\$|[.]{3}\\s+and\\s+\\d+\\s+more)");
    private static final Pattern VALIDATION_SEPARATOR = Pattern.compile(";\\s*");
    private static final int MAX_LENGTH = 160;

    private Violations() {
    }

    /**
     * Returns the masked violation of a response check: the actual value it reported (e.g. the content type), or else
     * the masked details.
     *
     * @param resultDetails the result details of a test
     * @return the masked violation
     */
    static String of(String resultDetails) {
        String details = StringUtils.defaultString(resultDetails);
        return masked(actualValue(details).orElse(details));
    }

    /**
     * Returns the masked validator messages of a schema mismatch.
     *
     * @param resultDetails the result details of a test
     * @return the masked validator messages, or the masked details when there are none
     */
    static String validatorMessages(String resultDetails) {
        String details = StringUtils.defaultString(resultDetails);
        return masked(details.contains(VALIDATION_ERRORS) ? StringUtils.substringAfterLast(details, VALIDATION_ERRORS) : details);
    }

    /**
     * Splits joined schema validator errors into individual masked, deduplicated violations before abbreviating,
     * so repeated array-item failures collapse into one violation and later violations are not truncated away.
     *
     * @param resultDetails the result details of a test
     * @return the distinct masked violations
     */
    static List<String> validatorMessageList(String resultDetails) {
        String details = StringUtils.defaultString(resultDetails);
        String raw = details.contains(VALIDATION_ERRORS) ? StringUtils.substringAfterLast(details, VALIDATION_ERRORS) : details;
        if (StringUtils.isBlank(raw)) {
            return List.of();
        }
        Pattern separator = raw.trim().startsWith("$") ? JSON_PATH_SEPARATOR : VALIDATION_SEPARATOR;
        return Arrays.stream(separator.split(raw))
                .map(String::trim)
                .filter(StringUtils::isNotBlank)
                .filter(part -> !part.startsWith(TRUNCATED_ERRORS_PREFIX))
                .map(Violations::masked)
                .distinct()
                .toList();
    }

    private static Optional<String> actualValue(String details) {
        Matcher matcher = ACTUAL_VALUE.matcher(details);
        return matcher.find() ? Optional.of(StringUtils.substringBefore(matcher.group(1), ";").trim()) : Optional.empty();
    }

    private static String masked(String text) {
        return StringUtils.abbreviate(GenericMasks.normalizeErrorMessage(text.trim()), MAX_LENGTH);
    }
}
