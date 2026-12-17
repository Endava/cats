package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyDynamic;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Fuzzer that checks if deleted resources are still available.
 */
@HttpFuzzer
@SecondPhaseFuzzer(triggers = {SecondPhaseFuzzer.Trigger.PATH_COMPLETED, SecondPhaseFuzzer.Trigger.PATH_RESOURCES_DELETED})
@Singleton
public class CheckDeletedResourcesNotAvailableFuzzer implements Fuzzer {
    private static final ResponseCodeFamily DELETED_RESOURCE_CODES = new ResponseCodeFamilyDynamic(List.of("404", "405", "410"));
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(CheckDeletedResourcesNotAvailableFuzzer.class);
    private final SimpleExecutor simpleExecutor;
    private final CatsGlobalContext catsGlobalContext;
    private final TestCaseListener testCaseListener;
    private final ApiArguments apiArguments;
    private final RuntimeResourcePool runtimeResourcePool;

    /**
     * Creates a new CheckDeletedResourcesNotAvailableFuzzer instance.
     *
     * @param simpleExecutor    the executor
     * @param catsGlobalContext the cats global context
     * @param testCaseListener  the test case listener
     */
    public CheckDeletedResourcesNotAvailableFuzzer(SimpleExecutor simpleExecutor, CatsGlobalContext catsGlobalContext, TestCaseListener testCaseListener) {
        this(simpleExecutor, catsGlobalContext, testCaseListener, new ApiArguments(), null);
    }

    /**
     * Creates a new CheckDeletedResourcesNotAvailableFuzzer instance.
     *
     * @param simpleExecutor    the executor
     * @param catsGlobalContext the cats global context
     * @param testCaseListener  the test case listener
     * @param apiArguments      the API arguments used to resolve server-relative paths
     */
    public CheckDeletedResourcesNotAvailableFuzzer(SimpleExecutor simpleExecutor, CatsGlobalContext catsGlobalContext,
                                                   TestCaseListener testCaseListener, ApiArguments apiArguments) {
        this(simpleExecutor, catsGlobalContext, testCaseListener, apiArguments, null);
    }

    /**
     * Creates a new CheckDeletedResourcesNotAvailableFuzzer instance.
     *
     * @param simpleExecutor      the executor
     * @param catsGlobalContext   the cats global context
     * @param testCaseListener    the test case listener
     * @param apiArguments        the API arguments used to resolve server-relative paths
     * @param runtimeResourcePool the pool used to inspect pre-delete resource snapshots for soft-delete transitions
     */
    @Inject
    public CheckDeletedResourcesNotAvailableFuzzer(SimpleExecutor simpleExecutor, CatsGlobalContext catsGlobalContext,
                                                   TestCaseListener testCaseListener, ApiArguments apiArguments,
                                                   RuntimeResourcePool runtimeResourcePool) {
        this.simpleExecutor = simpleExecutor;
        this.catsGlobalContext = catsGlobalContext;
        this.testCaseListener = testCaseListener;
        this.apiArguments = apiArguments;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (data.getMethod() != HttpMethod.GET) {
            return;
        }

        List<String> matchingDeletes = findMatchingDeletes(data.getPath());
        logger.info("Stored successful DELETE requests matching {}: {}", data.getPath(), matchingDeletes.size());
        Map<String, String> uniqueRelativePaths = new LinkedHashMap<>();
        for (String delete : matchingDeletes) {
            uniqueRelativePaths.putIfAbsent(getRelativePath(delete, apiArguments), delete);
        }
        for (String relativePath : uniqueRelativePaths.keySet()) {
            simpleExecutor.execute(
                    SimpleExecutorContext.builder()
                            .logger(logger)
                            .fuzzer(this)
                            .expectedResponseCode(DELETED_RESOURCE_CODES)
                            .fuzzingData(data)
                            .payload("{}")
                            .path(relativePath)
                            .replaceRefData(false)
                            .replaceUrlParams(false)
                            .scenario("Check that previously deleted resource is not available")
                            .responseProcessor((response, fuzzingData) -> this.checkResponse(response, fuzzingData, relativePath))
                            .build()
            );
        }
        catsGlobalContext.getSuccessfulDeletes().removeAll(matchingDeletes);
    }

    private List<String> findMatchingDeletes(String contractPath) {
        return catsGlobalContext.getSuccessfulDeletes().stream()
                .filter(delete -> matchesContractPath(contractPath, getRelativePath(delete, apiArguments)))
                .toList();
    }

    private static boolean matchesContractPath(String contractPath, String relativePath) {
        if (StringUtils.isBlank(contractPath)) {
            return true;
        }
        if (StringUtils.isBlank(relativePath)) {
            return false;
        }
        return ObservedHttpTarget.matchesTemplate(normalizePath(contractPath), normalizePath(relativePath));
    }

    private static String normalizePath(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private void checkResponse(CatsResponse response, FuzzingData data, String relativePath) {
        int code = response.getResponseCode();
        if (ResponseCodeFamily.isNotFoundOrGone(code) || code == ResponseCodeFamily.STATUS_METHOD_NOT_ALLOWED) {
            testCaseListener.reportResultInfo(logger, data, "Request failed as expected for http method [{}] with response code [{}]",
                    response.getHttpMethod(), response.getResponseCode());
            return;
        }
        Optional<String> softDeleteReason = SoftDeleteDetector.verifySoftDelete(
                response, data, runtimeResourcePool, apiArguments, relativePath);
        if (softDeleteReason.isPresent()) {
            testCaseListener.reportResultInfo(logger, data, "Resource soft-deleted as expected ({})", softDeleteReason.get());
            return;
        }
        testCaseListener.reportResultError(logger, data, "Unexpected response code: %s".formatted(response.getResponseCode()),
                "Request succeeded unexpectedly for http method [{}]: expected [{}], actual [{}]",
                data.getMethod(), "404, 405, 410", response.responseCodeAsString());
    }

    static String getRelativePath(String url, ApiArguments apiArguments) {
        String strippedUrl = stripQueryAndFragment(url);
        if (apiArguments != null) {
            var relative = ObservedHttpTarget.relativeRequestPath(apiArguments, strippedUrl);
            if (relative.isPresent()) {
                return relative.get();
            }
        }
        return getRelativePath(strippedUrl);
    }

    private static String stripQueryAndFragment(String url) {
        if (url == null) {
            return null;
        }
        int queryIdx = url.indexOf('?');
        int fragmentIdx = url.indexOf('#');
        int cut = queryIdx >= 0 && fragmentIdx >= 0 ? Math.min(queryIdx, fragmentIdx) : Math.max(queryIdx, fragmentIdx);
        return cut >= 0 ? url.substring(0, cut) : url;
    }

    static String getRelativePath(String url) {
        try {
            return URI.create(url).toURL().getPath();
        } catch (Exception _) {
            return url;
        }
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.HEAD, HttpMethod.PATCH, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "checks that resources are not available after successful deletes";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
