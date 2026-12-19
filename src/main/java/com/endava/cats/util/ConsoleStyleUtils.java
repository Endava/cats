package com.endava.cats.util;

import org.apache.commons.lang3.StringUtils;
import org.fusesource.jansi.Ansi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Semantic console styles shared by every CATS command so the same concept always looks the same:
 * HTTP methods, path templates, status codes, section titles, badges, proportional bars and hyperlinks.
 * <p>
 * Palette (16-color ANSI only, so it adapts to light and dark themes):
 * cyan = accent, red/yellow/green = error/warning/success, HTTP methods follow the Swagger UI convention,
 * status codes are colored by family, and secondary information stays dim.
 */
public abstract class ConsoleStyleUtils {
    public static final String SECTION_MARK = "▌";
    private static final String BAR_CELL = "━";
    private static final String TRACK_CELL = "─";
    private static final String BRAND = "CATS";
    private static final String TERM_GAP = "  ";
    private static final int MIN_WRAP_WIDTH = 30;
    private static final String OSC = "\u001B]8;;";
    private static final String ST = "\u001B\\";
    private static final Pattern PATH_PARAM = Pattern.compile("\\{([^{}]+)}");
    private static final Pattern EMBEDDED_ROUTE = Pattern.compile(
            "\\b((?:GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS|TRACE)(?:/(?:GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS|TRACE))*) (/[^\\s,;)]*)");
    private static final Pattern COMMAND_HINT = Pattern.compile("(?<=^|[\\s('\"`])(?:--?[A-Za-z][\\w-]*|cats [a-z]+)(?=$|[\\s)'\"`,.:;=])");
    private static final Pattern HTTP_PREFIXED_STATUS = Pattern.compile("(?<=HTTP )(?:[1-59]\\d{2}|[1-5][Xx]{2})\\b");
    private static final Pattern TRAILING_STATUS = Pattern.compile("\\b(?:[1-59]\\d{2}|[1-5][Xx]{2})$");
    private static final Set<String> HTTP_METHODS = Set.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE", "CONNECT", "QUERY");
    private static final Map<String, UnaryOperator<String>> METHOD_STYLES = Map.of(
            "GET", AnsiUtils::brightBlue,
            "POST", AnsiUtils::green,
            "PUT", AnsiUtils::yellow,
            "PATCH", AnsiUtils::magenta,
            "DELETE", AnsiUtils::red);
    private static final Map<Character, UnaryOperator<String>> STATUS_STYLES = Map.of(
            '2', AnsiUtils::green,
            '3', AnsiUtils::cyan,
            '4', AnsiUtils::yellow,
            '5', AnsiUtils::boldRed,
            '9', AnsiUtils::magenta);

    private ConsoleStyleUtils() {
    }

    /**
     * Styles an HTTP method using the Swagger UI convention (GET blue, POST green, PUT yellow, PATCH magenta, DELETE red);
     * less common methods are dimmed. Unknown tokens are returned unchanged.
     *
     * @param method the HTTP method
     * @return the styled method
     */
    public static String httpMethod(String method) {
        if (StringUtils.isBlank(method)) {
            return StringUtils.defaultString(method);
        }
        String upper = method.strip().toUpperCase(Locale.ROOT);
        if (!HTTP_METHODS.contains(upper)) {
            return method;
        }
        return METHOD_STYLES.getOrDefault(upper, AnsiUtils::dim).apply(upper);
    }

    /**
     * Styles an HTTP method and right-pads it to a fixed visible width, so method columns stay aligned.
     *
     * @param method the HTTP method
     * @param width  the visible column width
     * @return the styled, padded method
     */
    public static String httpMethod(String method, int width) {
        return padVisible(httpMethod(method), width);
    }

    /**
     * Highlights OpenAPI path template parameters: braces are dimmed and the parameter name uses the accent color.
     *
     * @param path the path template, e.g. {@code /pets/{id}}
     * @return the styled path
     */
    public static String pathTemplate(String path) {
        if (StringUtils.isEmpty(path)) {
            return StringUtils.defaultString(path);
        }
        Matcher matcher = PATH_PARAM.matcher(path);
        StringBuilder styled = new StringBuilder();
        while (matcher.find()) {
            String parameter = AnsiUtils.dim("{") + AnsiUtils.cyan(matcher.group(1)) + AnsiUtils.dim("}");
            matcher.appendReplacement(styled, Matcher.quoteReplacement(parameter));
        }
        return matcher.appendTail(styled).toString();
    }

