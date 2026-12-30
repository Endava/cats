package com.endava.cats.generator.format.impl;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class URIGeneratorTest {

    private URIGenerator uriGenerator;

    @BeforeEach
    void setup() {
        uriGenerator = new URIGenerator();
    }

    @ParameterizedTest
    @CsvSource({"not,url,true", "not,uri,true", "not,addressurl,true", "not,addressuri,true", "not,not,false", "url,not,true", "uri,not,true", "not,link,true"})
    void shouldRecognizeUrl(String format, String property, boolean expected) {
        boolean isIp = uriGenerator.appliesTo(format, property);
        Assertions.assertThat(isIp).isEqualTo(expected);
    }

    @Test
    void givenAURLFormatGeneratorStrategy_whenGettingTheAlmostValidValue_thenTheValueIsReturnedAsExpected() {
        Assertions.assertThat(uriGenerator.getAlmostValidValue()).isEqualTo("http://catsiscool.");
    }

    @Test
    void givenAURLFormatGeneratorStrategy_whenGettingTheTotallyWrongValue_thenTheValueIsReturnedAsExpected() {
        Assertions.assertThat(uriGenerator.getTotallyWrongValue()).isEqualTo("catsiscool");
    }

    @Test
    void shouldGenerateUriMatchingImageExtensionPatternWhenDeclared() {
        StringSchema schema = new StringSchema();
        schema.setFormat("uri");
        schema.setPattern("^(https:)([/|.|\\w|\\s|-])*\\.(?:jpg|gif|png|jpeg)");

        String generated = String.valueOf(uriGenerator.generate(schema));

        Assertions.assertThat(generated)
                .startsWith("https://")
                .endsWith(".png")
                .matches(".*" + schema.getPattern() + ".*");
    }
}

