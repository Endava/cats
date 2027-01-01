package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsModelUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

@QuarkusTest
class StringGeneratorTest {

    @Test
    void shouldGenerateLargeString() {
        String actual = StringGenerator.generateLargeString(2);
        String expected = StringGenerator.FUZZ + StringGenerator.FUZZ;

        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void shouldGenerateRandomString() {
        String actual = StringGenerator.generateRandomString();
        Assertions.assertThat(actual).startsWith(StringGenerator.FUZZ);
    }

    @Test
    void givenAPatternThatDoesNotHaveLength_whenGeneratingARandomString_thenTheLengthIsProperlyAdded() {
        String actual = StringGenerator.generate("[A-Z]+", 3, 3);
        Assertions.assertThat(actual).hasSize(3);
    }


    @Test
    void givenAPatternThatDoesHaveLength_whenGeneratingARandomString_thenTheLengthIsProperlyAdded() {
        String actual = StringGenerator.generate("[A-Z]{3}", 4, 4);
        Assertions.assertThat(actual).hasSize(3);
    }

    @Test
    void givenASchemaWithMaxLength_whenGeneratingARightBoundaryString_thenTheGeneratedStringHasProperLength() {
        Schema schema = new StringSchema();
        int maxLength = 10;
        schema.setMaxLength(maxLength);

        String actual = StringGenerator.generateRightBoundString(schema);

        Assertions.assertThat(actual.length()).isGreaterThanOrEqualTo(maxLength + 10 - 1);
    }

    @Test
    void givenASchemaWithoutMaxLength_whenGeneratingARightBoundaryString_thenTheGeneratedStringHasDefaultLength() {
        Schema schema = new StringSchema();

        String actual = StringGenerator.generateRightBoundString(schema);
        Assertions.assertThat(actual.length()).isGreaterThanOrEqualTo(StringGenerator.DEFAULT_MAX_LENGTH);
    }

    @Test
    void givenASchemaWithMinLength_whenGeneratingALeftBoundaryString_thenTheGeneratedStringHasProperLength() {
        Schema schema = new StringSchema();
        int minLength = 10;
        schema.setMinLength(minLength);

        String actual = StringGenerator.generateLeftBoundString(schema);

        Assertions.assertThat(actual.length()).isLessThan(minLength);
    }

    @Test
    void givenASchemaWithoutMinLength_whenGeneratingALeftBoundaryString_thenTheGeneratedStringHasDefaultLength() {
        Schema schema = new StringSchema();

        String actual = StringGenerator.generateLeftBoundString(schema);
        Assertions.assertThat(actual).isEmpty();
    }

    @Test
    void shouldReturnLongLengthWhenMaxLengthIsIntegerMax() {
        Schema<String> schema = new StringSchema();
        schema.setMaxLength(Integer.MAX_VALUE - 2);
        int maxExpected = Integer.MAX_VALUE / 100;
        long actual = StringGenerator.getRightBoundaryLength(schema);

        Assertions.assertThat(actual).isEqualTo(maxExpected);
    }

    @ParameterizedTest
    @CsvSource({"date,20", "uuid,46", "date-time,45", "time,34"})
    void shouldUseCompactRightBoundaryLengthForFixedLengthFormatsWithoutMaxLength(String format, long expectedLength) {
        Schema<?> schema = new Schema<>().type("string").format(format);

        Assertions.assertThat(StringGenerator.getRightBoundaryLength(schema)).isEqualTo(expectedLength);
        Assertions.assertThat(StringGenerator.generateRightBoundString(schema)).hasSize((int) expectedLength);
    }

    @Test
    void shouldUseEnumMaxLengthPlusTenForEnumWithoutMaxLength() {
        Schema<?> enumSchema = new Schema<>().type("string")._enum(List.of("SMALL", "MEDIUM", "EXTRALARGE"));
        Assertions.assertThat(StringGenerator.getRightBoundaryLength(enumSchema)).isEqualTo(20L);
        Assertions.assertThat(StringGenerator.generateRightBoundString(enumSchema)).hasSize(20);

        enumSchema.setMaxLength(50);
        Assertions.assertThat(StringGenerator.getRightBoundaryLength(enumSchema)).isEqualTo(60L);
    }

    @ParameterizedTest
    @CsvSource({"0,0,10,30", "0,20,10,30"})
    void shouldGenerateValueWhenPatternAndNoMinMax(int min, int max, int left, int right) {
        String generated = StringGenerator.generate("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$", min, max);
        Assertions.assertThat(generated).hasSizeBetween(left, right);
    }


    @ParameterizedTest
    @CsvSource({"[A-Z]+", "^[^\\s]+(\\s+[^\\s]+)*$", "^[\\w\\u00C0-\\u02AF]+(\\s+[\\w\\u00C0-\\u02AF]+)*$"})
    void shouldGenerateStringForSpecificRegexes(String regex) {
        String generated = StringGenerator.generate(regex, 2048, 2048);

        Assertions.assertThat(generated).matches(regex).hasSizeBetween(2048, 2048);
    }

    @ParameterizedTest
    @CsvSource({"te`st,test", "boost,boost"})
    void shouldSanitize(String input, String expected) {
        String sanitized = StringGenerator.sanitize(input);
        Assertions.assertThat(sanitized).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"^\\+?[1-9]\\d{6,15}$;16", "[A-Z]+;20", "[A-Z0-9]{13,18};18", "[0-9]+;10", "^(?=[^\\s])(?=.*[^\\s]$)(?=^(?:(?!<|>|%3e|%3c).)*$).*$;2048", "M|F;1"}, delimiterString = ";")
    void shouldGenerateFixedLength(String pattern, int length) {
        String fixedLengthGenerated = StringGenerator.generateExactLength(new Schema<String>(), pattern, length);

        Assertions.assertThat(fixedLengthGenerated).hasSize(length).matches(pattern);
    }

