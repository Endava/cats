package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.InvalidDataFormatGenerator;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * A generator class implementing various interfaces for generating valid and invalid date-time data formats.
 * It also implements the OpenAPIFormat interface.
 */
@Singleton
public class DateTimeGenerator implements ValidDataFormatGenerator, InvalidDataFormatGenerator, OpenAPIFormat {
    private static final List<DateTimeFormatter> FORMATS = List.of(
            DateTimeFormatter.ISO_OFFSET_DATE_TIME,
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX"),
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx"),
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX"));

    @Override
    public Object generate(Schema<?> schema) {
        List<String> candidates = FORMATS.stream().map(ZonedDateTime.now(ZoneId.of("GMT"))::format).toList();
        return candidates.stream()
                .filter(candidate -> isWithinLengthLimits(candidate, schema))
                .findFirst()
                .orElseGet(candidates::getFirst);
    }

    private static boolean isWithinLengthLimits(String candidate, Schema<?> schema) {
        return schema == null
                || ((schema.getMinLength() == null || candidate.length() >= schema.getMinLength())
                && (schema.getMaxLength() == null || candidate.length() <= schema.getMaxLength()));
    }

    @Override
    public boolean appliesTo(String format, String propertyName) {
        return "date-time".equalsIgnoreCase(format);
    }

    @Override
    public String getAlmostValidValue() {
        return "2021-07-21-T10:22:1Z";
    }

    @Override
    public String getTotallyWrongValue() {
        return "1111-07-21T88:32:28Z";
    }

    @Override
    public List<String> matchingFormats() {
        return List.of("date-time");
    }
}
