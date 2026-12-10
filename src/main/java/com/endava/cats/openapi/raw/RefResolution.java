package com.endava.cats.openapi.raw;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;

public record RefResolution(Status status, Path targetFile, JsonNode targetNode) {

    public enum Status {
        RESOLVED,
        MISSING_FILE,
        MISSING_POINTER,
        UNSUPPORTED_URI
    }

    public static RefResolution resolved(Path targetFile, JsonNode targetNode) {
        return new RefResolution(Status.RESOLVED, targetFile, targetNode);
    }

    public static RefResolution missingFile(Path targetFile) {
        return new RefResolution(Status.MISSING_FILE, targetFile, null);
    }

    public static RefResolution missingPointer(Path targetFile) {
        return new RefResolution(Status.MISSING_POINTER, targetFile, null);
    }

    public static RefResolution unsupportedUri() {
        return new RefResolution(Status.UNSUPPORTED_URI, null, null);
    }

    public boolean isBroken() {
        return status == Status.MISSING_FILE || status == Status.MISSING_POINTER;
    }
}
