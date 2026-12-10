package com.endava.cats.openapi.raw;

import java.nio.file.Path;

public record RawNodeLocation(Path file, String displayFile, String pointer) {

    public String formatted() {
        String loc = pointer == null || pointer.isEmpty() ? "#" : "#" + pointer;
        return displayFile == null || displayFile.isEmpty() ? loc : displayFile + loc;
    }
}
