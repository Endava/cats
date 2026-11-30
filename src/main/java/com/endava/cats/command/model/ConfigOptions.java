package com.endava.cats.command.model;

import com.endava.cats.config.CatsProjectConfig;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import picocli.CommandLine;

import java.io.File;
import java.nio.file.Path;

@Singleton
public class ConfigOptions {
    @CommandLine.Option(names = "--configFile",
            description = "Path to CATS YAML configuration file (default: auto-discovered cats.yml / cats.yaml)")
    public File configFile;

    @Getter
    @Setter
    private Path resolvedConfigFile;

    @Getter
    @Setter
    private CatsProjectConfig projectConfig;
}
