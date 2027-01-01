package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

@QuarkusTest
class ResponseVocabularyStoreTest {

    private ResponseVocabularyStore store;
    private RuntimeResourcePool resourcePool;

    @BeforeEach
    void setup() throws Exception {
        store = new ResponseVocabularyStore();
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        resourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
    }

    @Test
    void shouldExtractScalarVocabularyFromCollectionResponseAndMatchResourceNoun() {
        String body = """
                [
                  {"name": "English (US)", "code": "en", "longCode": "en-US"},
                  {"name": "German (Germany)", "code": "de", "longCode": "de-DE"},
                  {"name": "French", "code": "fr", "longCode": "fr"}
                ]
                """;

        store.recordResponse("/v2/languages", body);

        Assertions.assertThat(store.valuesForField("longCode")).containsExactly("en-US", "de-DE", "fr");
        Assertions.assertThat(store.valuesForField("language")).contains("en-US", "de-DE", "fr", "en", "de");
        Assertions.assertThat(store.valuesForField("altLanguages")).contains("en-US", "de-DE", "fr");
        Assertions.assertThat(store.valuesForField("languageCode")).contains("en-US", "de-DE", "en", "de");
    }

    @Test
    void shouldExtractVocabularyFromNestedObjectArraysAndFilterNoise() {
        String body = """
                {
                  "categories": [
                    {"code": "BOOKS", "active": true, "html": "<p>ignore</p>", "blank": "   "},
                    {"code": "MUSIC", "active": false, "longText": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                  ]
                }
                """;

        store.recordResponse("/api/categories", body);

        Assertions.assertThat(store.valuesForField("code")).containsExactly("BOOKS", "MUSIC");
        Assertions.assertThat(store.valuesForField("category")).contains("BOOKS", "MUSIC");
        Assertions.assertThat(store.valuesForField("active")).isEmpty();
        Assertions.assertThat(store.valuesForField("html")).isEmpty();
        Assertions.assertThat(store.valuesForField("blank")).isEmpty();
        Assertions.assertThat(store.valuesForField("longText")).isEmpty();
    }

