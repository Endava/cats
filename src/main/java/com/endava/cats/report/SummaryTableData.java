package com.endava.cats.report;

import com.endava.cats.model.CatsTestCaseSummary;
import com.google.gson.Gson;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Compact, script-safe HTML_JS data: test rows followed by shared problem labels and anchors. */
public final class SummaryTableData {
    private static final Gson SCRIPT_JSON = new Gson();

    private SummaryTableData() {
    }

    /**
     * Encodes rows as [id, fuzzer, method, path, scenario, result, reason, switched, problemId], followed by
     * the linked file for tests without an HTML page, which is blank when no file was written.
     * Gson's HTML escaping keeps embedded closing script tags inert until JSON.parse reads the data.
     *
     * @param page the complete tests and problem cards
     * @return a JSON pair of all rows and the shared problem label/anchor index, in chunks which are created while iterating
     */
    public static Iterable<String> of(ProblemPage page) {
        return () -> chunks(page).iterator();
    }

    private static Stream<String> chunks(ProblemPage page) {
        List<ProblemPage.TestRow> tests = page.testRows();
        Stream<String> rows = IntStream.range(0, tests.size())
                .mapToObj(index -> (index == 0 ? "" : ",") + SCRIPT_JSON.toJson(row(tests.get(index).tc())));
        // concat stays lazy, while iterating over flatMap buffers all rows
        return Stream.concat(Stream.concat(Stream.of("[["), rows), Stream.of("],", SCRIPT_JSON.toJson(labels(page)), "]"));
    }

    private static Map<String, List<String>> labels(ProblemPage page) {
        return page.cards().stream().collect(Collectors.toMap(ProblemCard::id,
                card -> List.of(ProblemPage.label(card), card.anchor()), (first, _) -> first, LinkedHashMap::new));
    }

    private static List<Object> row(CatsTestCaseSummary test) {
        List<Object> row = List.of(text(test.getId()), text(test.getFuzzer()), text(test.getHttpMethod()), text(test.getPath()),
                text(test.getScenario()), text(test.getResult()), text(test.getResultReason()), test.isSwitchedResult(), text(test.getProblemId()));
        return test.isHtmlOmitted() || !test.hasPage() ? Stream.concat(row.stream(), Stream.of(text(test.getPage()))).toList() : row;
    }

    private static String text(String value) {
        return StringUtils.defaultString(value);
    }
}