    @Test
    void shouldGenerateExactLengthWhenLengthLargerThanPattern() {
        String generated = StringGenerator.generateExactLength(new Schema<String>(), "^[A-Z]{3}$", 10);

        Assertions.assertThat(generated).hasSize(10).matches("^[A-Z]{10}$");
    }

    @Test
    void shouldGenerateWhenNegativeLength() {
        String generated = StringGenerator.generate("^([0-9A-Fa-f]{2}[:-]){5}([0-9A-Fa-f]{2})$", -1, -1);
        Assertions.assertThat(generated).hasSize(17).matches("^([0-9A-Fa-f]{2}[:-]){5}([0-9A-Fa-f]{2})$");
    }

    @Test
    void shouldGenerateWhenOrEmpty() {
        String generated = StringGenerator.generate("^$|^(?i)(http:\\/\\/|https:\\/\\/)([a-z0-9./\\-_.~+=:;%&?]+)$", 100, 100);
        Assertions.assertThat(generated).hasSize(100).matches("^(?i)(http://|https://)([a-z0-9./\\-_.~+=:;%&?]+)");
    }

    @Test
    void shouldRemoveCaseInsensitive() {
        String pattern = "^(?i)(http:\\/\\/|https:\\/\\/)([a-z0-9./\\-_.~+=:;%&?]+)$";
        String cleanedPattern = RegexCleaner.cleanPattern(pattern);
        Assertions.assertThat(cleanedPattern).isEqualTo("(http:\\/\\/|https:\\/\\/)([a-z0-9./\\-_.~+=:;%&?]+)");
        Assertions.assertThat(StringGenerator.generate(cleanedPattern, 100, 100)).hasSize(100).matches(pattern);
    }

    @Test
    void shouldGenerateLeftBoundaryForEnum() {
        Schema<String> schema = new StringSchema();
        schema.setEnum(List.of("test", "b", "c"));
        String generated = StringGenerator.generateLeftBoundString(schema);
        Assertions.assertThat(generated).hasSize(4);
    }

