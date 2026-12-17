package com.endava.cats.report.problem;

import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.error.extract.StackFrameParser;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Comparison identity on an operation. It is a pure function of persisted evidence, never of the learned display
 * problem id, so the same response gets the same key in every run.
 *
 * @param problemId the identity string (despite its name, kept for the JSON shape of {@link OccurrenceDelta})
 * @param operation the HTTP method and contract path
 * @param field     the accepted request field of a variant, or empty
 */
public record OccurrenceKey(String problemId, String operation, String field) {
    private static final String GENERIC_SERVER_CODE = "INTERNAL_SERVER_ERROR: ";
    private static final String FRAME = "frame:";
    private static final Pattern FRAME_LINE = Pattern.compile("(frame:[^|]*?):(\\d+)(?=\\||$)");
    private static final Pattern INLINE_FRAME_LINE = Pattern.compile(" @ ((?:[^@\\r\\n]+@)?[^\\r\\n]*?(?:\\.[A-Za-z][A-Za-z0-9]{0,5}|[/\\\\][^\\r\\n]+)):\\d+$");
    private static final Pattern FRAME_PARTS = Pattern.compile("(?<function>[^@]*@)?(?<file>.*?)(?<line>:\\d+)?");
    private static final Pattern PATH_SEPARATOR = Pattern.compile("[/\\\\]+");
    private static final int FILE_SEGMENTS = 2;

    /**
     * Returns the key of one exact message variant. A 5xx server error without an application stack frame, or a generic
     * exception class without one, keeps its code alongside the masked message so distinct crashes never merge.
     *
     * @param problem    the problem
     * @param occurrence the occurrence on one operation
     * @param variant    the message variant
     * @param message    the masked message, or a field pattern of it
     * @return the variant key
     */
    public static OccurrenceKey message(Problem problem, Problem.Occurrence occurrence, Problem.MessageVariant variant, String message) {
        String code = identifyingCode(variant, occurrence);
        String codePrefix = !isApplicationFrame(variant.frame()) && !code.isEmpty()
                && (problem.kind() == ProblemKind.SERVER_ERROR || GenericExceptions.isGeneric(code))
                ? "code:" + code + "|" : "";
        String normalized = INLINE_FRAME_LINE.matcher(StringUtils.defaultString(message)).replaceFirst(" @ $1");
        normalized = FingerprintingContext.current().applyMasks(normalized);
        return of(problem, occurrence, codePrefix + "message:" + withoutRedundantStatus(occurrence.statuses(), normalized));
    }

    /**
     * Returns the key of a typed error, following the precedence of error trackers: the application crash site with its
     * code when the response holds an application stack frame, otherwise (for non-5xx business errors) the specific
     * code. Free-text messages, server errors (5xx) without an application stack frame, generic exception classes
     * without an application stack frame, and library-only frames have no typed key; their {@link #message message key}
     * identifies them.
     *
     * @param problem    the problem
     * @param occurrence the occurrence on one operation
     * @param variant    the message variant
     * @return the typed key, or empty when the message is the identity
     */
    public static Optional<OccurrenceKey> typed(Problem problem, Problem.Occurrence occurrence, Problem.MessageVariant variant) {
        String code = identifyingCode(variant, occurrence);
        boolean hasAppFrame = isApplicationFrame(variant.frame());
        if (!hasAppFrame && (problem.kind() == ProblemKind.SERVER_ERROR || code.isEmpty() || GenericExceptions.isGeneric(code))) {
            return Optional.empty();
        }
        String frame = hasAppFrame ? FRAME + frameIdentity(variant.frame()) + "|" : "";
        return Optional.of(of(problem, occurrence, frame + "code:" + code));
    }

    /**
     * Returns a line-number-free canonical identity string suitable for static external fingerprints (such as SARIF)
     * so unrelated line-number shifts do not create duplicate alerts.
     *
     * @return line-free identity string
     */
    public String stableIdentity() {
        return String.join("|", withoutFrameLine(problemId), operation, field);
    }

