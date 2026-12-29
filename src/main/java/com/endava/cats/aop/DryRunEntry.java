package com.endava.cats.aop;

/**
 * Record representing a dry run entry with information about the path, HTTP method, and associated tests.
 *
 * @param path       The path associated with the dry run entry.
 * @param httpMethod The HTTP method used in the dry run.
 * @param tests      The number of tests planned for the dry run entry.
 */
public record DryRunEntry(String path, String httpMethod, int tests) {
}
