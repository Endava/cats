package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class PayloadFormatTest {
    @ParameterizedTest
    @CsvSource({
            "application/json, JSON",
            "application/json; charset=utf-8, JSON",
            "application/problem+json, JSON",
            "application/vnd.api+json, JSON",
            "application/json+merge-patch, JSON",
            "text/json, JSON",
            "text/json; charset=utf-8, JSON",
            "application/x-www-form-urlencoded, FORM",
            "text/plain, TEXT",
            "text/plain; charset=utf-8, TEXT",
            "application/x-ndjson, NDJSON",
            "application/ndjson, NDJSON",
            "application/xml, XML",
            "text/xml, XML",
            "application/problem+xml, XML",
            "application/yaml, YAML",
            "application/x-yaml, YAML",
            "text/yaml, YAML",
            "text/x-yaml, YAML",
            "application/vnd.api+yaml, YAML",
            "multipart/form-data, MULTIPART",
            "multipart/form-data; boundary=abc123, MULTIPART",
            "application/octet-stream, BINARY",
            "application/octet-stream; charset=binary, BINARY",
            "multipart/mixed, UNKNOWN",
            "application/json-seq, UNKNOWN"
    })
    void shouldClassifyMediaTypes(String contentType, PayloadFormat expected) {
        assertThat(PayloadFormat.from(contentType)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "JSON, true",
            "FORM, true",
            "XML, true",
            "YAML, true",
            "MULTIPART, true",
            "TEXT, false",
            "NDJSON, false",
            "BINARY, false",
            "UNKNOWN, false"
    })
    void shouldReportNamedFieldSupportPerFormat(PayloadFormat format, boolean expected) {
        assertThat(format.supportsNamedFields()).isEqualTo(expected);
    }

    @Test
    void shouldNotClassifyNdjsonAsJson() {
        assertThat(PayloadFormat.from("application/x-ndjson")).isNotEqualTo(PayloadFormat.JSON);
    }

    @Test
    void shouldReturnUnknownForMissingOrInvalidMediaType() {
        assertThat(PayloadFormat.from(null)).isEqualTo(PayloadFormat.UNKNOWN);
        assertThat(PayloadFormat.from("invalid")).isEqualTo(PayloadFormat.UNKNOWN);
    }
}
