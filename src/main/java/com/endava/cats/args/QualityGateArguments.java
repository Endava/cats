package com.endava.cats.args;

import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import picocli.CommandLine;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Holds arguments related to quality gates and exit code behavior.
 * Allows flexible control over when CATS should exit with error codes based on test results.
 */
@Singleton
@Getter
public class QualityGateArguments {
    private static final Set<String> ERROR_METRICS = Set.of("error", CatsResultFactory.ERRORS);
    private static final Set<String> WARN_METRICS = Set.of("warn", CatsResultFactory.WARNS, "warning", CatsResultFactory.WARNINGS);
    private static final Set<String> VALID_FAIL_ON_CONDITIONS = Set.of("error", "errors", "warn", "warns", "warning", "warnings");
    private static final Pattern QUALITY_GATE_PATTERN = Pattern.compile("(?i)^(error|errors|warn|warns|warning|warnings)\\s*([<>])\\s*(\\d+)$");
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(QualityGateArguments.class);

    @CommandLine.Option(names = {"--failOn"}, converter = FailOnConverter.class,
            description = "Comma-separated list of conditions that should cause CATS to exit with code 1. " +
                    "Valid values: @|bold error|@, @|bold warn|@. Default: @|bold error|@. " +
                    "Example: @|bold --failOn error,warn|@ will exit 1 on any error or warning")
    private String failOn;

    @CommandLine.Option(names = {"--qualityGate"}, converter = QualityGateConverter.class,
            description = "Comma-separated list of threshold conditions. Format: @|bold metric<threshold|@ or @|bold metric>threshold|@. " +
                    "Valid metrics: @|bold errors|@, @|bold warns|@, @|bold warnings|@. Thresholds must be non-negative integers. " +
                    "Example: @|bold --qualityGate \"errors<5,warns<20\"|@ will exit 1 if errors >= 5 or warns >= 20")
    private String qualityGate;

    @CommandLine.Option(names = {"--baseline"},
            description = "Path to a baseline cats-report directory or cats-summary-report.json file. " +
                    "Compares problem occurrences and fails on new or escalated errors; both reports must use the current problemKeyVersion.")
    @Setter
    private File baseline;

