package com.endava.cats.fuzzer.http;

import com.google.common.base.Splitter;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ErrorResponseHintExtractor {
    private static final int MIN_ECHOED_VALUE_LENGTH = 3;
    private static final int MIN_FIELD_NAME_LENGTH = 3;
    private static final int MAX_EXTRACTED_LITERALS = 3;
    private static final List<String> NUMBER_KEYWORDS = List.of(
            "numberformatexception", "floatingdecimal", "parseint", "parselong", "parsedouble", "parsefloat");
    private static final List<Pattern> NUMBER_CUES = List.of(
            Pattern.compile("(?i)not a valid.*(?:number|integer|long|double|float|decimal)"),
            Pattern.compile("(?i)cannot deserialize.*(?:integer|long|double|float|bigdecimal|biginteger|number)"),
            Pattern.compile("(?i)(?:must be|expected) (?:an? )?(?:number|integer|numeric)"));
    private static final Pattern DATE_TIME_CUE = Pattern.compile(
            "(?i)(datetimeparseexception|localdatetime|offsetdatetime|zoneddatetime|instant|iso[- ]?8601)");
    private static final Pattern DATE_CUE = Pattern.compile(
            "(?i)(localdate|yyyy-mm-dd|invalid date|date format)");
    private static final Pattern UUID_CUE = Pattern.compile(
            "(?i)(invalid uuid|uuid string|java\\.util\\.uuid|must be a valid uuid)");
    private static final Pattern HEX_ADDRESS_CUE = Pattern.compile(
            "(?i)(must start with 0x|invalid hex(?:adecimal)?(?: address)?|invalid ethereum address"
                    + "|invalid evm address|invalid wallet address|invalid contract address"
                    + "|not a valid (?:ethereum|evm|hex|0x) address|40 hex(?:adecimal)? characters)");
    private static final Pattern BOOLEAN_CUE = Pattern.compile(
            "(?i)(cannot deserialize.*boolean|must be a boolean|expected boolean)");
    private static final Pattern ALLOWED_LIST_CUE = Pattern.compile(
            "(?i)(?:one of|allowed values?|accepted values?|valid values?|expected)[:\\s]+\\[([^\\]]{1,120})]");
    private static final Pattern SAFE_LITERAL = Pattern.compile("^[A-Za-z0-9_.-]{1,32}$");

    enum ValueDomain {
        INTEGER,
        DATE_TIME,
        DATE,
        UUID,
        HEX_ADDRESS,
        BOOLEAN,
        ALLOWED_LITERAL,
        UNKNOWN
    }

    record RepairHint(List<String> blamedFields, ValueDomain domain, List<String> allowedLiterals) {
        static final RepairHint EMPTY = new RepairHint(List.of(), ValueDomain.UNKNOWN, List.of());

        boolean isActionable() {
            return !blamedFields.isEmpty() && (domain != ValueDomain.UNKNOWN || !allowedLiterals.isEmpty());
        }
    }

    private ErrorResponseHintExtractor() {
    }

    static RepairHint extract(String responseBody, Map<String, String> sentFields) {
        if (StringUtils.isBlank(responseBody) || sentFields == null || sentFields.isEmpty()) {
            return RepairHint.EMPTY;
        }
        List<String> blamedFields = attributeBlamedFields(responseBody, sentFields);
        List<String> literals = extractAllowedLiterals(responseBody);
        ValueDomain domain = inferDomain(responseBody, literals);
        return new RepairHint(blamedFields, domain, literals);
    }

    private static List<String> attributeBlamedFields(String body, Map<String, String> sentFields) {
        Set<String> blamed = new LinkedHashSet<>();
        findFieldsByEchoedValue(body, sentFields, blamed);
        findFieldsByName(body, sentFields, blamed);
        return List.copyOf(blamed);
    }

    private static void findFieldsByEchoedValue(String body, Map<String, String> sentFields, Set<String> blamed) {
        sentFields.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue().length() >= MIN_ECHOED_VALUE_LENGTH)
                .sorted(Comparator.<Map.Entry<String, String>>comparingInt(e -> e.getValue().length()).reversed()
                        .thenComparing(Map.Entry::getKey))
                .filter(entry -> body.contains(entry.getValue()))
                .map(Map.Entry::getKey)
                .forEach(blamed::add);
    }

    private static void findFieldsByName(String body, Map<String, String> sentFields, Set<String> blamed) {
        String lowerBody = body.toLowerCase(Locale.ROOT);
        sentFields.keySet().stream()
                .sorted(Comparator.comparingInt(ErrorResponseHintExtractor::leafNameLength).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .filter(field -> containsWordIgnoreCase(lowerBody, leafName(field)))
                .forEach(blamed::add);
    }

    private static boolean containsWordIgnoreCase(String lowerBody, String name) {
        if (name.length() < MIN_FIELD_NAME_LENGTH && !"id".equalsIgnoreCase(name)) {
            return false;
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        int idx = lowerBody.indexOf(lowerName);
        while (idx >= 0) {
            boolean leftBoundary = idx == 0 || !isWordChar(lowerBody.charAt(idx - 1));
            int end = idx + lowerName.length();
            boolean rightBoundary = end == lowerBody.length() || !isWordChar(lowerBody.charAt(end));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            idx = lowerBody.indexOf(lowerName, idx + 1);
        }
        return false;
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }

    private static String leafName(String fieldPath) {
        int hash = fieldPath.lastIndexOf('#');
        return hash >= 0 ? fieldPath.substring(hash + 1) : fieldPath;
    }

    private static int leafNameLength(String fieldPath) {
        return leafName(fieldPath).length();
    }

    private static ValueDomain inferDomain(String body, List<String> literals) {
        if (!literals.isEmpty()) {
            return ValueDomain.ALLOWED_LITERAL;
        }
        if (matchesNumberCue(body)) {
            return ValueDomain.INTEGER;
        }
        if (DATE_TIME_CUE.matcher(body).find()) {
            return ValueDomain.DATE_TIME;
        }
        if (DATE_CUE.matcher(body).find()) {
            return ValueDomain.DATE;
        }
        if (UUID_CUE.matcher(body).find()) {
            return ValueDomain.UUID;
        }
        if (HEX_ADDRESS_CUE.matcher(body).find()) {
            return ValueDomain.HEX_ADDRESS;
        }
        if (BOOLEAN_CUE.matcher(body).find()) {
            return ValueDomain.BOOLEAN;
        }
        return ValueDomain.UNKNOWN;
    }

    private static boolean matchesNumberCue(String body) {
        String lowerBody = body.toLowerCase(Locale.ROOT);
        return NUMBER_KEYWORDS.stream().anyMatch(lowerBody::contains)
                || NUMBER_CUES.stream().anyMatch(pattern -> pattern.matcher(body).find());
    }

    private static List<String> extractAllowedLiterals(String body) {
        Matcher matcher = ALLOWED_LIST_CUE.matcher(body);
        if (!matcher.find()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String raw : Splitter.on(',').split(matcher.group(1))) {
            String cleaned = raw.trim().replaceAll("(^['\"])|(['\"]$)", "");
            if (SAFE_LITERAL.matcher(cleaned).matches() && !result.contains(cleaned)) {
                result.add(cleaned);
                if (result.size() >= MAX_EXTRACTED_LITERALS) {
                    break;
                }
            }
        }
        return List.copyOf(result);
    }
}