    @Test
    void shouldGenerateEmptyWhenLengthZero() {
        String generated = StringGenerator.generateExactLength(new Schema<String>(), "^[A-Z]{3}$", 0);
        Assertions.assertThat(generated).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(value = {"(^$)|^(((\\+|00)(9[976]\\d|8[987530]\\d|6[987]\\d|5[90]\\d|42\\d|3[875]\\d|2[98654321]\\d|9[8543210]|8[6421]|6[6543210]|5[87654321]|4[987654310]|3[9643210]|2[70]|7|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$);^(((\\+|00)(9[976]\\d|8[987530]\\d|6[987]\\d|5[90]\\d|42\\d|3[875]\\d|2[98654321]\\d|9[8543210]|8[6421]|6[6543210]|5[87654321]|4[987654310]|3[9643210]|2[70]|7|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$)",
            "/^[^<>]*$/;[^<>]*", "^[A-Z-a-z0-9]{4}[A-Z-a-z]{2}[A-Z-a-z0-9]{2}([A-Z-a-z0-9]{3})?$;[A-Z-a-z0-9]{4}[A-Z-a-z]{2}[A-Z-a-z0-9]{2}([A-Z-a-z0-9]{3})?", "/^.*[a-z]+.*$/i;.*[a-z]+.*", ";[a-zA-Z0-9]+", "/^[a-z];^[a-z]", "^([0-1]\\d|2[0-3]):[0-5]\\d$:[0-5]\\d$;([0-1]\\d|2[0-3]):[0-5]\\d:[0-5]\\d"}, delimiter = ';')
    void shouldCleanPattern(String pattern, String expected) {
        String cleaned = RegexCleaner.cleanPattern(pattern);
        Assertions.assertThat(cleaned).isEqualTo(expected);
    }

    @Test
    void shouldGenerateMinLengthWhenMaxLengthHigherThanMinLength() {
        Schema<String> schema = new StringSchema();
        schema.setMinLength(10);
        schema.setMaxLength(20);
        String generated = StringGenerator.generateLeftBoundString(schema);
        Assertions.assertThat(generated).hasSize(9);
    }

    @Test
    void shouldGenerateWhenStartEndSlash() {
        String generated = StringGenerator.generate("/^.*[a-z]+.*$/i", -1, -1);
        Assertions.assertThat(generated).isNotBlank();
    }

    @Test
    void shouldGenerateWhenOrAndFixLength() {
        String generated = StringGenerator.generate("(^[A-Z][0-9]+$)|(^[ABCDEFGHJKLMNPRSTVWX1-9][5CMBL][ED][0-5][0-9][0-7][0-9][0-9][0-9]$)", -1, -1);
        Assertions.assertThat(generated).hasSizeGreaterThan(1);
    }

    @ParameterizedTest
    @CsvSource(value = {"[A-Z0-9];false", "[A-Z]+;true", "[A-Z]{3};true", "[A-Z]{3,};true", "[A-Z]{,3};false"}, delimiter = ';')
    void shouldTestInlineLength(String pattern, boolean expected) {
        boolean actual = StringGenerator.hasLength(pattern);
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"[A-Z];4;4", "[A-Z][A-Z];2;2", "[A-Z];1;1", "[A-Z][0-9];2;3"}, delimiter = ';')
    void shouldGenerateWhenPatternDoesNotHaveLengthButHasMinOrMax(String regex, int min, int max) {
        String generated = StringGenerator.generate(regex, min, max);
        Assertions.assertThat(generated).hasSize(min);
    }

    @Test
    void shouldGenerateComplexEmailRegex() {
        String regex = "^((([a-z]|\\d|[!#\\$%&'\\\\+\\-\\/=\\?\\^_`{\\|}~]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])+(\\.([a-z]|\\d|[!#\\$%&'\\\\+\\-\\/=\\?\\^`{\\|}~]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])+))|((\\x22)((((\\x20|\\x09)(\\x0d\\x0a))?(\\x20|\\x09)+)?(([\\x01-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]|\\x21|[\\x23-\\x5b]|[\\x5d-\\x7e]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])|(\\\\([\\x01-\\x09\\x0b\\x0c\\x0d-\\x7f]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF]))))(((\\x20|\\x09)(\\x0d\\x0a))?(\\x20|\\x09)+)?(\\x22)))@((([a-z]|\\d|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])|(([a-z]|\\d|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])([a-z]|\\d|-|||~|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])*([a-z]|\\d|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])))\\.)+(([a-z]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])+|(([a-z]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])+([a-z]+|\\d|-|\\.{0,1}|_|~|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])?([a-z]|[\\u00A0-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF])))$";

        String longEmail = "a." + "a".repeat(5986) + "@example.com";
        Assertions.assertThat(StringGenerator.matchesPattern(longEmail, regex)).isTrue();

        try {
            String generated = StringGenerator.generate(regex, 1, 6000);
            Assertions.assertThat(generated).hasSizeBetween(1, 6000);
            Assertions.assertThat(StringGenerator.matchesPattern(generated, regex)).isTrue();
        } catch (IllegalArgumentException e) {
            Assertions.assertThat(e.getMessage()).contains("Could not generate a string for pattern");
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
            "[a-zA-Z0-9_]+@[a-zA-Z0-9_]+\\.[a-zA-Z]{2,4};\\w+@\\w+\\.[a-zA-Z]{2,4}",
            "ab{1,}c{1}d{0,1};ab+c{1}d?",
            "^(https?://)?([a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+)(/[a-zA-Z0-9_\\.~\\(\\)\\-]+)*/?$;^(https?://)?(\\w+(\\.\\w+)+)(/[a-zA-Z0-9_\\.~\\(\\)\\-]+)*/?$",
            "^[a-zA-Z0-9_]+([\\.-]?[a-zA-Z0-9_]+)*@[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)*\\.[a-zA-Z]{2,}$;^\\w+([\\.-]?\\w+)*@\\w+(\\.\\w+)*\\.[a-zA-Z]{2,}$",
            "(19|20)[0-9]{2}[\\s\\t\\r\\n\\f]{0,1}(0[1-9]|1[012])[\\s\\t\\r\\n\\f]{0,1}(0[1-9]|[12][0-9]|3[01]);(19|20)\\d{2}\\s?(0[1-9]|1[012])\\s?(0[1-9]|[12]\\d|3[01])",
            "^(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9])(?=.*[^\\da-zA-Z])(?=.*[^\\w]).{8,}$;^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^\\da-zA-Z])(?=.*\\W).{8,}$",
            "^([0-9]{1,3}\\.){3}[0-9]{1,3}(:[0-9]{1,5})?$;^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?$",
            "^([0-9]{4}-[0-9]{2}-[0-9]{2}[\\s\\t\\r\\n\\f]{0,1}[0-9]{2}:[0-9]{2}:[0-9]{2})\\s\\[([^\\]]+)\\]\\s(.*)$;^(\\d{4}-\\d{2}-\\d{2}\\s?\\d{2}:\\d{2}:\\d{2})\\s\\[([^\\]]+)\\]\\s(.*)$",
            "^(?:4[0-9]{12}(?:[0-9]{3})?|5[1-5][0-9]{14}|3[47][0-9]{13}|3(?:0[0-5]|[68][0-9])[0-9]{11}|6(?:011|5[0-9]{2})[0-9]{12})$;^(?:4\\d{12}(?:\\d{3})?|5[1-5]\\d{14}|3[47]\\d{13}|3(?:0[0-5]|[68]\\d)\\d{11}|6(?:011|5\\d{2})\\d{12})$",
            ".*(^arn:((aws)|(aws-cn)|(aws-us-gov)):s3:::)([a-zA-Z0-9_-]+$).*;(^arn:((aws)|(aws-cn)|(aws-us-gov)):s3:::)([a-zA-Z0-9_-]+$)", ".*;.*", "^(?!\\s*$).+;^(?!\\s*$).+",
            "^[^\\u0000-\\u00FF]+$;^[\\u0100-\\uFFFF]+$"},
            delimiter = ';')
    void shouldFlatten(String regex, String expected) {
        String flattened = RegexFlattener.flattenRegex(regex);
        Assertions.assertThat(flattened).isEqualTo(expected);

        String generated = StringGenerator.generate(flattened, 1, 6000);
        Assertions.assertThat(generated).hasSizeBetween(1, 6000).matches(regex);
    }

