package com.endava.cats.model;

import com.endava.cats.http.HttpMethod;

import java.util.List;

/**
 * This class is used to store the configuration context for the Cats application.
 */
public record CatsConfiguration(String version, String contract, String basePath,
                                List<HttpMethod> httpMethods, int fuzzers, long totalFuzzers, int pathsToRun,
                                int totalPaths, String profile,
                                int maxRequestsPerMinute, int maxRateLimitRetries, int maxRetryAfterInSec,
                                int maxRedirects) {
    public CatsConfiguration(String version, String contract, String basePath,
                             List<HttpMethod> httpMethods, int fuzzers, long totalFuzzers, int pathsToRun,
                             int totalPaths, String profile,
                             int maxRequestsPerMinute, int maxRateLimitRetries, int maxRetryAfterInSec) {
        this(version, contract, basePath, httpMethods, fuzzers, totalFuzzers, pathsToRun, totalPaths, profile,
                maxRequestsPerMinute, maxRateLimitRetries, maxRetryAfterInSec, 0);
    }

    public CatsConfiguration(String version, String contract, String basePath,
                             List<HttpMethod> httpMethods, int fuzzers, long totalFuzzers, int pathsToRun,
                             int totalPaths, String profile) {
        this(version, contract, basePath, httpMethods, fuzzers, totalFuzzers, pathsToRun, totalPaths, profile,
                10000, 3, 30, 0);
    }

    public CatsConfiguration(String version, String contract, String basePath,
                             List<HttpMethod> httpMethods, int fuzzers, long totalFuzzers, int pathsToRun,
                             int totalPaths) {
        this(version, contract, basePath, httpMethods, fuzzers, totalFuzzers, pathsToRun, totalPaths, "full");
    }
}
