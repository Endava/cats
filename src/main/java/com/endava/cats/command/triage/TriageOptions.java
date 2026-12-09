package com.endava.cats.command.triage;

import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Triage settings supplied on the command line.
 *
 * @param includeWarnings          include warning test cases in triage; by default only error test cases are triaged
 * @param verify                   replay one representative request per occurrence against the server
 * @param serverUrl                optional base URL override for {@code --verify}
 * @param headers                  header overrides for {@code --verify}
 * @param environment              resolves masked {@code $$VAR} report placeholders (normally {@link System#getenv(String)})
 * @param includeResponseFields    emit overlay actions for undeclared top-level 2XX JSON response properties
 * @param componentResponseRefs    raw contract response {@code $ref} mappings before parser resolution
 * @param declaredComponentSchemas raw contract {@code components.schemas} names before inline schema flattening
 */
public record TriageOptions(boolean includeWarnings,
                            boolean verify,
                            String serverUrl,
                            Map<String, String> headers,
                            UnaryOperator<String> environment,
                            boolean includeResponseFields,
                            Map<String, String> componentResponseRefs,
                            Set<String> declaredComponentSchemas) {

    public TriageOptions {
        componentResponseRefs = componentResponseRefs == null ? Map.of() : Map.copyOf(componentResponseRefs);
        declaredComponentSchemas = declaredComponentSchemas == null ? Set.of() : Set.copyOf(declaredComponentSchemas);
    }

    public TriageOptions(boolean includeWarnings,
                         boolean verify,
                         String serverUrl,
                         Map<String, String> headers,
                         UnaryOperator<String> environment) {
        this(includeWarnings, verify, serverUrl, headers, environment, false, Map.of(), Set.of());
    }

    public TriageOptions(boolean includeWarnings,
                         boolean verify,
                         String serverUrl,
                         Map<String, String> headers,
                         UnaryOperator<String> environment,
                         boolean includeResponseFields) {
        this(includeWarnings, verify, serverUrl, headers, environment, includeResponseFields, Map.of(), Set.of());
    }
}
