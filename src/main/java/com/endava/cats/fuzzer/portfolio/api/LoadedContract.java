package com.endava.cats.fuzzer.portfolio.api;

import io.swagger.v3.oas.models.OpenAPI;

import java.nio.file.Path;

public record LoadedContract(String name, Path path, OpenAPI openApi, String openApiVersion) {
}
