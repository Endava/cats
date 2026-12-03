package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.DataFormat;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.generator.format.api.PropertySanitizer;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Generates real world birthdays.
 */
@Singleton
public class DateOfBirthGenerator implements ValidDataFormatGenerator, OpenAPIFormat {
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Override
    public boolean appliesTo(String format, String propertyName) {
        String sanitizedFormat = PropertySanitizer.sanitize(format);
        if ("datetime".equalsIgnoreCase(sanitizedFormat)) {
            return false;
        }
        String sanitizedProperty = PropertySanitizer.sanitize(propertyName);
        return "dob".equalsIgnoreCase(sanitizedFormat) ||
                sanitizedProperty.endsWith("birthday") ||
                sanitizedProperty.endsWith("birthdate") ||
                sanitizedProperty.endsWith("dob") ||
                sanitizedProperty.endsWith("dateofbirth");
    }

    @Override
    public List<String> matchingFormats() {
        return List.of("dob");
    }

    @Override
    public Object generate(Schema<?> schema) {
        LocalDate generated = CatsUtil.catsFaker().date().birthday();

        return DataFormat.matchesPatternOrNull(schema, DATE_FORMATTER.format(generated));
    }
}