package com.endava.cats.model;

import com.endava.cats.util.external.MediaType;

public enum PayloadFormat {
    JSON,
    FORM,
    XML,
    YAML,
    TEXT,
    NDJSON,
    MULTIPART,
    BINARY,
    UNKNOWN;

    public static PayloadFormat from(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return UNKNOWN;
        }
        try {
            MediaType mediaType = MediaType.parse(contentType);
            return classifyMediaType(mediaType.type(), mediaType.subtype());
        } catch (IllegalArgumentException _) {
            return UNKNOWN;
        }
    }

    private static PayloadFormat classifyMediaType(String type, String subtype) {
        if ("multipart".equals(type) && "form-data".equals(subtype)) {
            return MULTIPART;
        }
        if (isXmlSubtype(type, subtype)) {
            return XML;
        }
        if (isYamlSubtype(type, subtype)) {
            return YAML;
        }
        if ("application".equals(type)) {
            return classifyApplicationSubtype(subtype);
        }
        if ("text".equals(type)) {
            return classifyTextSubtype(subtype);
        }
        return UNKNOWN;
    }

    private static PayloadFormat classifyTextSubtype(String subtype) {
        if ("plain".equals(subtype)) {
            return TEXT;
        }
        return "json".equals(subtype) ? JSON : UNKNOWN;
    }

    private static PayloadFormat classifyApplicationSubtype(String subtype) {
        if ("x-ndjson".equals(subtype) || "ndjson".equals(subtype)) {
            return NDJSON;
        }
        if ("octet-stream".equals(subtype)) {
            return BINARY;
        }
        if ("json".equals(subtype) || subtype.endsWith("+json") || subtype.startsWith("json+")) {
            return JSON;
        }
        return "x-www-form-urlencoded".equals(subtype) ? FORM : UNKNOWN;
    }

    private static boolean isXmlSubtype(String type, String subtype) {
        return subtype.endsWith("+xml")
                || ("xml".equals(subtype) && ("application".equals(type) || "text".equals(type)));
    }

    private static boolean isYamlSubtype(String type, String subtype) {
        return subtype.endsWith("+yaml")
                || (("yaml".equals(subtype) || "x-yaml".equals(subtype))
                && ("application".equals(type) || "text".equals(type)));
    }

    public boolean supportsNamedFields() {
        return this == JSON || this == FORM || this == XML || this == YAML || this == MULTIPART;
    }
}
