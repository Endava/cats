package com.endava.cats.report;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import io.quarkus.test.junit.QuarkusTest;
import org.apache.commons.text.StringEscapeUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class TestCaseReportRendererTest {
    private static final int LIMIT = 64 * 1024;

    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource(value = ReportingArguments.ReportFormat.class, names = {"HTML_JS", "HTML_ONLY"})
    void shouldPointToTheJsonInsteadOfEmbeddingALargeBinaryBodyInHtml(ReportingArguments.ReportFormat format) throws Exception {
        CatsTestCase testCase = uploadTestCase(10 * 1024 * 1024);
        String encodedBody = testCase.getRequest().getEncodedBody();

        exporter(format).writeTestCase(testCase);

        String html = StringEscapeUtils.unescapeHtml4(Files.readString(directory.resolve("Test12.html")));
        assertThat(html.length()).isLessThan(LIMIT);
        assertThat(html).contains("The request body is 10.0 MB", "href=\"Test12.json\"", "cats replay Test12 --curl")
                .doesNotContain("base64 --decode");
        assertThat(CatsTestCase.readTestCaseFile(directory.resolve("Test12.json"))).hasValueSatisfying(saved ->
                assertThat(saved.getRequest().getEncodedBody()).isEqualTo(encodedBody));
    }

    @ParameterizedTest
    @EnumSource(value = ReportingArguments.ReportFormat.class, names = {"HTML_JS", "HTML_ONLY"})
    void shouldKeepTheCompleteCurlForSmallBinaryBodies(ReportingArguments.ReportFormat format) throws Exception {
        CatsTestCase testCase = uploadTestCase(LIMIT);

        exporter(format).writeTestCase(testCase);

        assertThat(StringEscapeUtils.unescapeHtml4(Files.readString(directory.resolve("Test12.html"))))
                .contains(testCase.getRequest().toCurlCommand()).doesNotContain("too large to show here");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"message\":\"line\\nbreak\"}", "plain\ntext\r\nwith lines", "猫 lone \uD83D"})
    void shouldRememberTheNumberOfLinesOfTheSavedJson(String body) throws Exception {
        CatsTestCase testCase = uploadTestCase(16);
        testCase.setResponse(CatsResponse.builder().responseCode(400).body(body).build());

        exporter(ReportingArguments.ReportFormat.HTML_JS).writeTestCase(testCase);

        long lines = Files.readString(directory.resolve("Test12.json")).chars().filter(character -> character == '\n').count() + 1;
        assertThat(CatsTestCaseSummary.fromCatsTestCase(testCase).getSavedLines()).isEqualTo((int) lines);
        assertThat(Files.readString(directory.resolve("Test12.json"))).doesNotContain("savedLines");
    }

    @ParameterizedTest
    @CsvSource({"65536,", "65537,64 KB", "1048575,1023 KB", "1048576,1.0 MB", "10486086,10.0 MB"})
    void shouldDescribeOnlyBodiesAboveTheLimit(int size, String expected) {
        assertThat(renderer().omittedBodySize(uploadTestCase(size)).orElse(null)).isEqualTo(expected);
    }

    @Test
    void shouldNotReportAnOmittedBodyWhenCurlDoesNotSendIt() {
        CatsTestCase testCase = uploadTestCase(LIMIT * 2);
        testCase.getRequest().setOmitRequestBody(true);

        assertThat(renderer().omittedBodySize(testCase)).isEmpty();
    }

    @Test
    void shouldNotReportAnOmittedBodyWhenMaskingRemovesItFromCurl() {
        CatsTestCase testCase = uploadTestCase(LIMIT * 2);
        testCase.getRequest().setPayload("{\"password\":\"private-value\"}");

        ReportingArguments arguments = new ReportingArguments();
        ReflectionTestUtils.setField(arguments, "maskFields", Set.of("password"));
        TestCaseReportRenderer renderer = new TestCaseReportRenderer(arguments);

        assertThat(renderer.curl(testCase)).doesNotContain("base64 --decode", "private-value");
        assertThat(renderer.omittedBodySize(testCase)).isEmpty();
    }

    @Test
    void shouldNotReportAnOmittedBodyForTextPayloads() {
        CatsTestCase testCase = uploadTestCase(1);
        testCase.getRequest().setEncodedBody(null);
        testCase.getRequest().setPayload("a".repeat(LIMIT * 2));

        assertThat(renderer().omittedBodySize(testCase)).isEmpty();
    }

    private static TestCaseReportRenderer renderer() {
        return new TestCaseReportRenderer(new ReportingArguments());
    }

    private static CatsTestCase uploadTestCase(int size) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 12");
        testCase.setFuzzer("MultipartOversizedFile");
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("https://service.test/files").payload("{\"file\":\"file.bin\"}")
                .encodedBody(Base64.getEncoder().encodeToString(new byte[size])).build());
        testCase.setResponse(CatsResponse.builder().responseCode(413).body("{}").build());
        return testCase;
    }

    private TestCaseExporter exporter(ReportingArguments.ReportFormat format) throws Exception {
        ReportingArguments arguments = new ReportingArguments();
        TestCaseExporter exporter = format == ReportingArguments.ReportFormat.HTML_JS
                ? new TestCaseExporterHtmlJs(arguments, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments())
                : new TestCaseExporterHtmlOnly(arguments, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        exporter.appVersion = "test";
        exporter.initPath(directory.toString());
        return exporter;
    }
}
