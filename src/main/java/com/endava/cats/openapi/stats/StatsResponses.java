package com.endava.cats.openapi.stats;

import com.endava.cats.http.ResponseCodeFamily;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.util.Map;
import java.util.stream.Stream;

final class StatsResponses {
    private StatsResponses() {
    }

    static boolean inFamily(String code, char family) {
        return code.length() == 3 && code.charAt(0) == family
                && (code.regionMatches(true, 1, ResponseCodeFamily.XX, 0, 2)
                || (asciiDigit(code.charAt(1)) && asciiDigit(code.charAt(2))));
    }

    private static boolean asciiDigit(char value) {
        return value >= '0' && value <= '9';
    }

    static boolean bodyless(StatsOperation op, String code) {
        return "HEAD".equals(op.site().method()) || "204".equals(code) || "205".equals(code);
    }

    static Stream<Map.Entry<String, MediaType>> mediaTypes(ApiResponse response) {
        return mediaTypes(response.getContent());
    }

    static Stream<Map.Entry<String, MediaType>> mediaTypes(Content content) {
        return StatsOperations.entries(content);
    }
}