    @Test
    void shouldGenerateEmail() {
        Schema<String> schema = new Schema<>();
        schema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "email");
        schema.setPattern("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
        String generated = StringGenerator.generateExactLength(schema, "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}", 200);

        Assertions.assertThat(generated).hasSize(200);
    }

    @Test
    void shouldGenerateEmailBasedOnMixMax() {
        Schema<String> schema = new Schema<>();
        schema.setPattern("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
        schema.setMaxLength(100);
        schema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "email");
        String generated = StringGenerator.generateValueBasedOnMinMax(schema);

        Assertions.assertThat(generated).hasSize(100);
    }

    @Test
    void shouldGenerateWithInnerDollarSign() {
        String pattern = "^([0-1]\\d|2[0-3]):[0-5]\\d$:[0-5]\\d$";
        String generated = StringGenerator.generate(pattern, -1, -1);
        Assertions.assertThat(generated).hasSize(8);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "'(^$)|^(((\\+|00)(9[976]\\d|8[987530]\\d|6[987]\\d|5[90]\\d|42\\d|3[875]\\d|2[98654321]\\d|9[8543210]|8[6421]|6[6543210]|5[87654321]|4[987654310]|3[9643210]|2[70]|7|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$)'; 1; 6000; 1; 6000",
            "'(^$)|^(((\\+|00)(9[976]\\d|8[987530]\\d|6[987]\\d|5[90]\\d|42\\d|3[875]\\d|2[98654321]\\d|9[8543210]|8[6421]|6[6543210]|5[87654321]|4[987654310]|3[9643210]|2[70]|7|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$)'; -1; -1; 1; 6000",
            "'^(?!\\s*$).+'; 1; 128; 1; 128",
            "'^(?!\\s*$).+'; -1; -1; 1; 300",
            "'arn:aws:logs:[a-z\\-0-9]*:[0-9]{12}:log-group:([\\.\\-_/#A-Za-z0-9]+):\\*$'; 47; 562; 47; 562",
            "'arn:aws:logs:[a-z\\-0-9]*:[0-9]{12}:log-group:([\\.\\-_/#A-Za-z0-9]+):\\*$'; -1; -1; 1; 562",
            ".*(^arn:((aws)|(aws-cn)|(aws-us-gov)):s3:::)([a-zA-Z0-9_-]+$).*; 1; 6000; 1; 6000",
            ".*(^arn:((aws)|(aws-cn)|(aws-us-gov)):s3:::)([a-zA-Z0-9_-]+$).*; -1; -1; 1; 6000",
            "[^\\r\\n]; 1; 1; 1; 1", "^arn:[^:]{1,63}:ec2:[^:]{0,63}:[^:]{0,63}:subnet\\/subnet-[0-9a-f]{8,17}$|^$; 2; 100; 2; 100",
            "[^\\r\\n]; -1; -1; 1; 1", "^arn:[^:]{1,63}:ec2:[^:]{0,63}:[^:]{0,63}:subnet\\/subnet-[0-9a-f]{8,17}$|^$; -1; -1; 2; 350",
            "(?=^.{8,64}$)((?=.*\\d)(?=.*[A-Z])(?=.*[a-z])|(?=.*\\d)(?=.*[^A-Za-z0-9\\s])(?=.*[a-z])|(?=.*[^A-Za-z0-9\\s])(?=.*[A-Z])(?=.*[a-z])|(?=.*\\d)(?=.*[A-Z])(?=.*[^A-Za-z0-9\\s]))^.*; 1; 512; 1; 512",
            "(?=^.{8,64}$)((?=.*\\d)(?=.*[A-Z])(?=.*[a-z])|(?=.*\\d)(?=.*[^A-Za-z0-9\\s])(?=.*[a-z])|(?=.*[^A-Za-z0-9\\s])(?=.*[A-Z])(?=.*[a-z])|(?=.*\\d)(?=.*[A-Z])(?=.*[^A-Za-z0-9\\s]))^.*; -1; -1; 1; 512",
            "^urn:tdm:(([a-z]{2}-(gov-)?[a-z]{4,9}-[0-9]{1,3}/[0-9]+/)*[\\p{Alnum}_]+(/[\\p{Alnum}_]+)*):([\\p{Alpha}]*):([\\p{Alnum}_]+(/[\\p{Alnum}_]+)*)$; 1; 200; 1; 200",
            "^urn:tdm:(([a-z]{2}-(gov-)?[a-z]{4,9}-[0-9]{1,3}/[0-9]+/)*[\\p{Alnum}_]+(/[\\p{Alnum}_]+)*):([\\p{Alpha}]*):([\\p{Alnum}_]+(/[\\p{Alnum}_]+)*)$; -1; -1; 1; 400",
            "^$|/.*; 1; 1024; 1; 1024",
            "^$|/.*; -1; -1; 1; 1024",
            "https://[a-zA-Z0-9-.]*\\.amazon(aws)?\\.com[/]?; 1; 1024; 1; 1024",
            "https://[a-zA-Z0-9-.]*\\.amazon(aws)?\\.com[/]?; -1; -1; 1; 1024",
            "^\\s*<(.|\\n)*SignalProcessingNotification(.|\\n)*>\\s*$; 1; 256; 1; 256",
            "^\\s*<(.|\\n)*SignalProcessingNotification(.|\\n)*>\\s*$; -1; -1; 1; 400",
            "^([\\+-]?\\d{4}(?!\\d{2}\\b))((-?)((0[1-9]|1[0-2])(\\3([12]\\d|0[1-9]|3[01]))?|W([0-4]\\d|5[0-2])(-?[1-7])?|(00[1-9]|0[1-9]\\d|[12]\\d{2}|3([0-5]\\d|6[1-6])))([T\\s]((([01]\\d|2[0-3])((:?)[0-5]\\d)?|24\\:?00)([\\.,]\\d+(?!:))?)?(\\17[0-5]\\d([\\.,]\\d+)?)?([zZ]|([\\+-])([01]\\d|2[0-3]):?([0-5]\\d)?)?)?)?$; 1; 20; 1; 20",
            "^([\\+-]?\\d{4}(?!\\d{2}\\b))((-?)((0[1-9]|1[0-2])(\\3([12]\\d|0[1-9]|3[01]))?|W([0-4]\\d|5[0-2])(-?[1-7])?|(00[1-9]|0[1-9]\\d|[12]\\d{2}|3([0-5]\\d|6[1-6])))([T\\s]((([01]\\d|2[0-3])((:?)[0-5]\\d)?|24\\:?00)([\\.,]\\d+(?!:))?)?(\\17[0-5]\\d([\\.,]\\d+)?)?([zZ]|([\\+-])([01]\\d|2[0-3]):?([0-5]\\d)?)?)?)?$; -1; -1; 1; 300",
            ".*(^TVA([1-9][0-9]?|1[0-9]{2})$).*; 1; 10; 1; 10",
            ".*(^TVA([1-9][0-9]?|1[0-9]{2})$).*; -1; -1; 1; 100",
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$; 1; 50; 1; 50",
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$; -1; -1; 1; 400",
            "^(http(s)?:\\/\\/)([\\w\\-])+(\\.[\\w\\-]+)+[/#?]?.*$; 1; 100; 1; 100",
            "^(http(s)?:\\/\\/)([\\w\\-])+(\\.[\\w\\-]+)+[/#?]?.*$; -1; -1; 1; 10000",
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$; 1; 100; 1; 100",
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$; -1; -1; 1; 400",
            "^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$; 1; 20; 1; 20",
            "^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$; -1; -1; 1; 20",
            "^\\(?\\d{3}\\)?[-.\\s]?\\d{3}[-.\\s]?\\d{4}$; 1; 30; 1; 30",
            "^\\(?\\d{3}\\)?[-.\\s]?\\d{3}[-.\\s]?\\d{4}$; -1; -1; 1; 30",
            "^(?=.*[A-Za-z])(?=.*\\d)[A-Za-z\\d]{8,}$; 1; 50; 1; 50",
            "^(?=.*[A-Za-z])(?=.*\\d)[A-Za-z\\d]{8,}$; -1; -1; 1; 400",
            "^#?([A-Fa-f0-9]{6}|[A-Fa-f0-9]{3})$; 1; 10; 1; 10",
            "^#?([A-Fa-f0-9]{6}|[A-Fa-f0-9]{3})$; -1; -1; 1; 10",
            "^(?:4[0-9]{12}(?:[0-9]{3})?|5[1-5][0-9]{14}|3[47][0-9]{13}|6(?:011|5[0-9]{2})[0-9]{12})$; 1; 30; 1; 30",
            "^(?:4[0-9]{12}(?:[0-9]{3})?|5[1-5][0-9]{14}|3[47][0-9]{13}|6(?:011|5[0-9]{2})[0-9]{12})$; -1; -1; 1; 30",
            "^\\d{3}-\\d{2}-\\d{4}$; 1; 30; 1; 30",
            "^\\d{3}-\\d{2}-\\d{4}$; -1; -1; 1; 30",
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$; 1; 64; 1; 64",
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$; -1; -1; 1; 64"
    }, delimiter = ';')
    void shouldGenerateRegex(String pattern, int minSize, int maxSize, int expectedMinSize, int expectedMaxSize) {
        String generated = StringGenerator.generate(pattern, minSize, maxSize);

        Assertions.assertThat(generated.trim())
                .hasSizeBetween(expectedMinSize, expectedMaxSize)
                .matches(CatsModelUtils.compilePattern(pattern));
    }

    @Test
    void shouldHaveSizeOne() {
        String pattern = "^[^\\u0000-\\u00FF]$";
        String generated = StringGenerator.generate(pattern, -1, -1);
        Assertions.assertThat(generated).hasSize(1).matches(pattern);
    }

    @ParameterizedTest(name = "{index} => initial=''{0}'', min={1}, max={2}, expectedResult=''{3}'', expectedLengthMin={4}, expectedLengthMax={5}")
    @CsvSource(value = {
            "NULL, 0, 0, NULL, -1, -1",
            "NULL, -1, -1, NULL, -1, -1",
            "NULL, 5, 5, aaaaa, 5, 5",
            "NULL, 5, 10, , 5, 10",
            "'', 0, 0, '', -1, -1",
            "'', -1, -1, '', -1, -1",
            "'', 5, 5, aaaaa, 5, 5",
            "'', 5, 10, , 5, 10",
            "'   ', 5, 5, aaaaa, 5, 5",
            "'   ', 5, 10, , 5, 10",
            "test, 10, 5, , 10, 10",
            "test, 4, 4, test, 4, 4",
            "test, 8, 8, , 8, 8",
            "test, 5, 10, , 5, 10",
            "test, 1, 3, , 1, 3",
            "test, -1, 5, test, -1, -1",
            "test, 5, -1, testt, 5, 5",
            "a, 1000, 1000, , 1000, 1000",
            "abc, 1000, 2000, , 1000, 2000",
            "longinitialstring, 5, 10, , 5, 10",
            "hi, 5, 5, , 5, 5",
            "hello, 3, 3, hel, 3, 3"
    }, nullValues = "NULL")
    void testComposeString(String initial, int min, int max, String expectedResult, int expectedLengthMin, int expectedLengthMax) {
        String result = StringGenerator.composeString(initial, min, max);

        if (expectedResult != null && !expectedResult.isEmpty()) {
            Assertions.assertThat(result).isEqualTo(expectedResult);
        } else if (expectedLengthMin >= 0 && expectedLengthMax >= 0) {
            Assertions.assertThat(result.length())
                    .as("Result length should be between %d and %d", expectedLengthMin, expectedLengthMax)
                    .isBetween(expectedLengthMin, expectedLengthMax);
        } else {
            Assertions.assertThat(result).isEqualTo(initial);
        }
    }

    @Test
    void shouldGenerateUsingRegexpGen() {
        String generated = StringGenerator.generateUsingRegexpGen(new StringGenerator.GeneratorParams("^[a-zA-Z0-9]{5,10}$", 5, 10, "^[a-zA-Z0-9]{5,10}$"));

        Assertions.assertThat(generated).matches("^[a-zA-Z0-9]{5,10}$").hasSizeBetween(5, 10);
    }

    @Test
    void shouldCoverFixedLengthUriEmailComplexRegexAndLargerStackMatch() {
        Assertions.assertThat(StringGenerator.generateFixedLengthEmail(25)).contains("@").hasSize(25);
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(8)).hasSize(8);
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30)).hasSize(30).matches("^(https?|ftp|file)://.+");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "^http://.+", true)).hasSize(30).startsWith("http://");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "^https://.+", true)).hasSize(30).startsWith("https://");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "^[a-z]+://.+", true)).hasSize(30).startsWith("https://");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "^https?://.+", false)).hasSize(30).matches("^https?://.+");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "^[a-z]+://.+", false)).hasSize(30).matches("^(https?|ftp|file)://.+");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "[unclosed", true)).hasSize(30).startsWith("https://");
        Assertions.assertThat(StringGenerator.generateFixedLengthUri(30, "[unclosed", false)).hasSize(30).startsWith("https://");
        Assertions.assertThat(StringGenerator.removeLookaheadAssertions("(?=abc)(?!def)(?<=ghi)(?<!jkl)mno")).isNotBlank();

        StringSchema uriSchema = new StringSchema();
        uriSchema.setPattern("^https?://.*$");
        uriSchema.setMinLength(30);
        uriSchema.setMaxLength(10);
        uriSchema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "callbackUri");
        Assertions.assertThat(StringGenerator.generateValueBasedOnMinMax(uriSchema)).hasSize(30).matches("^https?://.*$");

        StringSchema urlSchema = new StringSchema();
        urlSchema.setPattern("^[a-z]+://.+$");
        urlSchema.setMaxLength(40);
        urlSchema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "challengeUrl");
        Assertions.assertThat(StringGenerator.generateExactLength(urlSchema, "^[a-z]+://.+$", 40)).hasSize(40).startsWith("https://");

        StringSchema fixedHostUrlSchema = new StringSchema();
        fixedHostUrlSchema.setPattern("^https://www\\.test\\.com$");
        fixedHostUrlSchema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "fixedUrl");
        String fixedHostGenerated = StringGenerator.generateExactLength(fixedHostUrlSchema, "^https://www\\.test\\.com$", 20);
        Assertions.assertThat(fixedHostGenerated).matches("^https://www\\.test\\.com$");

        StringSchema emailSchema = new StringSchema();
        emailSchema.setPattern("^[a-z]+@[a-z]+\\.[a-z]+$");
        emailSchema.setMinLength(25);
        emailSchema.setMaxLength(25);
        emailSchema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "userEmail");
        Assertions.assertThat(StringGenerator.generateValueBasedOnMinMax(emailSchema)).contains("@");

        StringSchema pwdSchema = new StringSchema();
        pwdSchema.setPattern("^(?=.*[A-Z]).{16,}$");
        pwdSchema.setMinLength(20);
        pwdSchema.setMaxLength(20);
        pwdSchema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "userPassword");
        Assertions.assertThat(StringGenerator.generateValueBasedOnMinMax(pwdSchema)).startsWith("catsISC00l#");

        BooleanSupplier match = () -> "abc".matches("^[a-z]+$");
        Boolean workerMatch = ReflectionTestUtils.invokeMethod(StringGenerator.class, "matchWithLargerStack", match);
        Assertions.assertThat(workerMatch).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "cats, at, true",
            "cats, ^cat, true",
            "cats, s$, true",
            "cats, ^at$, false",
            "cats, [0-9], false"
    })
    void shouldCheckSubstringMatchWithContainsPattern(String value, String regex, boolean expected) {
        Assertions.assertThat(StringGenerator.containsPattern(value, Pattern.compile(regex)))
                .isEqualTo(expected);
    }

    @Test
    void shouldGenerateStringsForComplexLookaheadPatterns() {
        String azurePasswordRegex = "^(?=.*[a-z])(?=.*[A-Z])(?=.*[!@#$%\\^&\\*\\(\\)])[a-zA-Z\\d!@#$%\\^&\\*\\(\\)]{12,123}$";
        String generated = StringGenerator.generate(azurePasswordRegex, -1, -1);

        Assertions.assertThat(generated).matches(azurePasswordRegex);
    }

    @Test
    void shouldGenerateSingleCharForAnchoredSingleCharPatternsEvenWithLargeMaxLength() {
        String drive = StringGenerator.generate("^[A-Z]$", 0, 256);
        Assertions.assertThat(drive).hasSize(1).matches("^[A-Z]$");

        String token = StringGenerator.generate("^[\\w+=.:@\\-\\/]$", 1, 2048);
        Assertions.assertThat(token).hasSize(1).matches("^[\\w+=.:@\\-\\/]$");
    }

    @Test
    void shouldAvoidIsoControlCharsWhenGeneratingNegatedCharacterClassPatterns() {
        String pattern = "[^\\s@]+@[^\\s@]+\\.[^\\s@]+";
        for (int i = 0; i < 10; i++) {
            String generated = StringGenerator.generate(pattern, 6, 64);
            Assertions.assertThat(generated).matches(pattern);
            Assertions.assertThat(generated.codePoints().anyMatch(Character::isISOControl)).isFalse();
        }
    }

    @Test
    void shouldRemoveOnlyActualLookaroundAssertionsWhenPreparingFallbackRegex() {
        Assertions.assertThat(StringGenerator.stripLookaroundAssertions("(?i)[a-z]{3}")).isEqualTo("(?i)[a-z]{3}");
        Assertions.assertThat(StringGenerator.stripLookaroundAssertions("a(?=b)(?<!c)b(?!d)"))
                .isEqualTo("ab");
        Assertions.assertThat(StringGenerator.stripLookaroundAssertions(null)).isNull();
    }

    @Test
    void shouldGenerateTextWithTheLineBreaksRequiredByThePattern() {
        String pattern = "-{5}BEGIN CERTIFICATE-{5}\\u000D?\\u000A([A-Za-z0-9/+]{64}\\u000D?\\u000A)*[A-Za-z0-9/+]{1,64}={0,2}\\u000D?\\u000A-{5}END CERTIFICATE-{5}(\\u000D?\\u000A)?";

        String certificate = StringGenerator.generate(pattern, 1, 8192);

        Assertions.assertThat(certificate).matches(pattern).hasSizeLessThanOrEqualTo(8192);
        Assertions.assertThat(StringGenerator.generate("[a-z\\s]{5,9}", 5, 9)).doesNotContainPattern("\\p{Cntrl}");
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "/^[a-z]{5}$/gi", "/^[a-z]{5}$/g", "/^[A-Z]{5}/", "/^[a-z]{5}/im", "^[a-z]+\\n[a-z]+$", "^[a-z]+\\r\\n[a-z]+$", "^a\\tb$", "^a[\\n]b$", "^[a-z]+\\u000A[a-z]+$", "^a\\\\nb$"})
    void shouldGenerateValuesForLiteralsAndEscapedLineBreaks(String pattern) {
        String generated = StringGenerator.generate(pattern, 1, 30);

        Assertions.assertThat(CatsModelUtils.compilePattern(pattern).matcher(generated).matches()).as(generated).isTrue();
    }

    @Test
    void shouldPatchLookaheadsAndHandleWorkerStackRetryFailures() {
        String patched = ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "satisfyPositiveLookaheads", "zzzz", List.of("[0-9]", "[A-Z]", "[unclosed"));
        Assertions.assertThat(patched).matches("^[0-9][A-Z]zz$");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "satisfyPositiveLookaheads", "a", List.of("[0-9]", "[A-Z]"))).isEqualTo("a");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "sampleAtomCharacter", "[unclosed")).isNull();

        Boolean overflowResult = ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "matchWithLargerStack", (BooleanSupplier) () -> {
                    throw new StackOverflowError("deep");
                });
        Assertions.assertThat(overflowResult).isFalse();

        Assertions.assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "matchWithLargerStack", (BooleanSupplier) () -> {
                    throw new IllegalArgumentException("bad regex");
                })).isInstanceOf(IllegalArgumentException.class);

        Assertions.assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(
                StringGenerator.class, "matchWithLargerStack", (BooleanSupplier) () -> {
                    throw new AssertionError("fatal");
                })).isInstanceOf(AssertionError.class);

        Thread.currentThread().interrupt();
        try {
            Boolean interruptedResult = ReflectionTestUtils.invokeMethod(
                    StringGenerator.class, "matchWithLargerStack", (BooleanSupplier) () -> true);
            Assertions.assertThat(interruptedResult).isFalse();
        } finally {
            Thread.interrupted();
        }
    }
}
