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

        store.record("/v2/languages", body);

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

        store.record("/api/categories", body);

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

        store.record("/items", json.toString());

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

        store.record("/auth/login", body);

        Assertions.assertThat(store.valuesForField("token")).isEmpty();
        Assertions.assertThat(store.valuesForField("password")).isEmpty();
        Assertions.assertThat(store.valuesForField("apiKey")).isEmpty();
        Assertions.assertThat(store.valuesForField("authorization")).isEmpty();
        Assertions.assertThat(store.valuesForField("code")).containsExactly("PUBLIC_CODE");
    }
}
