package com.endava.cats.generator.format.api;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

@QuarkusTest
class ValidDataFormatTest {
    @Inject
    ValidDataFormat validDataFormat;

    @Inject
    Instance<OpenAPIFormat> openAPIFormats;


    @ParameterizedTest
    @CsvSource({"ipAddress,IPV4Generator", "ip_address,IPV4Generator", "privateIpAddress,IPV4Generator", "IpAddress,IPV4Generator",
            "macAddress,MACAddressGenerator", "mac_address,MACAddressGenerator", "hardwareAddress,MACAddressGenerator",
            "walletAddress,HexAddressGenerator", "contract_address,HexAddressGenerator",
            "homeAddress,AddressGenerator", "sip_address,AddressGenerator", "DigestTipAddress,AddressGenerator"})
    void shouldResolveAddressLikeNamesToASingleGenerator(String propertyName, String expectedGenerator) {
        List<ValidDataFormatGenerator> matching = validDataFormat.getGenerators(new Schema<>(), "parent#" + propertyName);

        Assertions.assertThat(matching).singleElement()
                .satisfies(generator -> Assertions.assertThat(generator.getClass().getSimpleName()).startsWith(expectedGenerator));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSelectGeneratorsInTheSameOrderRegardlessOfRegistrationOrder() {
        ValidDataFormatGenerator first = new NamedGenerator.First();
        ValidDataFormatGenerator second = new NamedGenerator.Second();
        Instance<ValidDataFormatGenerator> forward = Mockito.mock(Instance.class);
        Mockito.when(forward.stream()).thenAnswer(_ -> Stream.of(first, second));
        Instance<ValidDataFormatGenerator> backward = Mockito.mock(Instance.class);
        Mockito.when(backward.stream()).thenAnswer(_ -> Stream.of(second, first));

        Assertions.assertThat(new ValidDataFormat(forward).getGenerators(new Schema<>(), "shared")).containsExactly(first, second);
        Assertions.assertThat(new ValidDataFormat(backward).getGenerators(new Schema<>(), "shared")).containsExactly(first, second);
        Assertions.assertThat(new ValidDataFormat(backward).generate(new Schema<>(), "shared")).isEqualTo("first");
    }

    private abstract static class NamedGenerator implements ValidDataFormatGenerator {
        @Override
        public boolean appliesTo(String format, String propertyName) {
            return "shared".equals(propertyName);
        }

        @Override
        public Object generate(Schema<?> schema) {
            return getClass().getSimpleName().toLowerCase(Locale.ROOT);
        }

        private static final class First extends NamedGenerator {
        }

        private static final class Second extends NamedGenerator {
        }
    }

    @ParameterizedTest
    @CsvSource({"city,true", "CITY,true", "cityName,true", "city_name,true", "other#city,true",
            "iban,true", "IBAN,true", "other#iban,true",
            "bic,true", "BIC,true", "swift,true", "bic_code,true", "other#swift_code,true", "other#bank_identifier_code,true", "other#bank_identifier,true", "other#bank_code,true"
    })
    void shouldReturnOneGeneratorWithProperty(String propertyName) {
        List<ValidDataFormatGenerator> validDataFormatList = validDataFormat.getGenerators(new Schema<>(), propertyName);
        Assertions.assertThat(validDataFormatList).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
            "city", "iban", "swift", "bic",
            "isin", "iso6166", "lei", "iso17442", "aba", "routing-number", "routingNumber", "rtn",
            "mcc", "iso18245", "merchant-category-code", "ulid", "jwt", "jws", "base64url",
            "sha256", "sha-256", "arn", "aws-arn", "imei", "orcid", "doi",
            "char", "commonmark", "markdown", "date-time-local", "local-date-time",
            "decimal", "decimal128", "html", "http-date", "ipv4-cidr", "ipv6-cidr",
            "media-range", "time-local", "local-time", "e164", "language", "byte", "binary",
            "sf-binary", "sf-boolean", "sf-string", "sf-token"
    })
    void shouldReturnOneGeneratorWithFormat(String format) {
        Schema<?> schema = new Schema<>();
        schema.setFormat(format);
        List<ValidDataFormatGenerator> validDataFormatList = validDataFormat.getGenerators(schema, "");
        Assertions.assertThat(validDataFormatList).hasSize(1);
        Assertions.assertThat(validDataFormat.generate(schema, "")).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({
            "isin,IsinGenerator", "security#isinCode,IsinGenerator",
            "lei,LeiGenerator", "entity#legalEntityIdentifier,LeiGenerator",
            "routingNumber,RoutingNumberGenerator", "bank#aba_routing_number,RoutingNumberGenerator", "transitNumber,RoutingNumberGenerator",
            "mcc,MerchantCategoryCodeGenerator", "merchant#merchantCategoryCode,MerchantCategoryCodeGenerator",
            "ulid,UlidGenerator", "event#requestUlid,UlidGenerator",
            "jwt,JwtGenerator", "auth#idToken,JwtGenerator", "accessToken,JwtGenerator", "refresh_token,JwtGenerator",
            "sha256,Sha256Generator", "file#sha256Hash,Sha256Generator", "sha256Checksum,Sha256Generator",
            "arn,AwsArnGenerator", "iam#roleArn,AwsArnGenerator", "topicArn,AwsArnGenerator",
            "imei,ImeiGenerator", "device#imeiNumber,ImeiGenerator",
            "orcid,OrcidGenerator", "author#orcidId,OrcidGenerator",
            "doi,DoiGenerator", "paper#digitalObjectIdentifier,DoiGenerator",
            "markdown,CommonMarkGenerator", "doc#commonmark,CommonMarkGenerator",
            "localDateTime,DateTimeLocalGenerator", "event#date_time_local,DateTimeLocalGenerator",
            "localTime,TimeLocalGenerator", "schedule#time_local,TimeLocalGenerator",
            "httpDate,HttpDateGenerator", "header#http_date,HttpDateGenerator",
            "ipv6Cidr,IPV6CidrGenerator", "network#ipv6Subnet,IPV6CidrGenerator",
            "networkCidr,IPAddressRangeGenerator", "arrivalTime,TimeOfDayGenerator"
    })
    void shouldResolveUniqueGeneratorForNewProperties(String propertyName, String expectedSimpleName) {
        List<ValidDataFormatGenerator> generators = validDataFormat.getGenerators(new Schema<>(), propertyName);
        Assertions.assertThat(generators)
                .hasSize(1)
                .first()
                .extracting(g -> g.getClass().getSimpleName())
                .isEqualTo(expectedSimpleName);
    }

    @ParameterizedTest
    @CsvSource({
            "date-time-local,createdAt,DateTimeLocalGenerator",
            "date-time-local,arrivalTime,DateTimeLocalGenerator",
            "date-time-local,localDateTime,DateTimeLocalGenerator",
            "time-local,arrivalTime,TimeLocalGenerator",
            "time-local,localTime,TimeLocalGenerator",
            "time-local,createdAt,TimeLocalGenerator",
            "http-date,modifiedAt,HttpDateGenerator",
            "http-date,httpDate,HttpDateGenerator",
            "unixtime,createdAt,UnixtimeGenerator",
            "unixtime,unixTime,UnixtimeGenerator",
            "date-time,createdAt,DateTimeGenerator",
            "ipv6-cidr,ipv6Cidr,IPV6CidrGenerator",
            "ipv6-cidr,networkCidr,IPV6CidrGenerator",
            "ipv6-cidr,serverIpv6,IPV6CidrGenerator",
            "ipv4-cidr,clientIp,IPAddressRangeGenerator",
            "cidr,clientIp,IPAddressRangeGenerator",
            "base64url,base64Url,Base64UrlGenerator",
            "uri-reference,avatarUri,URIReferenceGenerator",
            "uri-template,endpointUrl,URITemplateGenerator",
            "iri,profileUrl,IRIGenerator",
            "iri-reference,resourceLink,IRIReferenceGenerator",
            "idn-email,userEmail,IdnEmailGenerator",
            "e164,phoneNumber,PhoneNumberGenerator",
            "media-range,contentType,ContentTypeGenerator",
            "html,description,HtmlGenerator",
            "html,body,HtmlGenerator",
            "commonmark,description,CommonMarkGenerator",
            "markdown,body,CommonMarkGenerator",
            "uuid,country_id,UUIDGenerator",
            "date-time,schedule,DateTimeGenerator"
    })
    void shouldNotClashOnCombinedFormatAndPropertyName(String format, String propertyName, String expectedSimpleName) {
        Schema<?> schema = new Schema<>();
        schema.setFormat(format);
        List<ValidDataFormatGenerator> generators = validDataFormat.getGenerators(schema, propertyName);
        Assertions.assertThat(generators)
                .hasSize(1)
                .first()
                .extracting(g -> g.getClass().getSimpleName())
                .isEqualTo(expectedSimpleName);
    }

    @Test
    void shouldNeverClashAcrossAllDeclaredOpenAPIFormats() {
        List<String> declaredFormats = openAPIFormats.stream()
                .flatMap(openAPIFormat -> openAPIFormat.matchingFormats().stream())
                .filter(format -> format != null && !format.isBlank())
                .distinct()
                .toList();

        Assertions.assertThat(declaredFormats).isNotEmpty();
        for (String format : declaredFormats) {
            Schema<?> schema = new Schema<>();
            schema.setFormat(format);
            List<ValidDataFormatGenerator> matches = validDataFormat.getGenerators(schema, "");
            Assertions.assertThat(matches)
                    .as("Format '%s' matched multiple generators: %s", format, matches)
                    .hasSizeLessThanOrEqualTo(1);
        }
    }

    @Test
    void shouldUseSubstringMatchingForSchemaPatternAndReturnNullWhenPatternDoesNotMatch() {
        Schema<String> matchingUnanchoredSchema = new Schema<>();
        matchingUnanchoredSchema.setPattern("[a-z]+");
        Assertions.assertThat(validDataFormat.generate(matchingUnanchoredSchema, "password")).isNotNull();

        Schema<String> nonMatchingSchema = new Schema<>();
        nonMatchingSchema.setPattern("^[0-9]+$");
        Assertions.assertThat(validDataFormat.generate(nonMatchingSchema, "password")).isNull();
    }

    @Test
    void shouldAdaptCasingWhenFormatGeneratedValueFailsCaseSensitivePattern() {
        Schema<String> uppercaseUuid = new Schema<>();
        uppercaseUuid.setType("string");
        uppercaseUuid.setFormat("uuid");
        uppercaseUuid.setPattern("^[{(]?[0-9A-F]{8}[-]?([0-9A-F]{4}[-]?){3}[0-9A-F]{12}[)}]?$");

        Object generated = validDataFormat.generate(uppercaseUuid, "id");
        Assertions.assertThat(generated).isInstanceOf(String.class);
        Assertions.assertThat(generated.toString())
                .matches("^[{(]?[0-9A-F]{8}[-]?([0-9A-F]{4}[-]?){3}[0-9A-F]{12}[)}]?$");
        Assertions.assertThatCode(() -> UUID.fromString(generated.toString())).doesNotThrowAnyException();

        Schema<String> incompatibleUuidPattern = new Schema<>();
        incompatibleUuidPattern.setType("string");
        incompatibleUuidPattern.setFormat("uuid");
        incompatibleUuidPattern.setPattern("^[0-9]+$");
        Assertions.assertThat(validDataFormat.generate(incompatibleUuidPattern, "id")).isNull();
    }

    @Test
    void shouldGenerateExactLengthUsingRegisteredFormatGenerators() {
        Schema<String> currencySchema = new Schema<>();
        currencySchema.setPattern("^[A-Z]{3}$");
        String currency = validDataFormat.generateExactLength(currencySchema, "currency", 3).orElseThrow();
        Assertions.assertThat(currency).hasSize(3).matches("^[A-Z]{3}$");
        Assertions.assertThatCode(() -> java.util.Currency.getInstance(currency)).doesNotThrowAnyException();

        Schema<String> countrySchema = new Schema<>();
        countrySchema.setPattern("^[A-Z]{2,3}$");
        Assertions.assertThat(validDataFormat.generateExactLength(countrySchema, "issuerCountry", 2))
                .isPresent()
                .get()
                .satisfies(code -> Assertions.assertThat(java.util.Set.of(java.util.Locale.getISOCountries())).contains(code));
        Assertions.assertThat(validDataFormat.generateExactLength(countrySchema, "billingCountry", 3))
                .isPresent()
                .get()
                .satisfies(code -> Assertions.assertThat(code).hasSize(3).matches("^[A-Z]{3}$"));

        Schema<String> extNamedCurrency = new Schema<>();
        extNamedCurrency.setPattern("^[A-Z]{3}$");
        extNamedCurrency.addExtension(com.endava.cats.util.CatsModelUtils.X_CATS_FIELD_NAME, "currency");
        Assertions.assertThat(validDataFormat.generateExactLength(extNamedCurrency, null, 3)).isPresent();

        Schema<String> numericCurrency = new Schema<>();
        numericCurrency.setPattern("^[0-9]{3}$");
        Assertions.assertThat(validDataFormat.generateExactLength(numericCurrency, "currency", 3)).isEmpty();
        Assertions.assertThat(validDataFormat.generateExactLength(currencySchema, "currency", 5)).isEmpty();
        Assertions.assertThat(validDataFormat.generateExactLength(null, "currency", 3)).isEmpty();
    }

    @Test
    void shouldGenerateValuesByFormatNameAndHandleBlankOrUnknownNames() {
        Assertions.assertThat(validDataFormat.generateByFormatName(null)).isEmpty();
        Assertions.assertThat(validDataFormat.generateByFormatName("   ")).isEmpty();
        Assertions.assertThat(validDataFormat.generateByFormatName("---")).isEmpty();
        Assertions.assertThat(validDataFormat.generateByFormatName("unknown-format-xyz")).isEmpty();

        Assertions.assertThat(validDataFormat.generateByFormatName("cardnumber"))
                .isPresent().get().asString().matches("\\d{15,16}");
        Assertions.assertThat(validDataFormat.generateByFormatName("card-number"))
                .isPresent().get().asString().matches("\\d{15,16}");
        Assertions.assertThat(validDataFormat.generateByFormatName("IBAN"))
                .isPresent().get().asString().matches("[A-Z]{2}[0-9A-Z]{10,}");
    }

    @Test
    void shouldHandleInvalidRegexBlankPatternAndNoNameOrFormatInExactLength() {
        Schema<String> invalidRegexSchema = new Schema<>();
        invalidRegexSchema.setPattern("[unclosed");
        Assertions.assertThat(validDataFormat.generate(invalidRegexSchema, "password")).isNotNull();

        Schema<String> unnamedNoFormat = new Schema<>();
        Assertions.assertThat(validDataFormat.generateExactLength(unnamedNoFormat, "  ", 3)).isEmpty();
        Assertions.assertThat(validDataFormat.generateExactLength(unnamedNoFormat, "currency", 0)).isEmpty();

        Schema<String> extNullName = new Schema<>();
        extNullName.setExtensions(Map.of("other-ext", "val"));
        Assertions.assertThat(validDataFormat.generateExactLength(extNullName, null, 3)).isEmpty();

        Schema<String> noPatternCurrency = new Schema<>();
        Assertions.assertThat(validDataFormat.generateExactLength(noPatternCurrency, "currency", 3))
                .isPresent().get().asString().hasSize(3);

        Schema<String> unanchoredPatternCurrency = new Schema<>();
        unanchoredPatternCurrency.setPattern("[A-Z]");
        Assertions.assertThat(validDataFormat.generateExactLength(unanchoredPatternCurrency, "currency", 3))
                .isPresent().get().asString().hasSize(3).matches("^[A-Z]{3}$");

        Schema<String> brokenPatternCurrency = new Schema<>();
        brokenPatternCurrency.setPattern("[unclosed");
        Assertions.assertThat(validDataFormat.generateExactLength(brokenPatternCurrency, "currency", 3))
                .isPresent().get().asString().hasSize(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleNullGeneratorsByteArraysAndNullGeneratedValues() {
        ValidDataFormat emptyFormat = new ValidDataFormat(null);
        Assertions.assertThat(emptyFormat.getRegisteredShorthandFormats()).isEmpty();
        Assertions.assertThat(emptyFormat.generateByFormatName("iban")).isEmpty();

        ValidDataFormatGenerator bytesGen = new ValidDataFormatGenerator() {
            @Override
            public Object generate(Schema<?> schema) {
                return "raw".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public boolean appliesTo(String format, String propertyName) {
                return "rawbytes".equals(format);
            }

            @Override
            public List<String> shorthandAliases() {
                return List.of("rawbytes", "   ", "---");
            }
        };
        ValidDataFormatGenerator nullGen = new ValidDataFormatGenerator() {
            @Override
            public Object generate(Schema<?> schema) {
                return null;
            }

            @Override
            public boolean appliesTo(String format, String propertyName) {
                return "alwaysnull".equals(format);
            }

            @Override
            public List<String> shorthandAliases() {
                return List.of("alwaysnull");
            }
        };

        Instance<ValidDataFormatGenerator> mockInstance = Mockito.mock(Instance.class);
        Mockito.when(mockInstance.stream()).thenAnswer(_ -> Stream.of(bytesGen, nullGen));
        ValidDataFormat customFormat = new ValidDataFormat(mockInstance);

        Assertions.assertThat(customFormat.generateByFormatName("rawbytes")).contains("cmF3");
        Assertions.assertThat(customFormat.generateByFormatName("alwaysnull")).isEmpty();
        Assertions.assertThat(customFormat.getRegisteredShorthandFormats()).contains("rawbytes", "alwaysnull");
    }

    @Test
    void shouldNotCrashWhenPropertyGeneratorReceivesUnsupportedJavaRegexPattern() {
        Schema<String> pcreSchema = new Schema<>();
        pcreSchema.setType("string");
        pcreSchema.setPattern("^[A-Za-z \\p{Han}\\p{Katakana}\\p{Hiragana}\\p{Hangul}-]*$");

        Assertions.assertThatCode(() -> validDataFormat.generate(pcreSchema, "firstName"))
                .doesNotThrowAnyException();
        Assertions.assertThat(DataFormat.matchesPatternOrNull(pcreSchema, "Alice")).isEqualTo("Alice");
    }
}
