package com.endava.cats.fuzzer.contract;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

@QuarkusTest
class RegexSemanticsAndPortabilityLinterTest {
    private TestCaseListener testCaseListener;
    private RegexSemanticsAndPortabilityLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new RegexSemanticsAndPortabilityLinter(testCaseListener);
    }

    @Test
    void shouldSkipWhenOpenApiIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReportInfoForPortableAnchoredPatternsAndProtectedRequiredStrings() {
        Schema<?> createReq = new Schema<>().type("object")
                .required(List.of("code", "email", "status", "label", "plainName", "serverId"))
                .properties(Map.of(
                        "code", new Schema<>().type("string").pattern("^[A-Z]{2}$"),
                        "email", new Schema<>().type("string").format("email"),
                        "status", new Schema<>().type("string")._enum(List.of("ACTIVE", "INACTIVE")),
                        "label", new Schema<>().type("string").pattern(".*\\S.*"),
                        "plainName", new Schema<>().type("string").minLength(1),
                        "serverId", new Schema<>().type("string").readOnly(true)
                ));
        Schema<?> respOnly = new Schema<>().type("object")
                .required(List.of("description"))
                .properties(Map.of("description", new Schema<>().type("string")));

        Operation post = new Operation()
                .addParametersItem(new Parameter().name("tenant").in("header").required(true)
                        .schema(new Schema<>().type("string").pattern("^[a-z0-9-]+$")))
                .addParametersItem(new Parameter().name("optionalFilter").in("query").required(false)
                        .schema(new Schema<>().type("string")))
                .requestBody(new RequestBody().content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/CreateReq")))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/RespOnly"))))));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components().addSchemas("CreateReq", createReq).addSchemas("RespOnly", respOnly))
                .paths(new Paths().addPathItem("/items", new PathItem().post(post)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All regex patterns and required request strings satisfy portability and safety checks"));
    }

    @Test
    void shouldReportWarningsForNonEcmaReDoSUnanchoredAndBlankStrings() {
        Schema<?> badReq = new Schema<>().type("object")
                .required(List.of("unicodeName", "redosField", "unanchored", "noPattern", "blankAccepting", "invalidSyntax"))
                .properties(Map.of(
                        "unicodeName", new Schema<>().type("string").pattern("^[^\\p{C}]+$"),
                        "redosField", new Schema<>().type("string").pattern("^([a-z]+)+$"),
                        "unanchored", new Schema<>().type("string").pattern("[A-Z]+"),
                        "noPattern", new Schema<>().type("string").minLength(1),
                        "blankAccepting", new Schema<>().type("string").pattern("^[A-Za-z ]{1,2}$").maxLength(2),
                        "invalidSyntax", new Schema<>().type("string").pattern("[unclosed")
                ));

        Operation post = new Operation()
                .addParametersItem(new Parameter().name("q").in("query").required(true)
                        .schema(new Schema<>().type("string").pattern("^[A-Za-z ]+$")))
                .addParametersItem(new Parameter().name("plainParam").in("query").required(true)
                        .schema(new Schema<>().type("string")))
                .requestBody(new RequestBody().content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/BadReq")))));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components().addSchemas("BadReq", badReq))
                .paths(new Paths().addPathItem("/items", new PathItem().post(post)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Regex portability or blank-string validation issues found"),
                Mockito.argThat((String msg) -> msg.contains("ECMA-262")
                        && msg.contains("ReDoS")
                        && msg.contains("unanchored")
                        && msg.contains("still accepts whitespace-only values")
                        && msg.contains("Parameter 'q' (in: query) of POST /items")
                        && !msg.contains("noPattern")
                        && !msg.contains("plainParam")
                        && !msg.contains("invalidSyntax"))
        );
    }

    @ParameterizedTest
    @CsvSource({
            "'^[^\\p{C}]+$', true",
            "'(?i)^abc$', true",
            "'\\Aabc\\z', true",
            "'^(?>abc)+$', true",
            "'^[a-z]++$', true",
            "'^(?:abc|def)$', false",
            "'^(?!foo)[a-z]+$', false",
            "'^\\\\p{notEscape}$', false"
    })
    void shouldDetectNonEcma262ConstructsAccurately(String regex, boolean expected) {
        Assertions.assertThat(RegexSemanticsAndPortabilityLinter.hasNonEcma262Construct(regex)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "'^([a-z]+)+$', true",
            "'^(\\w{1,})*$', true",
            "'^([a-z]+)*$', true",
            "'^[a-z0-9-]+$', false",
            "'^https?://[A-Za-z0-9.-]+(:[0-9]+)?(/.*)?$', false",
            "'^([a-z]{1,5})+$', false"
    })
    void shouldDetectNestedQuantifierReDoSAccurately(String regex, boolean expected) {
        Assertions.assertThat(RegexSemanticsAndPortabilityLinter.hasNestedQuantifierReDoS(regex)).isEqualTo(expected);
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("RegexSemanticsAndPortabilityLinter");
        Assertions.assertThat(linter.description()).contains("ECMA-262").contains("ReDoS");
    }
}
