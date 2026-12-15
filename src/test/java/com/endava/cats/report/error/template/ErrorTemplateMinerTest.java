package com.endava.cats.report.error.template;

import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@QuarkusTest
class ErrorTemplateMinerTest {
    private static final List<String> FIXTURE = List.of(
            "Cluster cluster-1 cannot be found.",
            "Cannot invoke \"String.getBytes()\" because \"extraData\" is null",
            "Cluster cluster-1& cannot be found.",
            "Cannot invoke \"String.length()\" because \"val\" is null",
            "Cluster cluster-1\u200b cannot be found.",
            "Cannot invoke \"java.math.BigInteger.bitLength()\" because \"value\" is null",
            "Cluster cluster-1 could not be found.",
            "Topic 'orders' already exists.");

    @Test
    void shouldGeneralizeEchoedValuesIntoOneTemplate() {
        List<ErrorTemplate> templates = mine(500, "Cluster c1 cannot be found.", "Cluster c2 cannot be found.");

        Assertions.assertThat(templates).extracting(ErrorTemplate::text).containsOnly("Cluster <*> cannot be found.");
        Assertions.assertThat(templates.getFirst().id()).isEqualTo(templates.getLast().id()).hasSize(8);
    }

    @Test
    void shouldKeepDistinctCrashSitesApart() {
        List<ErrorTemplate> templates = mine(500, FIXTURE.get(1), FIXTURE.get(3), FIXTURE.get(5));

        Assertions.assertThat(templates).extracting(ErrorTemplate::id).doesNotHaveDuplicates();
    }

    @Test
    void shouldNotKeepGeneralizingByChaining() {
        List<ErrorTemplate> templates = mine(400, "a b c d e", "a X c d e", "a X c Y e");

        Assertions.assertThat(templates.get(0).id()).isEqualTo(templates.get(1).id());
        Assertions.assertThat(templates.get(2).id()).isNotEqualTo(templates.get(0).id());
    }

    static Stream<Arguments> differentPartitions() {
        return Stream.of(
                Arguments.of(sample("", 500, "{\"title\":\"TypeA\",\"detail\":\"failed\"}"), sample("", 500, "{\"title\":\"TypeB\",\"detail\":\"failed\"}")),
                Arguments.of(sample("", 500, "failed hard"), sample("", 502, "failed hard")));
    }

    @ParameterizedTest
    @MethodSource("differentPartitions")
    void shouldNeverMergeAcrossPartitions(ErrorSample first, ErrorSample second) {
        List<ErrorTemplate> templates = ErrorTemplateMiner.mine(List.of(first, second));

        Assertions.assertThat(templates.getFirst()).isNotEqualTo(templates.getLast());
    }

    @Test
    void shouldLearnTemplatesSeparatelyPerScope() {
        List<ErrorTemplate> templates = ErrorTemplateMiner.mine(List.of(
                sample("Reason A", 500, "user u1 is locked"), sample("Reason A", 500, "user u2 is locked"),
                sample("Reason B", 500, "user u1 is locked")));

        Assertions.assertThat(templates).extracting(ErrorTemplate::text)
                .containsExactly("user <*> is locked", "user <*> is locked", "user u1 is locked");
    }

    @Test
    void shouldGroupTheSameWayRegardlessOfObservationOrder() {
        Map<String, Integer> reference = groupIndexByMessage(FIXTURE);

        Assertions.assertThat(groupIndexByMessage(FIXTURE.reversed())).isEqualTo(reference);
        Assertions.assertThat(groupIndexByMessage(IntStream.range(0, FIXTURE.size())
                .mapToObj(index -> FIXTURE.get((index * 3) % FIXTURE.size())).toList())).isEqualTo(reference);
    }

    @Test
    void shouldProduceStableIdsAcrossRuns() {
        Assertions.assertThat(mine(500, FIXTURE.toArray(String[]::new))).isEqualTo(mine(500, FIXTURE.toArray(String[]::new)));
    }

    @Test
    void shouldRenderTypeStackFrameAndEmptyBodies() {
        ErrorSample withFrame = sample("", 500, "{\"title\":\"NullPointerException\",\"detail\":\"boom\",\"trace\":\"at com.acme.Svc.run(Svc.java:1)\"}");
        ErrorSample empty = sample("", 404, "");

        Assertions.assertThat(ErrorTemplateMiner.mine(List.of(withFrame, empty))).extracting(ErrorTemplate::text)
                .containsExactly("NullPointerException: boom @ com.acme.Svc.run@Svc.java:1", "[Empty response body]");
    }

