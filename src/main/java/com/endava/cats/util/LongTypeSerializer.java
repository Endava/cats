package com.endava.cats.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;

import java.lang.reflect.Type;

/**
 * Serializes full 64-bit {@link Long} values (such as random seeds that may exceed JavaScript's
 * {@code Number.MAX_SAFE_INTEGER}) as JSON strings to prevent precision loss in JS consumers.
 */
public class LongTypeSerializer implements JsonSerializer<Long> {
    @Override
    public JsonElement serialize(Long src, Type typeOfSrc, JsonSerializationContext context) {
        return src == null ? JsonNull.INSTANCE : new JsonPrimitive(String.valueOf(src));
    }
}
