package com.endava.cats.io.util;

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
import java.util.List;

@QuarkusTest
class HttpContentTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldBuildFormUrlEncodedContentAndExposeStringContent() {
        HttpContent content = HttpContent.buildFormURLEncodedContent(List.of(
                new KeyValuePair<>("name", "alice smith"),
                new KeyValuePair<>("role", "admin")));

        Assertions.assertThat(content.getContentType())
                .isEqualTo("application/x-www-form-urlencoded;charset=UTF-8");
        Assertions.assertThat(content.stringContent()).isEqualTo("name=alice+smith&role=admin");
        Assertions.assertThat(content.getByteArrayContent()).isEqualTo(content.stringContent().getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void shouldRejectNullCollection() {
        Assertions.assertThatNullPointerException()
                .isThrownBy(() -> HttpContent.buildFormURLEncodedContent(null));
        Assertions.assertThatNullPointerException()
                .isThrownBy(() -> HttpContent.buildMultipartFormDataContent(null));
        Assertions.assertThatNullPointerException()
                .isThrownBy(() -> HttpContent.buildMultipartFormDataContent(null, "b"));
    }

    @Test
    void shouldBuildMultipartContentForFileInputStreamAndStringEntries() throws IOException {
        Path file = tempDir.resolve("sample.txt");
        Files.writeString(file, "file-body", StandardCharsets.UTF_8);

        List<KeyValuePair<String, Object>> entries = List.of(
                new KeyValuePair<>("field", "plain-value"),
                new KeyValuePair<>("doc", file.toFile()),
                new KeyValuePair<>("stream", new ByteArrayInputStream("stream-body".getBytes(StandardCharsets.UTF_8))));

        HttpContent withExplicitBoundary = HttpContent.buildMultipartFormDataContent(entries, "fixed-boundary");
        Assertions.assertThat(withExplicitBoundary.getContentType())
                .isEqualTo("multipart/form-data; boundary=fixed-boundary");
        Assertions.assertThat(withExplicitBoundary.stringContent())
                .contains("name=\"field\"\r\n\r\nplain-value\r\n")
                .contains("name=\"doc\"; filename=\"sample.txt\"")
                .contains("file-body")
                .contains("name=\"stream\"; filename=\"blob\"")
                .contains("stream-body")
                .endsWith("--fixed-boundary--\r\n");

        HttpContent withRandomBoundary = HttpContent.buildMultipartFormDataContent(List.of(
                new KeyValuePair<>("k", "v")));
        Assertions.assertThat(withRandomBoundary.getContentType())
                .startsWith("multipart/form-data; boundary=");
        Assertions.assertThat(withRandomBoundary.stringContent()).contains("name=\"k\"\r\n\r\nv\r\n");
    }
}
