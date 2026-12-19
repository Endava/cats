package com.endava.cats.util;

import org.apache.commons.lang3.StringUtils;
import picocli.CommandLine;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Restyles picocli usage help so every help page uses the same visual vocabulary as the rest of the CATS console output:
 * section headings get the accent marker ({@code ▌Exit Codes}), argument group headings become sections separated by a
 * blank line, and example commands are rendered as {@code $ cats ...} with highlighted flags. Styling is evaluated at
 * render time, so it follows the effective {@code --color}/{@code NO_COLOR} decision.
 */
public final class HelpSectionStyler {
    private static final List<String> HEADING_SECTIONS = List.of(
            CommandLine.Model.UsageMessageSpec.SECTION_KEY_PARAMETER_LIST_HEADING,
            CommandLine.Model.UsageMessageSpec.SECTION_KEY_OPTION_LIST_HEADING,
            CommandLine.Model.UsageMessageSpec.SECTION_KEY_COMMAND_LIST_HEADING,
            CommandLine.Model.UsageMessageSpec.SECTION_KEY_EXIT_CODE_LIST_HEADING,
            CommandLine.Model.UsageMessageSpec.SECTION_KEY_FOOTER_HEADING);
    private static final Pattern EXAMPLE_COMMAND = Pattern.compile("^(\\s+)(cats(?:\\s.*)?)$");
    private static final Pattern SURROUNDING_WHITESPACE = Pattern.compile("^(\\s*)(.*?)(\\s*)$", Pattern.DOTALL);
    private static final String NEW_LINE = "\n";

    private HelpSectionStyler() {
    }

    /**
     * Installs the CATS help section renderers on the given command line and all of its subcommands.
     *
     * @param commandLine the root command line
     */
    public static void apply(CommandLine commandLine) {
        Map<String, CommandLine.IHelpSectionRenderer> sections = new LinkedHashMap<>(commandLine.getHelpSectionMap());
        HEADING_SECTIONS.forEach(key -> sections.computeIfPresent(key,
                (_, renderer) -> help -> styleHeading(renderer.render(help))));
        sections.computeIfPresent(CommandLine.Model.UsageMessageSpec.SECTION_KEY_OPTION_LIST,
                (_, renderer) -> help -> styleGroupHeadings(renderer.render(help), groupHeadings(help.commandSpec())));
        sections.computeIfPresent(CommandLine.Model.UsageMessageSpec.SECTION_KEY_FOOTER,
                (_, renderer) -> help -> styleExamples(renderer.render(help)));
        commandLine.setHelpSectionMap(sections);
    }

    static String styleHeading(String rendered) {
        if (StringUtils.isBlank(ConsoleUtils.stripAnsi(rendered))) {
            return rendered;
        }
        Matcher matcher = SURROUNDING_WHITESPACE.matcher(rendered);
        if (!matcher.matches()) {
            return rendered;
        }
        return matcher.group(1) + ConsoleStyleUtils.sectionTitle(headingText(matcher.group(2))) + matcher.group(3);
    }

    static String styleGroupHeadings(String optionList, Set<String> headings) {
        if (headings.isEmpty() || StringUtils.isEmpty(optionList)) {
            return optionList;
        }
        List<String> lines = optionList.lines().toList();
        String styled = IntStream.range(0, lines.size())
                .mapToObj(index -> styleGroupLine(lines, index, headings))
                .collect(Collectors.joining(NEW_LINE));
        return optionList.endsWith(NEW_LINE) ? styled + NEW_LINE : styled;
    }

    static String styleExamples(String footer) {
        if (StringUtils.isEmpty(footer)) {
            return footer;
        }
        String styled = footer.lines().map(HelpSectionStyler::styleExampleLine).collect(Collectors.joining(NEW_LINE));
        return footer.endsWith(NEW_LINE) ? styled + NEW_LINE : styled;
    }

    private static String styleGroupLine(List<String> lines, int index, Set<String> headings) {
        String line = lines.get(index);
        String plain = ConsoleUtils.stripAnsi(line).strip();
        if (!headings.contains(plain)) {
            return line;
        }
        String title = ConsoleStyleUtils.sectionTitle(headingText(plain));
        boolean separated = index == 0 || ConsoleUtils.stripAnsi(lines.get(index - 1)).isBlank();
        return separated ? title : NEW_LINE + title;
    }

    private static String styleExampleLine(String line) {
        Matcher matcher = EXAMPLE_COMMAND.matcher(ConsoleUtils.stripAnsi(line));
        if (!matcher.matches()) {
            return line;
        }
        return matcher.group(1) + AnsiUtils.dim("$") + " " + ConsoleStyleUtils.commandHintsIn(matcher.group(2));
    }

    private static Set<String> groupHeadings(CommandLine.Model.CommandSpec spec) {
        Set<String> headings = new LinkedHashSet<>();
        spec.argGroups().forEach(group -> collectHeadings(group, headings));
        return headings;
    }

    private static void collectHeadings(CommandLine.Model.ArgGroupSpec group, Set<String> headings) {
        if (StringUtils.isNotBlank(group.heading())) {
            String plain = CommandLine.Help.Ansi.OFF.string(group.heading()).replace("%n", "").strip();
            headings.add(plain);
        }
        group.subgroups().forEach(subgroup -> collectHeadings(subgroup, headings));
    }

    private static String headingText(String heading) {
        String text = ConsoleUtils.stripAnsi(heading).strip();
        return text.endsWith(":") ? text.substring(0, text.length() - 1) : text;
    }
}
