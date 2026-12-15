package com.endava.cats.dsl.impl;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsException;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Parser used to run the authentication script to supply credentials to the fuzzers.
 */
public class AuthScriptProviderParser implements Parser {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(AuthScriptProviderParser.class);
    private long t0 = System.currentTimeMillis();
    private String existingValue;


    @Override
    public String parse(String expression, Map<String, String> context) {
        Map<String, String> safeContext = context == null ? Map.of() : context;
        if (Boolean.parseBoolean(safeContext.getOrDefault(Parser.DRY_RUN, "false"))) {
            return expression;
        }
        String script = safeContext.get(Parser.AUTH_SCRIPT);
        int authRefreshInterval = Integer.parseInt(safeContext.getOrDefault(Parser.AUTH_REFRESH, "0"));

        if (authRefreshInterval > 0 && refreshIntervalElapsed(authRefreshInterval)) {
            logger.debug("Refresh interval passed.");
            t0 = System.currentTimeMillis();
            existingValue = runScript(script);
        }

        if (existingValue == null) {
            existingValue = runScript(script);
        }
        return existingValue;
    }

    private String runScript(String script) {
        logger.note("Running script {} to get credentials", script);
        CatsExecutionCancelledException.check();
        try {
            Process process = new ProcessBuilder(script).redirectErrorStream(true).start();
            ExecutionCancellation.onCancel(() -> stopScript(process));
            String output = readScriptOutput(process);
            CatsExecutionCancelledException.check();
            return output;
        } catch (IOException | RuntimeException e) {
            CatsExecutionCancelledException.check();
            throw new CatsException(e);
        } finally {
            ExecutionCancellation.clearAbortAction();
        }
    }

    private static String readScriptOutput(Process process) throws IOException {
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line);
            }
        }
        return output.toString();
    }

    private static void stopScript(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private boolean refreshIntervalElapsed(int authRefreshInterval) {
        return (System.currentTimeMillis() - t0) / 1000 >= authRefreshInterval;
    }
}