    @CommandLine.Option(names = {"--failOnNewWarnings"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "When --baseline is supplied, also fail the build if new warnings are introduced compared to the baseline. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    @Setter
    private boolean failOnNewWarnings;

    @CommandLine.Option(names = {"--failOnNewVariants"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "When --baseline is supplied, also fail the build on new server messages inside occurrences the baseline already had. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    @Setter
    private boolean failOnNewVariants;

    @CommandLine.Option(names = {"--failOnNotComparable"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "When --baseline is supplied, also fail the build on target occurrences that could not be assessed against the baseline. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    @Setter
    private boolean failOnNotComparable;

    @Setter
    private Boolean baselineRegressionDetected;

    private static CommandLine.TypeConversionException invalidQualityGate(String condition) {
        return new CommandLine.TypeConversionException("Invalid --qualityGate condition '" + condition.trim() +
                "'. Expected errors, warns, or warnings followed by < or > and a non-negative integer threshold");
    }

    public static final class FailOnConverter implements CommandLine.ITypeConverter<String> {
        @Override
        public String convert(String value) {
            validateFailOn(value);
            return value;
        }

        private static void validateFailOn(String value) {
            if (value == null || value.isBlank()) {
                return;
            }
            List<String> invalidConditions = Arrays.stream(value.split(",", -1))
                    .map(String::trim)
                    .map(condition -> condition.toLowerCase(Locale.ROOT))
                    .filter(condition -> !VALID_FAIL_ON_CONDITIONS.contains(condition))
                    .toList();
            if (!invalidConditions.isEmpty()) {
                throw new CommandLine.TypeConversionException("Invalid --failOn value '" + value + "'. Valid values: error, warn");
            }
        }
    }

    public static final class QualityGateConverter implements CommandLine.ITypeConverter<String> {
        @Override
        public String convert(String value) {
            validateQualityGate(value);
            return value;
        }

        private static void validateQualityGate(String value) {
            if (value == null || value.isBlank()) {
                return;
            }
            for (String condition : value.split(",", -1)) {
                Matcher matcher = QUALITY_GATE_PATTERN.matcher(condition.trim());
                if (!matcher.matches()) {
                    throw invalidQualityGate(condition);
                }
                try {
                    Long.parseLong(matcher.group(3));
                } catch (NumberFormatException _) {
                    throw invalidQualityGate(condition);
                }
            }
        }
    }

    /**
     * Returns whether new warning occurrences should fail baseline comparisons, either because
     * {@code --failOnNewWarnings} was set or because {@code --failOn} includes {@code warn}.
     *
     * @return {@code true} if new warnings should fail baseline comparison
     */
    public boolean isFailOnNewWarnings() {
        return failOnNewWarnings || isFailOnWarningsConfigured();
    }

    private String baselineGateDescription() {
        String findings = isFailOnNewWarnings() ? "new errors or warnings" : "new errors";
        String extras = Stream.of(
                        failOnNewVariants ? "new variants" : null,
                        failOnNotComparable ? "not comparable" : null)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" and "));
        return " (fail on %s%s)".formatted(findings, extras.isEmpty() ? "" : ", including " + extras);
    }

    private boolean isFailOnWarningsConfigured() {
        return failOn != null && Arrays.stream(failOn.split(",", -1))
                .map(String::trim)
                .map(s -> s.toLowerCase(Locale.ROOT))
                .anyMatch(WARN_METRICS::contains);
    }

    /**
     * Evaluates whether CATS should exit with an error code based on the configured quality gates.
     *
     * @param errors   the number of errors reported
     * @param warnings the number of warnings reported
     * @return true if quality gate is violated (should exit with error), false otherwise
     */
    public boolean shouldFailBuild(long errors, long warnings) {
        boolean hasQualityGate = qualityGate != null && !qualityGate.trim().isEmpty();
        if (hasQualityGate && baselineRegressionDetected != null) {
            return evaluateQualityGate(errors, warnings) || baselineRegressionDetected;
        }
        if (hasQualityGate) {
            return evaluateQualityGate(errors, warnings);
        }

        if (baselineRegressionDetected != null) {
            return baselineRegressionDetected;
        }

        // Fall back to failOn behavior
        if (failOn != null && !failOn.trim().isEmpty()) {
            return evaluateFailOn(errors, warnings);
        }

        // Default behavior: fail on any error
        return errors > 0;
    }

    /**
     * Evaluates the --failOn argument.
     *
     * @param errors   the number of errors
     * @param warnings the number of warnings
     * @return true if should fail based on failOn conditions
     */
    private boolean evaluateFailOn(long errors, long warnings) {
        List<String> conditions = Arrays.stream(failOn.split(","))
                .map(String::trim)
                .map(s -> s.toLowerCase(Locale.ROOT))
                .toList();

        boolean failOnError = conditions.stream().anyMatch(ERROR_METRICS::contains);
        boolean failOnWarn = conditions.stream().anyMatch(WARN_METRICS::contains);

        if (failOnError && errors > 0) {
            logger.debug("Failing build due to {} errors (--failOn error)", errors);
            return true;
        }

        if (failOnWarn && warnings > 0) {
            logger.debug("Failing build due to {} warnings (--failOn warn)", warnings);
            return true;
        }

        return false;
    }

    /**
     * Evaluates the --qualityGate argument.
     *
     * @param errors   the number of errors
     * @param warnings the number of warnings
     * @return true if any quality gate threshold is violated
     */
    private boolean evaluateQualityGate(long errors, long warnings) {
        Map<String, Long> metrics = new HashMap<>();
        ERROR_METRICS.forEach(key -> metrics.put(key, errors));
        WARN_METRICS.forEach(key -> metrics.put(key, warnings));

        List<String> gates = Arrays.stream(qualityGate.split(","))
                .map(String::trim)
                .toList();

        for (String gate : gates) {
            if (evaluateSingleGate(gate, metrics)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Evaluates a single quality gate condition.
     *
     * @param gate    the gate condition (e.g., "errors<5" or "warns>10")
     * @param metrics the current metric values
     * @return true if the gate is violated
     */
    private boolean evaluateSingleGate(String gate, Map<String, Long> metrics) {
        // Parse gate: metric<threshold or metric>threshold
        Matcher matcher = QUALITY_GATE_PATTERN.matcher(gate.trim());
        if (!matcher.matches()) {
            throw invalidQualityGate(gate);
        }
        String metric = matcher.group(1).toLowerCase(Locale.ROOT);
        String operator = matcher.group(2);
        long threshold = Long.parseLong(matcher.group(3));
        long actualValue = metrics.get(metric);

        boolean violated = switch (operator) {
            case "<" -> actualValue >= threshold; // Fail if actual >= threshold (want actual < threshold)
            case ">" -> actualValue <= threshold; // Fail if actual <= threshold (want actual > threshold)
            default -> throw new IllegalStateException("Unsupported quality gate operator: " + operator);
        };

        if (violated) {
            logger.debug("Quality gate violated: {} (actual: {}, threshold: {}, operator: {})",
                    gate, actualValue, threshold, operator);
        }

        return violated;
    }

    /**
     * Gets a human-readable description of the configured quality gates.
     *
     * @return description of quality gates, or null if none configured
     */
    public String getQualityGateDescription() {
        boolean hasQualityGate = qualityGate != null && !qualityGate.trim().isEmpty();
        if (hasQualityGate && baseline != null) {
            return "Quality gate: " + qualityGate + "; Baseline comparison: " + baseline.getPath() + baselineGateDescription();
        }
        if (hasQualityGate) {
            return "Quality gate: " + qualityGate;
        }
        if (baseline != null) {
            return "Baseline comparison: " + baseline.getPath() + baselineGateDescription();
        }
        if (failOn != null && !failOn.trim().isEmpty()) {
            return "Fail on: " + failOn;
        }
        return "Default: fail on any error";
    }
}