    @Test
    void shouldCollapseQuotedMutatedFieldNamesWhileKeepingNonMutatedCrashSitesSeparate() {
        List<ErrorTemplate> quotedFields = ErrorTemplateMiner.mine(List.of(
                sampleWithMutation(400, "failed to parse JSON input: duplicate key 'MaxVersions' in object", "{\"max_versions\":1}", "body.max_versions"),
                sampleWithMutation(400, "failed to parse JSON input: duplicate key 'key' in object", "{\"key\":\"v\"}", "body.key"),
                sampleWithMutation(400, "failed to parse JSON input: duplicate key 'nonce' in object", "{\"key\":\"v\",\"nonce\":\"n\"}", "body.nonce")));

        Assertions.assertThat(quotedFields).extracting(ErrorTemplate::text)
                .containsOnly("failed to parse JSON input: duplicate key <*> in object");

        List<ErrorTemplate> leadingMutatedFields = ErrorTemplateMiner.mine(List.of(
                sampleWithMutation(400, "'name' must not be blank", "{\"name\":\"\"}", "body.name"),
                sampleWithMutation(400, "'email' must not be blank", "{\"email\":\"\"}", "body.email")));
        Assertions.assertThat(leadingMutatedFields).extracting(ErrorTemplate::text)
                .containsOnly("<*> must not be blank");

        List<ErrorTemplate> nonMutatedCrashSites = mine(500,
                "Cannot read properties of undefined (reading 'id')",
                "Cannot read properties of undefined (reading 'name')");
        Assertions.assertThat(nonMutatedCrashSites).extracting(ErrorTemplate::id).doesNotHaveDuplicates();

        List<ErrorTemplate> codeTypes = mine(400,
                "Failed to convert value to required type 'java.lang.Integer'",
                "Failed to convert value to required type 'java.lang.Double'");
        Assertions.assertThat(codeTypes).extracting(ErrorTemplate::id).doesNotHaveDuplicates();
    }

    @Test
    void shouldKeepCrashSitesSeparateWhenTheirIdentifiersMatchMutatedFields() {
        List<ErrorTemplate> templates = ErrorTemplateMiner.mine(List.of(
                sampleWithMutation(500, "Cannot read property 'width' on configuration", "{\"width\":1}", "body.width"),
                sampleWithMutation(500, "Cannot read property 'height' on configuration", "{\"height\":1}", "body.height")));

        Assertions.assertThat(templates).extracting(ErrorTemplate::text).containsExactly(
                "Cannot read property 'width' on configuration", "Cannot read property 'height' on configuration");
        Assertions.assertThat(templates).extracting(ErrorTemplate::id).doesNotHaveDuplicates();
    }

    @Test
    void shouldKeepPinnedNonMutatedSampleSeparateFromGeneralizedMutatedFieldsRegardlessOfOrder() {
        ErrorSample mutatedName = sampleWithMutation(500, "duplicate key 'name' in object", "{\"name\":\"a\"}", "body.name");
        ErrorSample mutatedNonce = sampleWithMutation(500, "duplicate key 'nonce' in object", "{\"nonce\":\"b\"}", "body.nonce");
        ErrorSample pinnedInternal = sample("", 500, "duplicate key 'name' in object");

        List<ErrorTemplate> order1 = ErrorTemplateMiner.mine(List.of(mutatedName, pinnedInternal, mutatedNonce));
        List<ErrorTemplate> order2 = ErrorTemplateMiner.mine(List.of(mutatedName, mutatedNonce, pinnedInternal));
        List<ErrorTemplate> order3 = ErrorTemplateMiner.mine(List.of(pinnedInternal, mutatedName, mutatedNonce));

        Assertions.assertThat(order1).extracting(ErrorTemplate::text)
                .containsExactly("duplicate key <*> in object", "duplicate key 'name' in object", "duplicate key <*> in object");
        Assertions.assertThat(order2).extracting(ErrorTemplate::text)
                .containsExactly("duplicate key <*> in object", "duplicate key <*> in object", "duplicate key 'name' in object");
        Assertions.assertThat(order3).extracting(ErrorTemplate::text)
                .containsExactly("duplicate key 'name' in object", "duplicate key <*> in object", "duplicate key <*> in object");
    }

    @Test
    void shouldRetainFallbackDetailsForAnEmptyResponseBody() {
        var signature = ErrorSignatureMasker.signatureOf("", "Response timed out", RequestVocabulary.EMPTY);

        Assertions.assertThat(ErrorTemplate.textOf(signature)).isEqualTo("[Empty response body] (Response timed out)");
    }

    /**
     * Maps each message to a canonical group number (the index of the first message sharing its template), so two
     * groupings can be compared independently of the order the messages were mined in.
     */
    private static Map<String, Integer> groupIndexByMessage(List<String> messages) {
        List<ErrorTemplate> templates = mine(500, messages.toArray(String[]::new));
        Map<String, String> idByMessage = IntStream.range(0, messages.size()).boxed()
                .collect(Collectors.toMap(messages::get, index -> templates.get(index).id()));
        return FIXTURE.stream().collect(Collectors.toMap(Function.identity(),
                message -> FIXTURE.stream().map(idByMessage::get).toList().indexOf(idByMessage.get(message))));
    }

    private static List<ErrorTemplate> mine(int status, String... messages) {
        return ErrorTemplateMiner.mine(Stream.of(messages).map(message -> sample("", status, message)).toList());
    }

    private static ErrorSample sample(String scope, int status, String body) {
        return new ErrorSample(scope, status, ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.EMPTY));
    }

    private static ErrorSample sampleWithMutation(int status, String body, String payload, String mutatedField) {
        RequestVocabulary vocabulary = RequestVocabulary.from(payload, "/items", "/items", List.of(mutatedField));
        return new ErrorSample("", status, ErrorSignatureMasker.signatureOf(body, null, vocabulary));
    }
}