    @Test
    void shouldEnforcePerKeyValueBoundAndClearCleanly() {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < 80; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"code\":\"VAL_").append(i).append("\"}");
        }
        json.append(']');

        store.recordResponse("/items", json.toString());

        List<Object> values = store.valuesForField("code");
        Assertions.assertThat(values).hasSizeLessThanOrEqualTo(ResponseVocabularyStore.MAX_VALUES_PER_KEY);
        Assertions.assertThat(values).contains("VAL_0");

        store.clear();
        Assertions.assertThat(store.valuesForField("code")).isEmpty();
    }

    @Test
    void shouldPopulateVocabularyInRuntimeResourcePoolOn2xxOnlyAndClearOnReset() {
        ServiceData getLanguages = ServiceData.builder()
                .relativePath("/v2/languages")
                .httpMethod(HttpMethod.GET)
                .payload("{}")
                .build();
        CatsRequest request = CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/languages").payload("{}").build();

        resourcePool.observe(getLanguages, request, CatsResponse.builder()
                .responseCode(500)
                .body("[{\"longCode\":\"bad-XX\"}]")
                .build());
        Assertions.assertThat(resourcePool.vocabularyValuesForField("language")).isEmpty();

        resourcePool.observe(getLanguages, request, CatsResponse.builder()
                .responseCode(200)
                .body("[{\"name\":\"English (US)\",\"code\":\"en\",\"longCode\":\"en-US\"},{\"name\":\"German\",\"code\":\"de\",\"longCode\":\"de-DE\"}]")
                .build());
        Assertions.assertThat(resourcePool.vocabularyValuesForField("language")).contains("en-US", "de-DE");

        resourcePool.clear();
        Assertions.assertThat(resourcePool.vocabularyValuesForField("language")).isEmpty();
    }

    @Test
    void shouldNeverStoreSensitiveCredentialOrTokenFields() {
        String body = """
                {
                  "token": "eyJhbGciOiJIUzI1NiJ9.secret",
                  "password": "s3cr3tPassword",
                  "apiKey": "live_key_12345",
                  "authorization": "Bearer xyz",
                  "code": "PUBLIC_CODE"
                }
                """;

        store.recordResponse("/auth/login", body);

        Assertions.assertThat(store.valuesForField("token")).isEmpty();
        Assertions.assertThat(store.valuesForField("password")).isEmpty();
        Assertions.assertThat(store.valuesForField("apiKey")).isEmpty();
        Assertions.assertThat(store.valuesForField("authorization")).isEmpty();
        Assertions.assertThat(store.valuesForField("code")).containsExactly("PUBLIC_CODE");
    }

    @Test
    void shouldRankSiblingCodeKeysByDistinctCardinalityAndInterleaveWithoutStarvation() {
        StringBuilder languages = new StringBuilder("[");
        for (int i = 0; i < 80; i++) {
            if (i > 0) {
                languages.append(',');
            }
            String shortCode = "l" + (i % 10);
            String longCode = shortCode + "-R" + i;
            languages.append("{\"code\":\"").append(shortCode).append("\",\"longCode\":\"").append(longCode).append("\"}");
        }
        languages.append(']');

        store.recordResponse("/v2/languages", languages.toString());

        List<Object> values = store.valuesForField("language");
        Assertions.assertThat(values).hasSize(ResponseVocabularyStore.MAX_VALUES_PER_KEY);
        Assertions.assertThat(values.getFirst()).isEqualTo("l0-R0");
        Assertions.assertThat(values).anyMatch(v -> "l0".equals(v));
        Assertions.assertThat(values).anyMatch(v -> "l5".equals(v));
        Assertions.assertThat(values).anyMatch(v -> String.valueOf(v).contains("-R"));
    }

    @Test
    void shouldGeneralizeSiblingInterleavingAndCompoundTieBreakToCountriesAndAirports() {
        StringBuilder countries = new StringBuilder("[");
        for (int i = 0; i < 70; i++) {
            if (i > 0) {
                countries.append(',');
            }
            countries.append("{\"cca2\":\"C").append(i).append("\",\"cca3\":\"CTY").append(i).append("\"}");
        }
        countries.append(']');
        store.recordResponse("/v3/countries", countries.toString());

        List<Object> countryValues = store.valuesForField("country");
        Assertions.assertThat(countryValues).hasSize(ResponseVocabularyStore.MAX_VALUES_PER_KEY);
        Assertions.assertThat(countryValues).anyMatch(v -> String.valueOf(v).startsWith("CTY"));
        Assertions.assertThat(countryValues).anyMatch(v -> String.valueOf(v).matches("C\\d+"));

        store.clear();
        String airports = """
                [
                  {"iata": "JFK", "icao": "KJFK"},
                  {"iata": "LHR", "icao": "EGLL"},
                  {"iata": "CDG", "icao": "LFPG"}
                ]
                """;
        store.recordResponse("/v1/airports", airports);
        Assertions.assertThat(store.valuesForField("airport")).contains("JFK", "KJFK", "LHR", "EGLL");

        store.clear();
        String regions = """
                [
                  {"code": "EU", "regionCode": "EU-WEST-1"},
                  {"code": "US", "regionCode": "US-EAST-1"}
                ]
                """;
        store.recordResponse("/v1/regions", regions);
        Assertions.assertThat(store.valuesForField("region").getFirst()).isEqualTo("EU-WEST-1");
    }

    @Test
    void shouldPrioritizeHigherCardinalityShorterKeyAndIgnoreSensitiveKeySuffixes() {
        String payload = """
                [
                  {"code": "A1", "regionCode": "EU", "privateKey": "priv_1", "accessKey": "acc_1"},
                  {"code": "A2", "regionCode": "EU"},
                  {"code": "A3", "regionCode": "US"},
                  {"code": "A4", "regionCode": "US"}
                ]
                """;
        store.recordResponse("/v1/zones", payload);

        List<Object> zoneValues = store.valuesForField("zone");
        Assertions.assertThat(zoneValues.getFirst()).isEqualTo("A1");
        Assertions.assertThat(zoneValues).contains("A1", "A2", "A3", "A4", "EU", "US");
        Assertions.assertThat(store.valuesForField("privateKey")).isEmpty();
        Assertions.assertThat(store.valuesForField("accessKey")).isEmpty();
    }

    @Test
    void shouldMineBoundedObservedFreeTextFrom2xxResponsesAndFilterNoise() {
        String body = """
                [
                  {
                    "title": "High-performance wireless ergonomic keyboard",
                    "description": "Designed for long coding sessions with tactile switches, aluminum chassis, and multi-device pairing support.",
                    "summary": "short",
                    "body": "<p>HTML should be ignored</p>",
                    "comment": "{\\"json\\": true}",
                    "password": "this is a long secret password value"
                  }
                ]
                """;
        store.recordResponse("/v1/products", body);

        Assertions.assertThat(store.observedFreeTextValues())
                .containsExactly(
                        "High-performance wireless ergonomic keyboard",
                        "Designed for long coding sessions with tactile switches, aluminum chassis, and multi-device pairing support.");

        store.clear();
        Assertions.assertThat(store.observedFreeTextValues()).isEmpty();
    }

    @Test
    void shouldBoostWinningSourceKeyAndDemoteFailingSourceKeyPerOperationAndField() {
        String body = """
                [
                  {"code": "en", "longCode": "en-US"},
                  {"code": "de", "longCode": "de-DE"},
                  {"code": "fr", "longCode": "fr-FR"}
                ]
                """;
        store.recordResponse("/v2/languages", body);

        store.recordFeedback("POST /v2/check", "language", "code", 400);
        store.recordFeedback("POST /v2/check", "language", "longcode", 200);
        store.recordFeedback("POST /v2/legacy", "language", "code", 200);
        store.recordFeedback("POST /v2/legacy", "language", "longcode", 400);
        store.recordFeedback("POST /v2/legacy", "language", "code", 500);

        List<Object> modern = store.candidatesForField("POST /v2/check", "language").stream()
                .map(VocabularyCandidate::value).toList();
        Assertions.assertThat(modern.subList(0, 3)).containsExactly("en-US", "de-DE", "fr-FR");
        Assertions.assertThat(modern.subList(3, 6)).containsExactly("en", "de", "fr");

        List<Object> legacy = store.candidatesForField("POST /v2/legacy", "language").stream()
                .map(VocabularyCandidate::value).toList();
        Assertions.assertThat(legacy.subList(0, 3)).containsExactly("en", "de", "fr");
        Assertions.assertThat(legacy.subList(3, 6)).containsExactly("en-US", "de-DE", "fr-FR");

        List<VocabularyCandidate> multiSource = List.of(
                new VocabularyCandidate("en", "code"),
                new VocabularyCandidate("auto", VocabularyCandidate.SOURCE_DESCRIPTION));
        store.recordFeedback("POST /v2/check", "language", VocabularyCandidate.SOURCE_DESCRIPTION, 200);
        store.recordFeedback("POST /v2/check", "language", VocabularyCandidate.SOURCE_DESCRIPTION, 200);
        Assertions.assertThat(store.rankCandidates("POST /v2/check", "language", multiSource).getFirst().value())
                .isEqualTo("auto");
    }

    @Test
    void shouldPassivelyLearnAcceptedVocabularySourceFrom2xxAnd4xxPoolObservations() {
        ServiceData getCountries = ServiceData.builder().relativePath("/v3/countries").httpMethod(HttpMethod.GET).payload("{}").build();
        CatsRequest getReq = CatsRequest.builder().httpMethod("GET").url("http://localhost/v3/countries").payload("{}").build();
        resourcePool.observe(getCountries, getReq, CatsResponse.builder()
                .responseCode(200)
                .body("[{\"cca2\":\"US\",\"cca3\":\"USA\"},{\"cca2\":\"DE\",\"cca3\":\"DEU\"},{\"cca2\":\"FR\",\"cca3\":\"FRA\"}]")
                .build());

        ServiceData postShip = ServiceData.builder().relativePath("/v3/shipments").httpMethod(HttpMethod.POST).payload("{}").build();
        resourcePool.observe(postShip,
                CatsRequest.builder().httpMethod("POST").url("http://localhost/v3/shipments").payload("{\"country\":\"US\"}").build(),
                CatsResponse.builder().responseCode(400).body("{\"error\":\"Expected ISO-3 country code\"}").build());
        resourcePool.observe(postShip,
                CatsRequest.builder().httpMethod("POST").url("http://localhost/v3/shipments").payload("{\"country\":\"USA\"}").build(),
                CatsResponse.builder().responseCode(200).body("{\"id\":\"ship-1\"}").build());

        List<Object> ranked = resourcePool.vocabularyCandidatesForField("POST /v3/shipments", "country").stream()
                .map(VocabularyCandidate::value).toList();
        Assertions.assertThat(ranked.subList(0, 3)).containsExactly("USA", "DEU", "FRA");
    }

    @Test
    void shouldNotFalselyBlameSourceKeyWhenValueIsSharedAcrossSiblingKeys() {
        store.recordResponse("/v2/languages", "[{\"code\":\"fr\",\"longCode\":\"fr\"},{\"code\":\"en\",\"longCode\":\"en-US\"}]");

        store.recordObservedOutcome("POST /v2/check", "{\"language\":\"fr\"}", 400);

        Assertions.assertThat(store.feedbackScoreFor("POST /v2/check", "language", "longcode")).isEqualTo(0.5);
        Assertions.assertThat(store.feedbackScoreFor("POST /v2/check", "language", "code")).isEqualTo(0.5);
    }

    @Test
    void shouldSkipSensitiveBareArrayNounsAndNotPenalizeUnmutatedSiblingsOnFuzzedRequests() {
        store.recordResponse("/v1/tokens", "[\"tok_live_secret_123\", \"tok_live_secret_456\"]");
        Assertions.assertThat(store.valuesForField("token")).isEmpty();

        store.recordResponse("/v2/languages", "[{\"code\":\"en\",\"longCode\":\"en-US\"}]");
        store.recordObservedOutcome("POST /v2/check", "{\"language\":\"en-US\",\"amount\":\"bad\"}", 400, Set.of("amount"));
        Assertions.assertThat(store.feedbackScoreFor("POST /v2/check", "language", "longcode")).isEqualTo(0.5);

        store.recordObservedOutcome("POST /v2/check", "{\"language\":\"en-US\",\"amount\":10}", 200, Set.of("language"));
        Assertions.assertThat(store.feedbackScoreFor("POST /v2/check", "language", "longcode")).isGreaterThan(0.5);

        store.recordResponse("/v1/tiers", "[{\"tier\":5},{\"tier\":5.0}]");
        Assertions.assertThat(store.valuesForField("tier")).hasSize(1);
    }
}
