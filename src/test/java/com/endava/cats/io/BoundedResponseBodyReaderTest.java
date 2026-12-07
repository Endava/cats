package com.endava.cats.io;

import io.quarkus.test.junit.QuarkusTest;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;

@QuarkusTest
class BoundedResponseBodyReaderTest {

    @Test
    void shouldHonorCaptureLimitWhenTheDeclaredLengthCannotBeParsed() throws IOException {
        try (Response response = responseWithUnknownLength("hello", "unknown")) {
            Assertions.assertThat(BoundedResponseBodyReader.read(response, 3))
                    .isEqualTo(new BoundedResponseBodyReader.CapturedBody("hel", 3, -1, true));
        }
    }

    @Test
    void shouldCaptureTheEntireBodyWithTheLargestSupportedLimit() throws IOException {
        try (Response response = responseWithUnknownLength("été", "5")) {
            Assertions.assertThat(BoundedResponseBodyReader.read(response, Long.MAX_VALUE))
                    .isEqualTo(new BoundedResponseBodyReader.CapturedBody("été", 5, 5, false));
        }
    }

    private static Response responseWithUnknownLength(String body, String contentLength) {
        return new Response.Builder()
                .request(new Request.Builder().url("https://example.test/items").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Length", contentLength)
                .body(ResponseBody.create(new Buffer().writeUtf8(body), null, -1))
                .build();
    }
}