    /**
     * Styles an operation label such as {@code GET /pets/{id}} or {@code GET/PUT /pets/{id}}: every leading HTTP method is
     * colored and the path template parameters are highlighted. Text that does not start with an HTTP method is styled
     * as a path template only.
     *
     * @param operation the operation label
     * @return the styled operation
     */
    public static String operation(String operation) {
        if (StringUtils.isBlank(operation)) {
            return StringUtils.defaultString(operation);
        }
        int space = operation.indexOf(' ');
        String methods = space > 0 ? operation.substring(0, space) : "";
        if (!isMethodList(methods)) {
            return pathTemplate(operation);
        }
        return styleMethodList(methods) + " " + pathTemplate(operation.substring(space + 1));
    }

    /**
     * Styles an HTTP status code (or family such as {@code 5XX}) by family: 2xx green, 3xx cyan, 4xx yellow,
     * 5xx bold red, and CATS-internal 9xx codes magenta. Anything else is returned unchanged.
     *
     * @param code the status code
     * @return the styled code
     */
    public static String statusCode(Object code) {
        String text = code == null ? "" : String.valueOf(code).strip();
        if (text.length() != 3 || !Character.isDigit(text.charAt(0))) {
            return text;
        }
        return STATUS_STYLES.getOrDefault(text.charAt(0), UnaryOperator.identity()).apply(text);
    }

    /**
     * Colors status codes embedded in free text (a trailing code such as {@code Unexpected behaviour 500} or an
     * {@code HTTP 404} mention) by family, leaving every other number untouched.
     *
     * @param text the text
     * @return the text with highlighted status codes
     */
    public static String statusCodesIn(String text) {
        if (StringUtils.isEmpty(text)) {
            return StringUtils.defaultString(text);
        }
        String styled = HTTP_PREFIXED_STATUS.matcher(text).replaceAll(match -> Matcher.quoteReplacement(statusCode(match.group())));
        return TRAILING_STATUS.matcher(styled).replaceAll(match -> Matcher.quoteReplacement(statusCode(match.group())));
    }

    /**
     * Styles every {@code METHOD /path} route embedded in free text (see {@link #operation(String)}), leaving the rest
     * of the text untouched.
     *
     * @param text the text
     * @return the text with highlighted routes
     */
    public static String routesIn(String text) {
        if (StringUtils.isEmpty(text)) {
            return StringUtils.defaultString(text);
        }
        return EMBEDDED_ROUTE.matcher(text).replaceAll(match -> Matcher.quoteReplacement(operation(match.group())));
    }

    /**
     * Highlights CLI flags (e.g. {@code --refData}, {@code -b}) and {@code cats <command>} mentions embedded in free text
     * using the accent color, so actionable hints stand out.
     *
     * @param text the text
     * @return the text with highlighted hints
     */
    public static String commandHintsIn(String text) {
        return commandHintsIn(text, UnaryOperator.identity());
    }

    /**
     * Highlights CLI flags and {@code cats <command>} mentions in the accent color while styling the remaining text with
     * {@code baseStyle}, so hints stay visible inside dimmed sentences.
     *
     * @param text      the text
     * @param baseStyle the style of the non-hint segments
     * @return the styled text
     */
    public static String commandHintsIn(String text, UnaryOperator<String> baseStyle) {
        return commandHintsIn(text, baseStyle, AnsiUtils::cyan);
    }

