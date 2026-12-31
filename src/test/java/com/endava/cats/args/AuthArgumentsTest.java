package com.endava.cats.args;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsException;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class AuthArgumentsTest {

    @Test
    void shouldUseStrictTlsByDefault() {
        Assertions.assertThat(new AuthArguments().isInsecure()).isFalse();
    }

    @Test
    void shouldLoadEnvironmentFile(@TempDir Path tempDir) throws Exception {
        Path envFile = tempDir.resolve("cats.env");
        Files.writeString(envFile, "# ignored\nTOKEN=from-file\nexport QUOTED='quoted value'\nWITH_EQUALS=a=b\n");
        AuthArguments args = new AuthArguments();
        ReflectionTestUtils.setField(args, "filterArguments", new FilterArguments());
        new CommandLine(args).parseArgs("--envFile", envFile.toString());

        Assertions.assertThat(args.getEnvironmentVariables()).containsEntry("TOKEN", "from-file")
                .containsEntry("QUOTED", "quoted value").containsEntry("WITH_EQUALS", "a=b");
        Assertions.assertThat(args.getDynamicVariablesContext()).containsEntry("TOKEN", "from-file")
                .containsEntry(Parser.DRY_RUN, "false");
    }

    @Test
    void shouldAutomaticallyLoadEnvironmentFileFromCurrentDirectory(@TempDir Path tempDir) throws Exception {
        Path defaultEnvFile = tempDir.resolve(".env").toAbsolutePath();
        Files.writeString(defaultEnvFile, "TOKEN=auto-detected\n");
        AuthArguments args = new AuthArguments() {
            @Override
            Path defaultEnvironmentFile() {
                return defaultEnvFile;
            }
        };

        Assertions.assertThat(args.getEnvironmentVariables()).containsEntry("TOKEN", "auto-detected");
        Assertions.assertThat(args.getEnvironmentFileStatus()).isEqualTo(defaultEnvFile + " (auto-detected)");
    }

    @Test
    void shouldPreferExplicitEnvironmentFile(@TempDir Path tempDir) throws Exception {
        Path defaultEnvFile = tempDir.resolve(".env").toAbsolutePath();
        Path explicitEnvFile = tempDir.resolve("explicit.env").toAbsolutePath();
        Files.writeString(defaultEnvFile, "TOKEN=default\n");
        Files.writeString(explicitEnvFile, "TOKEN=explicit\n");
        AuthArguments args = new AuthArguments() {
            @Override
            Path defaultEnvironmentFile() {
                return defaultEnvFile;
            }
        };
        new CommandLine(args).parseArgs("--envFile", explicitEnvFile.toString());

        Assertions.assertThat(args.getEnvironmentVariables()).containsEntry("TOKEN", "explicit");
        Assertions.assertThat(args.getEnvironmentFileStatus()).isEqualTo(explicitEnvFile.toString());
    }

    @Test
    void shouldDisableAutomaticEnvironmentFileLoading(@TempDir Path tempDir) throws Exception {
        Path defaultEnvFile = tempDir.resolve(".env").toAbsolutePath();
        Files.writeString(defaultEnvFile, "TOKEN=default\n");
        AuthArguments args = new AuthArguments() {
            @Override
            Path defaultEnvironmentFile() {
                return defaultEnvFile;
            }
        };
        new CommandLine(args).parseArgs("--noEnvFile");

        Assertions.assertThat(args.getEnvironmentVariables()).isEmpty();
        Assertions.assertThat(args.getEnvironmentFileStatus()).isEqualTo("disabled");
    }

    @Test
    void shouldRejectConflictingEnvironmentFileOptions(@TempDir Path tempDir) {
        AuthArguments args = new AuthArguments();
        new CommandLine(args).parseArgs("--envFile", tempDir.resolve("custom.env").toString(), "--noEnvFile");

        Assertions.assertThatThrownBy(args::getEnvironmentVariables).isInstanceOf(CatsException.class)
                .hasMessageContaining("--envFile", "--noEnvFile");
    }

    @Test
    void shouldReturnEmptyBasicAuth() {
        AuthArguments args = new AuthArguments();
        Assertions.assertThat(args.isBasicAuthSupplied()).isFalse();
    }


    @Test
    void shouldReturnBasicAuthHeader() {
        AuthArguments args = new AuthArguments();
        ReflectionTestUtils.setField(args, "basicAuth", "user:pwd");
        Assertions.assertThat(args.isBasicAuthSupplied()).isTrue();
        Assertions.assertThat(args.getBasicAuthHeader()).isEqualTo("Basic dXNlcjpwd2Q=");

    }

    @Test
    void shouldReturnFalseMutualTls() {
        AuthArguments args = new AuthArguments();
        Assertions.assertThat(args.isMutualTls()).isFalse();
    }

    @Test
    void shouldReturnTrueMutualTls() {
        AuthArguments args = new AuthArguments();
        ReflectionTestUtils.setField(args, "sslKeystore", "keystore.jks");
        Assertions.assertThat(args.isMutualTls()).isTrue();
    }


    @ParameterizedTest
    @CsvSource(value = {"null,0", "localhost,0", "null,8080"}, nullValues = "null")
    void shouldReturnNotIsProxyHost(String host, int port) {
        AuthArguments args = new AuthArguments();

        ReflectionTestUtils.setField(args, "proxyHost", host);
        ReflectionTestUtils.setField(args, "proxyPort", port);

        Assertions.assertThat(args.isProxySupplied()).isFalse();
        Assertions.assertThat(args.getProxy().type()).isEqualTo(Proxy.Type.DIRECT);
    }


    @Test
    void shouldReturnProxy() {
        AuthArguments args = new AuthArguments();
        ReflectionTestUtils.setField(args, "proxyHost", "localhost");
        ReflectionTestUtils.setField(args, "proxyPort", 8080);

        Assertions.assertThat(args.isProxySupplied()).isTrue();
        Assertions.assertThat(args.getProxy().type()).isEqualTo(Proxy.Type.HTTP);
    }

    @Test
    void shouldDisableProxyWhenNoProxyFlagIsSupplied() {
        AuthArguments args = new AuthArguments();
        new CommandLine(args).parseArgs("--proxyHost", "localhost", "--proxyPort", "8080", "--noProxy");

        Assertions.assertThat(args.isNoProxy()).isTrue();
        Assertions.assertThat(args.isProxySupplied()).isFalse();
        Assertions.assertThat(args.getProxy()).isEqualTo(Proxy.NO_PROXY);
        Assertions.assertThat(args.getProxyDescription()).contains("--noProxy");
    }

    @Test
    void shouldParseAndValidateWfcAuthUsers(@TempDir Path tempDir) throws Exception {
        Path wfcFile = tempDir.resolve("auth.yml");
        Files.writeString(wfcFile, "auth: []\n");
        AuthArguments args = new AuthArguments();
        CommandLine cmd = new CommandLine(args);
        cmd.parseArgs("--wfcAuth", wfcFile.toString(), "--wfcAuthUsers", "alice, bob, alice");

        Assertions.assertThat(args.isWfcAuthUsersSupplied()).isTrue();
        Assertions.assertThat(args.isWfcAuthUsersAll()).isFalse();
        Assertions.assertThat(args.getNormalizedWfcAuthUsers()).containsExactly("alice", "bob");
        Assertions.assertThatCode(() -> args.validateWfcAuth(cmd.getCommandSpec())).doesNotThrowAnyException();

        AuthArguments allArgs = new AuthArguments();
        CommandLine allCmd = new CommandLine(allArgs);
        allCmd.parseArgs("--wfcAuth", wfcFile.toString(), "--wfcAuthUsers", "all");
        Assertions.assertThat(allArgs.isWfcAuthUsersAll()).isTrue();
        Assertions.assertThatCode(() -> allArgs.validateWfcAuth(allCmd.getCommandSpec())).doesNotThrowAnyException();
    }

    @Test
    void shouldRejectInvalidWfcAuthUsersCombinations(@TempDir Path tempDir) throws Exception {
        Path wfcFile = tempDir.resolve("auth.yml");
        Files.writeString(wfcFile, "auth: []\n");

        AuthArguments both = new AuthArguments();
        CommandLine bothCmd = new CommandLine(both);
        bothCmd.parseArgs("--wfcAuth", wfcFile.toString(), "--wfcAuthName", "alice", "--wfcAuthUsers", "alice,bob");
        Assertions.assertThatThrownBy(() -> both.validateWfcAuth(bothCmd.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--wfcAuthName", "--wfcAuthUsers");

        AuthArguments missingFile = new AuthArguments();
        CommandLine missingFileCmd = new CommandLine(missingFile);
        missingFileCmd.parseArgs("--wfcAuthUsers", "alice,bob");
        Assertions.assertThatThrownBy(() -> missingFile.validateWfcAuth(missingFileCmd.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--wfcAuth");

        AuthArguments mixedAll = new AuthArguments();
        CommandLine mixedAllCmd = new CommandLine(mixedAll);
        mixedAllCmd.parseArgs("--wfcAuth", wfcFile.toString(), "--wfcAuthUsers", "all,bob");
        Assertions.assertThatThrownBy(() -> mixedAll.validateWfcAuth(mixedAllCmd.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("all");
    }

    @Test
    void shouldLoadWfcAuthUsersFromCatsProjectConfig(@TempDir Path tempDir) throws Exception {
        Path wfcFile = tempDir.resolve("wfc-auth.yml");
        Files.writeString(wfcFile, "auth: []\n");
        Path configFile = tempDir.resolve("cats.yml");
        Files.writeString(configFile, """
                options:
                  wfcAuth: wfc-auth.yml
                  wfcAuthUsers:
                    - alice
                    - bob
                """);
        var projectConfig = com.endava.cats.config.CatsProjectConfigLoader.load(configFile, true);
        AuthArguments args = new AuthArguments();
        CommandLine cmd = new CommandLine(args);
        cmd.setDefaultValueProvider(new com.endava.cats.config.CatsConfigDefaultProvider(projectConfig));
        cmd.parseArgs();

        Assertions.assertThat(args.isWfcAuthSupplied()).isTrue();
        Assertions.assertThat(args.getNormalizedWfcAuthUsers()).containsExactly("alice", "bob");
        Assertions.assertThatCode(() -> args.validateWfcAuth(cmd.getCommandSpec())).doesNotThrowAnyException();
    }

    @Test
    void shouldHandleBlankWfcAuthUsersAndInvalidOrMissingDotenvFiles(@TempDir Path tempDir) throws Exception {
        AuthArguments emptyArgs = new AuthArguments();
        Assertions.assertThat(emptyArgs.getNormalizedWfcAuthUsers()).isEmpty();
        Assertions.assertThat(emptyArgs.isWfcAuthUsersAll()).isFalse();

        AuthArguments blankUsers = new AuthArguments();
        ReflectionTestUtils.setField(blankUsers, "wfcAuthFile", tempDir.resolve("wfc.yml").toFile());
        ReflectionTestUtils.setField(blankUsers, "wfcAuthUsers", List.of(" ", ""));
        Assertions.assertThatThrownBy(() -> blankUsers.validateWfcAuth(null))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("at least one auth entry");

        Path badDotenv = Files.writeString(tempDir.resolve("bad.env"), "# comment\n\nINVALID_LINE\n");
        AuthArguments badEnvArgs = new AuthArguments();
        ReflectionTestUtils.setField(badEnvArgs, "envFile", badDotenv.toFile());
        Assertions.assertThatThrownBy(badEnvArgs::getEnvironmentVariables)
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("Invalid dotenv entry");

        AuthArguments missingEnvArgs = new AuthArguments();
        ReflectionTestUtils.setField(missingEnvArgs, "envFile", tempDir.resolve("missing.env").toFile());
        Assertions.assertThatThrownBy(missingEnvArgs::getEnvironmentVariables)
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("Unable to read --envFile");

        Path quotedDotenv = Files.writeString(tempDir.resolve("quoted.env"),
                "export SINGLE='v'\nDOUBLE=\"w\"\nSHORT=x\nMISMATCH=\"abc'\n");
        AuthArguments quotedEnvArgs = new AuthArguments();
        ReflectionTestUtils.setField(quotedEnvArgs, "envFile", quotedDotenv.toFile());
        Assertions.assertThat(quotedEnvArgs.getEnvironmentVariables())
                .containsEntry("SINGLE", "v")
                .containsEntry("DOUBLE", "w")
                .containsEntry("SHORT", "x")
                .containsEntry("MISMATCH", "\"abc'");
    }
}