    /**
     * Returns the canonical error discriminator for a single extracted signature and HTTP status, following the same
     * typed-vs-message precedence as {@link #typed} and {@link #message}, with frame line numbers stripped.
     *
     * @param signature  the extracted and masked error signature
     * @param statusCode the HTTP response code
     * @return the discriminator string
     */
    public static String discriminator(ErrorSignature signature, int statusCode) {
        List<Integer> statuses = List.of(statusCode);
        String code = restatesStatus(signature.code(), statuses) ? "" : signature.code();
        boolean hasAppFrame = isApplicationFrame(signature.stackFrame());
        boolean isServerError = statusCode >= 500 && statusCode < 600;
        if (hasAppFrame || (!isServerError && !code.isEmpty() && !GenericExceptions.isGeneric(code))) {
            String framePart = hasAppFrame ? withoutFrameLine(FRAME + frameIdentity(signature.stackFrame())) + "|" : "";
            return framePart + "code:" + code;
        }
        String codePrefix = !code.isEmpty() && (isServerError || GenericExceptions.isGeneric(code)) ? "code:" + code + "|" : "";
        String message = FingerprintingContext.current().applyMasks(String.join(" ", signature.tokens()));
        return codePrefix + "message:" + withoutRedundantStatus(statuses, message);
    }

    private static boolean isApplicationFrame(String frame) {
        return !frame.isEmpty() && !StackFrameParser.isLibraryFrame(frame);
    }

    private static String identifyingCode(Problem.MessageVariant variant, Problem.Occurrence occurrence) {
        return restatesStatus(variant.code(), occurrence.statuses()) ? "" : variant.code();
    }

    /**
     * Tells whether both keys name the same typed error at the same crash site, after unrelated edits moved its line.
     *
     * @param other the other key
     * @return {@code true} when only the line of the stack frame differs
     */
    public boolean sameCrashSiteAs(OccurrenceKey other) {
        String site = withoutFrameLine(problemId);
        return problemId.contains(FRAME) && !equals(other) && operation.equals(other.operation)
                && site.equals(withoutFrameLine(other.problemId));
    }

    /**
     * Returns how many lines apart two crash sites are.
     *
     * @param other the other key
     * @return the line distance, or {@link Integer#MAX_VALUE} when either key has no frame line
     */
    public int lineDistance(OccurrenceKey other) {
        return frameLine(problemId).stream().flatMap(line -> frameLine(other.problemId).stream().map(otherLine -> Math.abs(line - otherLine)))
                .findFirst().orElse(Integer.MAX_VALUE);
    }

    private static Optional<Integer> frameLine(String identity) {
        Matcher matcher = FRAME_LINE.matcher(identity);
        if (!matcher.find()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Integer.parseInt(matcher.group(2)));
        } catch (NumberFormatException _) {
            return Optional.empty();
        }
    }

    private static String withoutFrameLine(String identity) {
        return FRAME_LINE.matcher(identity).replaceFirst("$1");
    }

    // Build and deployment roots differ between runs; the last path segments still identify the file.
    static String frameIdentity(String frame) {
        Matcher parts = FRAME_PARTS.matcher(frame);
        if (!parts.matches()) {
            return frame;
        }
        List<String> segments = PATH_SEPARATOR.splitAsStream(Strings.CS.removeStart(parts.group("file"), "file://"))
                .filter(StringUtils::isNotEmpty).toList();
        String file = String.join("/", segments.subList(Math.max(0, segments.size() - FILE_SEGMENTS), segments.size()));
        return StringUtils.defaultString(parts.group("function")) + file + StringUtils.defaultString(parts.group("line"));
    }

    private static OccurrenceKey of(Problem problem, Problem.Occurrence occurrence, String discriminator) {
        String family = problem.kind() == ProblemKind.ERROR_MESSAGE ? verdictFamily(problem) : "";
        String identity = String.join("|", problem.kind().name(), occurrence.statuses().toString(), family, discriminator);
        return new OccurrenceKey(identity, occurrence.operation(), "");
    }

    private static String verdictFamily(Problem problem) {
        return problem.reasons() == null || problem.reasons().isEmpty() ? "" : ResultReasons.verdictFamily(problem.reasons().getFirst());
    }

    // A numeric code that repeats the HTTP status adds no identity.
    private static boolean restatesStatus(String code, List<Integer> statuses) {
        return StringUtils.isNumeric(code) && statuses.stream().map(String::valueOf).anyMatch(code::equals);
    }

    // A generic code that restates HTTP 500 adds no identity to a free-text message.
    private static String withoutRedundantStatus(List<Integer> statuses, String message) {
        if (message.startsWith(GENERIC_SERVER_CODE) && message.length() > GENERIC_SERVER_CODE.length()
                && statuses.size() == 1 && ResponseCodeFamily.isInternalServerError(statuses.getFirst())) {
            return message.substring(GENERIC_SERVER_CODE.length());
        }
        return message;
    }
}
