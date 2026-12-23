package com.endava.cats.args;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.servers.ServerVariables;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

@QuarkusTest
class ApiArgumentsTest {

    @Test
    void shouldNotReturnRemoteContractWhenNull() {
        ApiArguments apiArguments = new ApiArguments();
        Assertions.assertThat(apiArguments.isRemoteContract()).isFalse();
    }

    @Test
    void shouldNotReturnRemoteContractWhenLocal() {
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "contract", "local");

        Assertions.assertThat(apiArguments.isRemoteContract()).isFalse();
    }

    @Test
    void shouldReturnRemoteContractWhenHttp() {
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "contract", "http://localhost/apu.yml");

        Assertions.assertThat(apiArguments.isRemoteContract()).isTrue();
    }

    @Test
    void shouldThrowExceptionWhenServerNotSupplied() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "contract", "contract");
        Assertions.assertThatThrownBy(() -> apiArguments.validateValidServer(spec, null))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("server");
    }

    @Test
    void shouldThrowExceptionWhenContractNotSupplied() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments apiArguments = new ApiArguments();
        Assertions.assertThatThrownBy(() -> apiArguments.validateRequired(spec))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("contract");
    }

    @Test
    void shouldRejectNegativeResponseLimits() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "callTimeout", -1);

        Assertions.assertThatThrownBy(() -> apiArguments.validateResponseLimits(spec))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("callTimeout");

        ReflectionTestUtils.setField(apiArguments, "callTimeout", 20);
        ReflectionTestUtils.setField(apiArguments, "maxResponseBytes", -1L);
        Assertions.assertThatThrownBy(() -> apiArguments.validateResponseLimits(spec))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("maxResponseBytes");

        ReflectionTestUtils.setField(apiArguments, "maxResponseBytes", 1024L);
        apiArguments.setMaxRateLimitRetries(-1);
        Assertions.assertThatThrownBy(() -> apiArguments.validateResponseLimits(spec))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("maxRateLimitRetries");

        apiArguments.setMaxRateLimitRetries(0);
        apiArguments.setMaxRetryAfterInSec(-1);
        Assertions.assertThatThrownBy(() -> apiArguments.validateResponseLimits(spec))
                .isInstanceOf(CommandLine.ParameterException.class).hasMessageContaining("maxRetryAfterInSec");
    }

    @Test
    void shouldThrowExceptionWhenServerAndOpenApiNull() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments args = new ApiArguments();
        args.setServer(null);

        Assertions.assertThatThrownBy(() -> args.validateValidServer(spec, null))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("server");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("serverResolutionArguments")
    void shouldResolveServerAccordingToPriority(String description, String initialServer, String openApiServerUrl, String expectedServer) {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments args = new ApiArguments();
        args.setServer(initialServer);

        OpenAPI openAPI = new OpenAPI();
        openAPI.setServers(Collections.singletonList(
                new Server().url(openApiServerUrl)
        ));

        args.validateValidServer(spec, openAPI);

        Assertions.assertThat(args.getServer()).isEqualTo(expectedServer);
    }

    private static Stream<Arguments> serverResolutionArguments() {
        return Stream.of(
                Arguments.of("should set server from OpenAPI when CLI server is null", null, "http://fromopenapi.com", "http://fromopenapi.com"),
                Arguments.of("should set protocol-relative server from OpenAPI when CLI server is null", null, "//localhost:8080/app", "http://localhost:8080/app"),
                Arguments.of("should replace OpenAPI placeholder with CLI server", "http://api.com", "{apiRoot}/v2", "http://api.com/v2"),
                Arguments.of("should substitute a literal URL into a base placeholder", "http://localhost:10003/$dev", "{apiRoot}/v2", "http://localhost:10003/$dev/v2"),
                Arguments.of("should preserve a legacy scalar server variable", "staging", "https://{environment}.example.com/v2", "https://staging.example.com/v2"),
                Arguments.of("should prefer a full CLI URL when a contract path variable is unresolved", "http://localhost:10003", "https://api.example.com/spaces/{spaceId}", "http://localhost:10003"),
                Arguments.of("should retain the CLI base path with an unresolved protocol-relative template", "http://localhost:10003/local", "//api.example.com/spaces/{spaceId}", "http://localhost:10003/local"),
                Arguments.of("should prefer the CLI URL over an unresolved relative template", "http://localhost:10003", "/spaces/{spaceId}", "http://localhost:10003"),
                Arguments.of("should recognize an uppercase scheme in an explicit server URL", "HTTP://localhost:10003", "https://api.example.com/spaces/{spaceId}", "HTTP://localhost:10003"),
                Arguments.of("should prefer CLI server over concrete OpenAPI server", "http://localhost:8080", "https://api.example.com", "http://localhost:8080"),
                Arguments.of("should ignore root protocol-relative Swagger 2 server when CLI server is supplied", "http://localhost:10003", "//localhost:8090", "http://localhost:10003"),
                Arguments.of("should preserve basePath from protocol-relative Swagger 2 server when CLI server has no path", "http://localhost:10003", "//localhost:31106/app", "http://localhost:10003/app"),
                Arguments.of("should preserve basePath from concrete OpenAPI server when CLI server has no path", "http://localhost:10003", "http://localhost:8080/rest", "http://localhost:10003/rest"),
                Arguments.of("should keep CLI server path when CLI server already specifies a non-root path", "http://localhost:10003/custom", "http://localhost:8080/rest", "http://localhost:10003/custom")
        );
    }

    @Test
    void shouldInheritAContractBasePathWithResolvedServerVariables() {
        ApiArguments args = new ApiArguments();
        ServerVariables variables = new ServerVariables().addServerVariable("spaceId", new ServerVariable()._default("default-space"));
        OpenAPI contract = new OpenAPI().servers(List.of(new Server()
                .url("https://api.example.com/spaces/{spaceId}")
                .variables(variables)));

        args.validateValidServer(null, contract);
        Assertions.assertThat(args.getServer()).isEqualTo("https://api.example.com/spaces/default-space");

        args.setServer("http://localhost:10003");
        args.validateValidServer(null, contract);
        Assertions.assertThat(args.getServer()).isEqualTo("http://localhost:10003/spaces/default-space");
    }

    @Test
    void shouldThrowExceptionWhenServerIsInvalidUrl() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments args = new ApiArguments();
        args.setServer("ftsp://invalid-url");

        Assertions.assertThatThrownBy(() -> args.validateValidServer(spec, null))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("valid <server> URL");
    }

    @Test
    void shouldPassWhenServerIsValidUrl() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments args = new ApiArguments();
        args.setServer("http://valid-url.com");

        Assertions.assertThatCode(() -> args.validateValidServer(spec, null))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRemoveTrailingSlashFromServer() {
        ApiArguments args = new ApiArguments();
        args.setServer("http://api.com/");
        args.validateValidServer(null, null);
        Assertions.assertThat(args.getServer()).isEqualTo("http://api.com");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("redirectOptionCombinations")
    void shouldResolveEffectiveMaxRedirects(String description, String[] cliArgs, int expectedMaxRedirects) {
        ApiArguments args = new ApiArguments();
        new CommandLine(args).parseArgs(cliArgs);

        Assertions.assertThat(args.getEffectiveMaxRedirects()).isEqualTo(expectedMaxRedirects);
        Assertions.assertThat(args.isFollowRedirectsEnabled()).isEqualTo(expectedMaxRedirects > 0);
    }

    private static Stream<Arguments> redirectOptionCombinations() {
        return Stream.of(
                Arguments.of("default disables redirects", new String[]{}, 0),
                Arguments.of("--followRedirects enables default hop cap", new String[]{"--followRedirects"}, ApiArguments.DEFAULT_MAX_REDIRECTS),
                Arguments.of("--followRedirects with explicit --maxRedirects", new String[]{"--followRedirects", "--maxRedirects", "3"}, 3),
                Arguments.of("--maxRedirects positive enables redirects", new String[]{"--maxRedirects", "4"}, 4),
                Arguments.of("--maxRedirects 0 overrides --followRedirects", new String[]{"--followRedirects", "--maxRedirects", "0"}, 0),
                Arguments.of("--no-followRedirects overrides --maxRedirects", new String[]{"--maxRedirects", "5", "--no-followRedirects"}, 0)
        );
    }

    @Test
    void shouldRejectNegativeMaxRedirects() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ApiArguments args = new ApiArguments();
        args.setMaxRedirects(-1);

        Assertions.assertThatThrownBy(() -> args.validateResponseLimits(spec))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("maxRedirects");
    }
}
