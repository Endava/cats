package com.endava.cats.report;

import com.endava.cats.model.CatsTestCase;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts the HTML test pages written for each combination of operation, result and result reason.
 */
final class HtmlPageLimit {
    private final Map<Group, Integer> pages = new ConcurrentHashMap<>();

    /**
     * Checks if the page of the given test case must be written, counting it towards its group.
     *
     * @param testCase the test case about to be written
     * @param max      the maximum number of pages per group; zero or less means no limit
     * @return {@code true} if the page is within the limit
     */
    boolean allows(CatsTestCase testCase, int max) {
        return max <= 0 || pages.merge(Group.of(testCase), 1, Integer::sum) <= max;
    }

    void reset() {
        pages.clear();
    }

    private record Group(String path, String httpMethod, String result, String reason) {
        static Group of(CatsTestCase testCase) {
            return new Group(testCase.getContractPath(), testCase.getHttpMethod(), testCase.getResult(), testCase.getResultReason());
        }
    }
}
