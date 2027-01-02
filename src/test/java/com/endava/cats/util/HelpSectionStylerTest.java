package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.Set;

@QuarkusTest
class HelpSectionStylerTest {

    @Test
    void shouldRenderHeadingsGroupsAndExamplesWithTheCatsVocabulary() {
        CommandLine commandLine = new CommandLine(new Root());
        HelpSectionStyler.apply(commandLine);

        String help = ConsoleUtils.stripAnsi(commandLine.getSubcommands().get("list")
                .getUsageMessage(CommandLine.Help.Ansi.OFF));

        Assertions.assertThat(help)
                .contains("▌Contract paths")
                .contains("\n\n▌Formats")
                .contains("▌Exit Codes")
                .contains("▌Examples")
                .contains("    $ cats list --paths -c openapi.yml")
                .contains("  List all paths:")
                .doesNotContain("Exit Codes:");
    }

    @Test
    void shouldLeaveBlankHeadingsAndUnknownLinesUntouched() {
        Assertions.assertThat(HelpSectionStyler.styleHeading("")).isEmpty();
        Assertions.assertThat(HelpSectionStyler.styleGroupHeadings("  -a  alpha\n", Set.of())).isEqualTo("  -a  alpha\n");
        Assertions.assertThat(HelpSectionStyler.styleExamples("  not a command\n")).isEqualTo("  not a command\n");
        Assertions.assertThat(ConsoleUtils.stripAnsi(HelpSectionStyler.styleGroupHeadings("  -a  alpha\n\nGroup\n  -b  beta\n", Set.of("Group"))))
                .isEqualTo("  -a  alpha\n\n▌Group\n  -b  beta\n");
        Assertions.assertThat(ConsoleUtils.stripAnsi(HelpSectionStyler.styleHeading("%nUsage:%n".formatted()))).isEqualTo("%n▌Usage%n".formatted());
        Assertions.assertThat(ConsoleUtils.stripAnsi(HelpSectionStyler.styleHeading("Plain"))).isEqualTo("▌Plain");
        Assertions.assertThat(HelpSectionStyler.styleGroupHeadings("", Set.of("Group"))).isEmpty();
        Assertions.assertThat(ConsoleUtils.stripAnsi(HelpSectionStyler.styleGroupHeadings("Group\n  -b  beta", Set.of("Group"))))
                .isEqualTo("▌Group\n  -b  beta");
        Assertions.assertThat(HelpSectionStyler.styleExamples("")).isEmpty();
        Assertions.assertThat(ConsoleUtils.stripAnsi(HelpSectionStyler.styleExamples("  cats info")))
                .isEqualTo("  $ cats info");
    }

    @CommandLine.Command(name = "cats", subcommands = ListSub.class)
    static class Root implements Runnable {
        @Override
        public void run() {
            // no-op
        }
    }

    @CommandLine.Command(name = "list",
            exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
            exitCodeList = {"@|bold 0|@:Successful program execution"},
            footerHeading = "%n@|bold,underline Examples:|@%n",
            footer = {"  List all paths:", "    cats list --paths -c openapi.yml"})
    static class ListSub implements Runnable {
        @CommandLine.ArgGroup(exclusive = false, heading = "Contract paths%n")
        Paths paths;

        @CommandLine.ArgGroup(exclusive = false, heading = "Formats%n")
        Formats formats;

        @Override
        public void run() {
            // no-op
        }
    }

    static class Paths {
        @CommandLine.Option(names = "--paths", description = "Display all paths")
        boolean paths;
    }

    static class Formats {
        @CommandLine.Option(names = "--formats", description = "Display formats")
        boolean formats;
    }
}
