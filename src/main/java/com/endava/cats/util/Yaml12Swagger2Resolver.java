package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.models.Swagger;
import io.swagger.models.auth.AuthorizationValue;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.refs.RefFormat;
import io.swagger.parser.ResolverCache;
import io.swagger.parser.SwaggerResolver;
import io.swagger.parser.processors.DefinitionsProcessor;
import io.swagger.parser.processors.OperationProcessor;
import io.swagger.parser.processors.ParameterProcessor;
import io.swagger.parser.processors.PathsProcessor;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.parser.util.PathUtils;
import io.swagger.parser.util.RefUtils;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves external references of a Swagger 2.0 contract while quoting YAML 1.1 text scalars
 * in every referenced YAML file before deserialization.
 */
final class Yaml12Swagger2Resolver {
    private static final String REFERENCE_SEPARATOR = "#/";

    private Yaml12Swagger2Resolver() {
    }

    static Swagger resolve(Swagger swagger, List<AuthorizationValue> auths, String location) {
        if (swagger == null) {
            return null;
        }
        ResolverCache cache = new QuotingResolverCache(swagger, auths, location);
        resolveGlobalParameters(swagger, new ParameterProcessor(cache, swagger));
        new PathsProcessor(cache, swagger, new SwaggerResolver.Settings()).processPaths();
        new DefinitionsProcessor(cache, swagger).processDefinitions();
        resolveOperations(swagger, new OperationProcessor(cache, swagger));
        return swagger;
    }

    private static void resolveGlobalParameters(Swagger swagger, ParameterProcessor processor) {
        Map<String, Parameter> parameters = swagger.getParameters();
        if (parameters == null) {
            return;
        }
        for (String key : List.copyOf(parameters.keySet())) {
            Parameter param = parameters.get(key);
            if (param instanceof RefParameter ref && ref.getRefFormat() == RefFormat.RELATIVE) {
                List<Parameter> resolved = processor.processParameters(List.of(ref));
                if (resolved != null && !resolved.isEmpty()) {
                    parameters.put(key, resolved.getFirst());
                }
            }
        }
    }

    private static void resolveOperations(Swagger swagger, OperationProcessor processor) {
        if (swagger.getPaths() == null) {
            return;
        }
        for (var path : swagger.getPaths().values()) {
            if (path != null && path.getOperations() != null) {
                path.getOperations().forEach(processor::processOperation);
            }
        }
    }

    private static final class QuotingResolverCache extends ResolverCache {
        private record WholeFileKey(String file, Class<?> expectedType) {
        }

        private final List<AuthorizationValue> auths;
        private final Path parentDirectory;
        private final String rootPath;
        private final Map<WholeFileKey, Object> wholeFileCache = new HashMap<>();

        private QuotingResolverCache(Swagger swagger, List<AuthorizationValue> auths, String parentFileLocation) {
            super(swagger, auths, parentFileLocation);
            this.auths = auths;
            this.rootPath = parentFileLocation;
            this.parentDirectory = resolveParentDirectory(parentFileLocation);
        }

        private static Path resolveParentDirectory(String location) {
            if (location == null) {
                return new File(".").toPath();
            }
            return FormAwareSwaggerConverter.isRemoteHttpUrl(location) ? null : PathUtils.getParentDirectoryOfFile(location);
        }

        @Override
        protected JsonNode deserialize(String contents, String file) {
            return super.deserialize(prepareExternalContents(contents), file);
        }

        @Override
        public <T> T loadRef(String ref, RefFormat refFormat, Class<T> expectedType) {
            if (refFormat != RefFormat.INTERNAL && ref != null && !ref.contains(REFERENCE_SEPARATOR)) {
                return loadWholeExternalFile(ref, refFormat, expectedType);
            }
            return super.loadRef(ref, refFormat, expectedType);
        }

        private <T> T loadWholeExternalFile(String file, RefFormat refFormat, Class<T> expectedType) {
            WholeFileKey key = new WholeFileKey(file, expectedType);
            Object cached = wholeFileCache.get(key);
            if (cached != null) {
                return expectedType.cast(cached);
            }
            String raw = readExternal(file, refFormat);
            if (raw == null) {
                return null;
            }
            T result = DeserializationUtils.deserialize(prepareExternalContents(raw), file, expectedType);
            updateLocalRefs(file, result);
            wholeFileCache.put(key, result);
            return result;
        }

        private static String prepareExternalContents(String raw) {
            return Yaml12OpenApiParser.normalizeSwagger2Schemas(YamlTextScalars.quote(raw));
        }

        private String readExternal(String file, RefFormat refFormat) {
            try {
                if (parentDirectory != null) {
                    return RefUtils.readExternalRef(file, refFormat, auths, parentDirectory);
                }
                return rootPath != null ? RefUtils.readExternalUrlRef(file, refFormat, auths, rootPath) : null;
            } catch (RuntimeException _) {
                return null;
            }
        }
    }
}
