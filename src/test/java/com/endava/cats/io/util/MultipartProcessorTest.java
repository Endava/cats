package com.endava.cats.io.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

@QuarkusTest
class MultipartProcessorTest {

    @Test
    void shouldWriteFormAndFileFieldsWithBoundaryAndFinish() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MultipartProcessor processor = new MultipartProcessor(out, "test-boundary", StandardCharsets.UTF_8);

        processor.addFormField("username", "alice");
        byte[] largePayload = "a".repeat(5000).getBytes(StandardCharsets.UTF_8);
        processor.addFileField("avatar", "photo.png", new ByteArrayInputStream(largePayload));
        processor.addFileField("empty", "empty.txt", new ByteArrayInputStream(new byte[0]));
        processor.finish();

        String body = out.toString(StandardCharsets.UTF_8);
        Assertions.assertThat(body)
                .contains("--test-boundary\r\n")
                .contains("Content-Disposition: form-data; name=\"username\"\r\n\r\nalice\r\n")
                .contains("Content-Disposition: form-data; name=\"avatar\"; filename=\"photo.png\"\r\n")
                .contains("Content-Type: image/png\r\n")
                .contains("Content-Transfer-Encoding: binary\r\n")
                .contains("a".repeat(5000))
                .contains("Content-Disposition: form-data; name=\"empty\"; filename=\"empty.txt\"\r\n")
                .endsWith("--test-boundary--\r\n");
    }
}
