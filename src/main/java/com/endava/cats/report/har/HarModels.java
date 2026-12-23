package com.endava.cats.report.har;

import com.google.gson.annotations.SerializedName;

import java.util.List;
import java.util.Map;

/**
 * Immutable HTTP Archive (HAR 1.2) data transfer objects.
 */
public final class HarModels {
    public static final String HAR_VERSION = "1.2";

    private HarModels() {
    }

    public record HarArchive(HarLog log) {
    }

    public record HarLog(String version, HarCreator creator, List<HarEntry> entries) {
    }

    public record HarCreator(String name, String version) {
    }

    public record HarEntry(String startedDateTime,
                           long time,
                           HarRequest request,
                           HarResponse response,
                           Map<String, Object> cache,
                           HarTimings timings,
                           @SerializedName("_cats") HarCatsMetadata cats) {
    }

    public record HarRequest(String method,
                             String url,
                             String httpVersion,
                             List<Object> cookies,
                             List<HarNameValue> headers,
                             List<HarNameValue> queryString,
                             HarPostData postData,
                             int headersSize,
                             long bodySize) {
    }

    public record HarPostData(String mimeType, String text) {
    }

    public record HarResponse(int status,
                              String statusText,
                              String httpVersion,
                              List<Object> cookies,
                              List<HarNameValue> headers,
                              HarContent content,
                              String redirectURL,
                              int headersSize,
                              long bodySize) {
    }

    public record HarContent(long size, String mimeType, String text) {
    }

    public record HarNameValue(String name, String value) {
    }

    public record HarTimings(long send, @SerializedName("wait") long waitTime, long receive) {
    }

    public record HarCatsMetadata(String testId, String fuzzer, String result, String resultReason, String identity,
                                  Integer effectiveStatusCode, String statusMappedFrom) {
        public HarCatsMetadata(String testId, String fuzzer, String result, String resultReason) {
            this(testId, fuzzer, result, resultReason, null, null, null);
        }

        public HarCatsMetadata(String testId, String fuzzer, String result, String resultReason, String identity) {
            this(testId, fuzzer, result, resultReason, identity, null, null);
        }
    }
}
