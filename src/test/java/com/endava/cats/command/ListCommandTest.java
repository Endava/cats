package com.endava.cats.command;

import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.model.PathListEntry;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.logging.PrettyLogger;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

@QuarkusTest
class ListCommandTest {

    @Inject
    Instance<Fuzzer> fuzzers;

    @Inject
    Instance<OpenAPIFormat> formats;

    @Inject
    Instance<Mutator> mutators;

    @Inject
    ProfileLoader profileLoader;

    private ListCommand listCommand;

    @BeforeEach
    void setup() {
        listCommand = new ListCommand(profileLoader, fuzzers, formats, mutators);
    }


    @Test
    void shouldListProfiles() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--profiles");
        Mockito.verify(spyListCommand, Mockito.times(1)).listProfiles();
        commandLine.execute("--profiles", "-j");
        Mockito.verify(spyListCommand, Mockito.times(2)).listProfiles();
    }

    @Test
    void shouldListFormats() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--formats");
        Mockito.verify(spyListCommand, Mockito.times(1)).listFormats();
        commandLine.execute("--formats", "-j");
        Mockito.verify(spyListCommand, Mockito.times(2)).listFormats();
    }

    @Test
    void shouldListMutators() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--mutators");
        Mockito.verify(spyListCommand, Mockito.times(1)).listMutators();
        commandLine.execute("--mutators", "-j");
        Mockito.verify(spyListCommand, Mockito.times(2)).listMutators();
    }

    @Test
    void shouldListMutatorsTypes() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--cmt");
        Mockito.verify(spyListCommand, Mockito.times(1)).listMutatorsTypes();
        commandLine.execute("--cmt", "-j");
        Mockito.verify(spyListCommand, Mockito.times(2)).listMutatorsTypes();
    }

    @Test
    void shouldNotListFormats() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--formats=false");
        Mockito.verify(spyListCommand, Mockito.times(0)).listFormats();
    }

    @Test
    void shouldListFuzzersJson() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-f", "-j");
        Mockito.verify(spyListCommand, Mockito.times(1)).listFuzzers();
        Mockito.verify(spyListCommand, Mockito.times(0)).displayFuzzers(Mockito.anyList(), Mockito.any());
    }

    @Test
    void shouldListLintersJson() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--linters", "-j");
        Mockito.verify(spyListCommand, Mockito.times(1)).listLinters();
        Mockito.verify(spyListCommand, Mockito.times(0)).displayFuzzers(Mockito.anyList(), Mockito.any());
    }

    @Test
    void shouldListPathsJson() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-p", "-j", "-c", "src/test/resources/openapi.yml");
        Mockito.verify(spyListCommand, Mockito.times(1)).listContractPaths();
    }

    @Test
    void shouldListPathsInExecutionOrder() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-p", "--executionOrder", "-c", "src/test/resources/openapi.yml");
        Mockito.verify(spyListCommand, Mockito.times(1)).listContractPaths();
        commandLine.execute("-p", "--executionOrder", "-j", "-c", "src/test/resources/openapi.yml");
        Mockito.verify(spyListCommand, Mockito.times(2)).listContractPaths();

        OpenAPI api = new OpenAPI().paths(new Paths()
                .addPathItem("/items/{id}", new PathItem().get(new Operation()))
                .addPathItem("/items", new PathItem().post(new Operation())));
        var ordered = spyListCommand.createPathEntryList(api).getPathDetailsList();
        Assertions.assertThat(ordered)
                .extracting(PathListEntry.PathDetails::getPath)
                .containsExactly("/items", "/items/{id}");
    }

    @Test
    void shouldListPathDetails() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        PrettyLogger spyLogger = Mockito.spy(PrettyLogger.class);
        ReflectionTestUtils.setField(spyListCommand, "logger", spyLogger);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-p", "-j", "-c", "src/test/resources/openapi.yml", "--path", "/pet");
        Mockito.verify(spyListCommand, Mockito.times(1)).listPath(Mockito.any(), Mockito.eq("/pet"));
        Mockito.verify(spyLogger, Mockito.times(1)).noFormat(Mockito.any());

        Mockito.reset(spyListCommand, spyLogger);
        commandLine.execute("-p", "-c", "src/test/resources/openapi.yml", "--path", "/pet");
        Mockito.verify(spyListCommand, Mockito.times(1)).listPath(Mockito.any(), Mockito.eq("/pet"));
        Mockito.verify(spyLogger, Mockito.times(12)).noFormat(Mockito.anyString(), Mockito.any(), Mockito.any());

    }

    @Test
    void shouldListFuzzers() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-f");
        Mockito.verify(spyListCommand, Mockito.times(1)).listFuzzers();
    }

    @Test
    void shouldListLinters() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--linters");
        Mockito.verify(spyListCommand, Mockito.times(1)).listLinters();
    }

    @Test
    void shouldNotListFuzzers() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("-f=false");
        Mockito.verify(spyListCommand, Mockito.times(0)).listFuzzers();
    }

    @Test
    void shouldListFuzzersStrategies() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--fieldsFuzzingStrategies");
        Mockito.verify(spyListCommand, Mockito.times(1)).listFuzzerStrategies();
        commandLine.execute("--fieldsFuzzingStrategies", "-j");
        Mockito.verify(spyListCommand, Mockito.times(2)).listFuzzerStrategies();
    }

    @Test
    void shouldNotListFuzzersStrategies() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute("--fieldsFuzzingStrategies=false");
        Mockito.verify(spyListCommand, Mockito.times(0)).listFuzzerStrategies();
    }

    @ParameterizedTest
    @CsvSource({"-p,-c,src/test/resources/openapi.yml,1", "-p=false,-c,src/test/resources/openapi.yml,0", "-p,-c,openapi.yml,1"})
    void shouldListContractPaths(String arg1, String arg2, String arg3, int times) {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute(arg1, arg2, arg3);
        Mockito.verify(spyListCommand, Mockito.times(times)).listContractPaths();
    }

    @Test
    void shouldNotList() {
        ListCommand spyListCommand = Mockito.spy(listCommand);
        CommandLine commandLine = new CommandLine(spyListCommand);
        commandLine.execute();
        Mockito.verifyNoInteractions(spyListCommand);
    }
}
