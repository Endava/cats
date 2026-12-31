package com.endava.cats.io.util;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class FormEncoderTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldCreateEmptyFormEncodedContentWhenParamsNull() throws IOException {
        HttpContent content = FormEncoder.createHttpContent(null);

        Assertions.assertThat(content.getContentType()).startsWith("application/x-www-form-urlencoded");
        Assertions.assertThat(content.stringContent()).isEmpty();
    }

    @Test
    void shouldEncodeNestedMapsCollectionsArraysPrimitivesEnumsAndNulls() throws IOException {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("plain", "hello world");
        nested.put("bracket[sub]", "nestedValue");

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("nullField", null);
        params.put("nested", nested);
        params.put("list", List.of("a", "b"));
        params.put("emptyList", List.of());
        params.put("refArray", new String[]{"x", "y"});
        params.put("primArray", new int[]{1, 2});
        params.put("method", HttpMethod.POST);
        params.put("count", 42);

        HttpContent content = FormEncoder.createHttpContent(params);

        Assertions.assertThat(content.getContentType()).startsWith("application/x-www-form-urlencoded");
        Assertions.assertThat(content.stringContent())
                .contains("nullField=")
                .contains("nested[plain]=hello+world")
                .contains("nested[bracket][[sub]]=nestedValue")
                .contains("list[0]=a&list[1]=b")
                .contains("emptyList=")
                .contains("refArray[0]=x&refArray[1]=y")
                .contains("primArray[0]=1&primArray[1]=2")
                .contains("method=POST")
                .contains("count=42");
    }

    @Test
    void shouldSwitchToMultipartWhenParamsContainFileOrInputStream() throws IOException {
        Path file = tempDir.resolve("upload.txt");
        Files.writeString(file, "hello-file", StandardCharsets.UTF_8);

        Map<String, Object> fileParams = new LinkedHashMap<>();
        fileParams.put("title", "report");
        fileParams.put("file", file.toFile());
        HttpContent fileContent = FormEncoder.createHttpContent(fileParams);
        Assertions.assertThat(fileContent.getContentType()).startsWith("multipart/form-data; boundary=");
        Assertions.assertThat(fileContent.stringContent()).contains("hello-file").contains("report");

        Map<String, Object> streamParams = new LinkedHashMap<>();
        streamParams.put("stream", new ByteArrayInputStream("hello-stream".getBytes(StandardCharsets.UTF_8)));
        HttpContent streamContent = FormEncoder.createHttpContent(streamParams);
        Assertions.assertThat(streamContent.getContentType()).startsWith("multipart/form-data; boundary=");
        Assertions.assertThat(streamContent.stringContent()).contains("hello-stream");
    }

    @Test
    void shouldHandleNullCollectionAndNullValuesInCreateQueryString() {
        Assertions.assertThat(FormEncoder.createQueryString(null)).isEmpty();
        Assertions.assertThat(FormEncoder.createQueryString(Collections.emptyList())).isEmpty();
        Assertions.assertThat(FormEncoder.createQueryString(List.of(
                new KeyValuePair<>("key[0]", null)))).isEqualTo("key[0]=null");
    }

    @Test
    void shouldPreserveEmptyNestedMapsAndArraysOfEmptyMaps() throws IOException {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("recording", Map.of());
        params.put("custom_fields", List.of(Map.of(), Map.of()));

        HttpContent content = FormEncoder.createHttpContent(params);

        Assertions.assertThat(content.stringContent())
                .contains("recording=%7B%7D")
                .contains("custom_fields[0]=%7B%7D&custom_fields[1]=%7B%7D");

        HttpContent emptyRoot = FormEncoder.createHttpContent(Map.of());
        Assertions.assertThat(emptyRoot.stringContent()).isEmpty();
    }
}