    /**
     * Styles CLI flags and {@code cats <command>} mentions with {@code hintStyle} and the remaining text with
     * {@code baseStyle}.
     *
     * @param text      the text
     * @param baseStyle the style of the non-hint segments
     * @param hintStyle the style of the hints
     * @return the styled text
     */
    public static String commandHintsIn(String text, UnaryOperator<String> baseStyle, UnaryOperator<String> hintStyle) {
        if (StringUtils.isEmpty(text)) {
            return StringUtils.defaultString(text);
        }
        Matcher matcher = COMMAND_HINT.matcher(text);
        StringBuilder styled = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            styled.append(styleSegment(text.substring(last, matcher.start()), baseStyle)).append(hintStyle.apply(matcher.group()));
            last = matcher.end();
        }
        return styled.append(styleSegment(text.substring(last), baseStyle)).toString();
    }

    private static String styleSegment(String segment, UnaryOperator<String> style) {
        return segment.isEmpty() ? "" : style.apply(segment);
    }

    /**
     * Renders a section title with the accent marker, e.g. {@code ▌Errors by reason}.
     *
     * @param title the section title
     * @return the styled title
     */
    public static String sectionTitle(String title) {
        return AnsiUtils.boldCyan(SECTION_MARK) + AnsiUtils.bold(title);
    }

    /**
     * Renders a section title with the accent marker followed by dimmed metadata, e.g. {@code ▌Field fuzzers 129}.
     *
     * @param title the section title
     * @param meta  dimmed metadata shown after the title
     * @return the styled title
     */
    public static String sectionTitle(String title, Object meta) {
        return sectionTitle(title) + " " + AnsiUtils.dim(meta);
    }

    /**
     * Renders the first line of a command output: the title in bold (with a leading {@code CATS} brand in the accent
     * color) followed by dimmed, dot-separated details. Blank details are skipped.
     *
     * @param title   the title, e.g. {@code CATS Fuzzers}
     * @param details dimmed details, e.g. {@code 298 registered}
     * @return the styled title line
     */
    public static String commandTitle(String title, String... details) {
        String styledTitle = title != null && title.startsWith(BRAND)
                ? brand(BRAND) + AnsiUtils.bold(title.substring(BRAND.length()))
                : AnsiUtils.bold(StringUtils.defaultString(title));
        return Stream.concat(Stream.of(styledTitle), Arrays.stream(details).filter(StringUtils::isNotBlank).map(AnsiUtils::dim))
                .collect(Collectors.joining(ConsoleUtils.dotSeparator()));
    }

    /**
     * Renders a count in bold followed by its singular/plural noun, e.g. {@code 13 paths}.
     *
     * @param count    the count
     * @param singular the singular noun
     * @return the styled count
     */
    public static String count(long count, String singular) {
        return AnsiUtils.bold(ConsoleUtils.formatNumber(count)) + " " + singular + (count == 1L ? "" : "s");
    }

    /**
     * Renders the CATS brand word in the accent color.
     *
     * @param name the brand text, usually {@code CATS}
     * @return the styled brand
     */
    public static String brand(String name) {
        return AnsiUtils.boldCyan(name);
    }

    /**
     * Renders a thin proportional bar ({@code ━━━━}) padded with spaces to {@code width}, so columns that follow stay
     * aligned. Any non-zero value gets at least one cell.
     *
     * @param value the value
     * @param max   the value that fills the whole bar
     * @param width the bar width in cells
     * @param color the bar color
     * @return the styled bar
     */
    public static String countBar(long value, long max, int width, Ansi.Color color) {
        int cells = Math.max(width, 1);
        int filled = filledCells(value, max, cells);
        String bar = filled == 0 ? "" : AnsiUtils.color(BAR_CELL.repeat(filled), color);
        return bar + " ".repeat(cells - filled);
    }

    /**
     * Renders a stacked error/warning/success bar ({@code ━━━━━━━━}) of exactly {@code width} cells, using the largest
     * remainder method so every non-zero segment gets at least one cell. An empty total renders a dim track.
     *
     * @param width    the bar width in cells
     * @param errors   number of errors (red)
     * @param warnings number of warnings (yellow)
     * @param success  number of successes (green)
     * @return the styled bar
     */
    public static String resultBar(int width, long errors, long warnings, long success) {
        int cells = Math.max(width, 3);
        long[] values = {Math.max(errors, 0), Math.max(warnings, 0), Math.max(success, 0)};
        long total = Arrays.stream(values).sum();
        if (total == 0) {
            return AnsiUtils.dim(TRACK_CELL.repeat(cells));
        }
        int[] allocation = allocateCells(values, total, cells);
        Ansi.Color[] colors = {Ansi.Color.RED, Ansi.Color.YELLOW, Ansi.Color.GREEN};
        return IntStream.range(0, values.length)
                .filter(index -> allocation[index] > 0)
                .mapToObj(index -> AnsiUtils.color(BAR_CELL.repeat(allocation[index]), colors[index]))
                .collect(Collectors.joining());
    }

    /**
     * Wraps {@code label} in an OSC 8 hyperlink pointing to {@code url} when colors are enabled and the terminal supports
     * hyperlinks; otherwise returns the plain {@code url}, so the destination is never lost.
     *
     * @param url   the link target
     * @param label the visible link text
     * @return the hyperlink or the plain url
     */
    public static String hyperlink(String url, String label) {
        if (StringUtils.isBlank(url)) {
            return StringUtils.defaultString(label);
        }
        if (!Ansi.isEnabled() || !TerminalHyperlinkPolicy.isSupported() || StringUtils.isBlank(label)) {
            return url;
        }
        return OSC + url + ST + label + OSC + ST;
    }

    /**
     * Right-pads a possibly styled string to the given visible width.
     *
     * @param styled the text, possibly containing ANSI escape sequences
     * @param width  the visible width
     * @return the padded text
     */
    public static String padVisible(String styled, int width) {
        String text = StringUtils.defaultString(styled);
        return text + " ".repeat(Math.max(0, width - ConsoleUtils.visibleLength(text)));
    }

    /**
     * Left-pads a possibly styled string to the given visible width.
     *
     * @param styled the text, possibly containing ANSI escape sequences
     * @param width  the visible width
     * @return the padded text
     */
    public static String padVisibleLeft(String styled, int width) {
        String text = StringUtils.defaultString(styled);
        return " ".repeat(Math.max(0, width - ConsoleUtils.visibleLength(text))) + text;
    }

    /**
     * A term and its description, rendered as an aligned two-column definition list.
     *
     * @param term        the term (plain text)
     * @param description the description (plain text)
     */
    public record Definition(String term, String description) {
    }

    /**
     * Computes the term column width of a definition list: the longest term, capped at {@code maxWidth}.
     *
     * @param definitions the definitions
     * @param maxWidth    the maximum column width
     * @return the term column width
     */
    public static int termWidth(List<Definition> definitions, int maxWidth) {
        int longest = definitions.stream().mapToInt(definition -> StringUtils.length(definition.term())).max().orElse(0);
        return Math.clamp(longest, 1, Math.max(maxWidth, 1));
    }

    /**
     * Renders an aligned two-column definition list: terms are padded to {@code termWidth} and descriptions wrap to the
     * terminal width with a hanging indent. Terms longer than the column are placed on their own line.
     *
     * @param definitions      the definitions
     * @param termWidth        the term column width
     * @param termStyle        the term style
     * @param descriptionStyle the description style
     * @return the rendered lines
     */
    public static List<String> definitionList(List<Definition> definitions, int termWidth,
                                              UnaryOperator<String> termStyle, UnaryOperator<String> descriptionStyle) {
        String indent = " ".repeat(TERM_GAP.length() + termWidth + TERM_GAP.length());
        int descriptionWidth = Math.max(ConsoleUtils.getTerminalWidth() - indent.length() - 1, MIN_WRAP_WIDTH);
        return definitions.stream()
                .flatMap(definition -> renderDefinition(definition, termWidth, indent, wrap(definition.description(), descriptionWidth))
                        .stream().map(line -> line.styled(termStyle, descriptionStyle)))
                .toList();
    }

    /**
     * Greedily wraps words to the given width; words longer than the width are kept whole.
     *
     * @param text  the text
     * @param width the maximum line width
     * @return the wrapped lines (empty for blank text)
     */
    public static List<String> wrap(String text, int width) {
        if (StringUtils.isBlank(text)) {
            return List.of();
        }
        return wrapTokens(List.of(text.strip().split("\\s+")), " ", width);
    }

    /**
     * Greedily wraps tokens joined by {@code separator} to the given visible width (ANSI escape sequences are not
     * counted); tokens are never split.
     *
     * @param tokens    the tokens
     * @param separator the separator placed between tokens on the same line
     * @param width     the maximum line width
     * @return the wrapped lines
     */
    public static List<String> wrapTokens(List<String> tokens, String separator, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String token : tokens) {
            if (!line.isEmpty() && ConsoleUtils.visibleLength(line + separator + token) > width) {
                lines.add(line.toString());
                line.setLength(0);
            }
            line.append(line.isEmpty() ? "" : separator).append(token);
        }
        if (!line.isEmpty()) {
            lines.add(line.toString());
        }
        return List.copyOf(lines);
    }

    /**
     * Prefixes the first line with {@code firstPrefix} and every following line with {@code continuationPrefix},
     * styling the line content.
     *
     * @param lines              the lines
     * @param firstPrefix        the prefix of the first line
     * @param continuationPrefix the prefix of the following lines
     * @param style              the content style
     * @return the prefixed lines
     */
    public static List<String> hangingIndent(List<String> lines, String firstPrefix, String continuationPrefix, UnaryOperator<String> style) {
        return IntStream.range(0, lines.size())
                .mapToObj(index -> (index == 0 ? firstPrefix : continuationPrefix) + style.apply(lines.get(index)))
                .toList();
    }

    private record DefinitionLine(String prefix, String term, String padding, String description) {
        String styled(UnaryOperator<String> termStyle, UnaryOperator<String> descriptionStyle) {
            String styledTerm = term.isEmpty() ? "" : termStyle.apply(term);
            String styledDescription = description.isEmpty() ? "" : descriptionStyle.apply(description);
            return (prefix + styledTerm + padding + styledDescription).stripTrailing();
        }
    }

    private static List<DefinitionLine> renderDefinition(Definition definition, int termWidth, String indent, List<String> wrapped) {
        String term = StringUtils.defaultString(definition.term());
        boolean ownLine = term.length() > termWidth;
        List<DefinitionLine> lines = new ArrayList<>();
        if (ownLine || wrapped.isEmpty()) {
            lines.add(new DefinitionLine(TERM_GAP, term, "", ""));
        }
        IntStream.range(0, wrapped.size()).forEach(index -> lines.add(index == 0 && !ownLine
                ? new DefinitionLine(TERM_GAP, term, " ".repeat(termWidth - term.length()) + TERM_GAP, wrapped.getFirst())
                : new DefinitionLine(indent, "", "", wrapped.get(index))));
        return lines;
    }

    private static int filledCells(long value, long max, int cells) {
        if (value <= 0 || max <= 0) {
            return 0;
        }
        long scaled = Math.round((double) Math.min(value, max) * cells / max);
        return Math.clamp(scaled, 1, cells);
    }

    private static int[] allocateCells(long[] values, long total, int cells) {
        int nonZero = (int) Arrays.stream(values).filter(value -> value > 0).count();
        int distributable = cells - nonZero;
        double[] exact = Arrays.stream(values).mapToDouble(value -> value > 0 ? (double) value * distributable / total : 0).toArray();
        int[] allocation = IntStream.range(0, values.length)
                .map(index -> values[index] > 0 ? 1 + (int) Math.floor(exact[index]) : 0)
                .toArray();
        int remaining = cells - Arrays.stream(allocation).sum();
        IntStream.range(0, values.length).boxed()
                .filter(index -> values[index] > 0)
                .sorted((left, right) -> Double.compare(exact[right] - Math.floor(exact[right]), exact[left] - Math.floor(exact[left])))
                .limit(remaining)
                .forEach(index -> allocation[index]++);
        return allocation;
    }

    private static boolean isMethodList(String token) {
        return !token.isEmpty() && Arrays.stream(token.split("/", -1))
                .allMatch(method -> HTTP_METHODS.contains(method.toUpperCase(Locale.ROOT)));
    }

    private static String styleMethodList(String methods) {
        return Arrays.stream(methods.split("/"))
                .map(ConsoleStyleUtils::httpMethod)
                .collect(Collectors.joining(AnsiUtils.dim("/")));
    }
}
