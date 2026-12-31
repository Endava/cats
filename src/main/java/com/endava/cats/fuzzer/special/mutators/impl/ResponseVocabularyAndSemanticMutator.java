package com.endava.cats.fuzzer.special.mutators.impl;

import com.endava.cats.fuzzer.special.mutators.api.BodyMutator;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.generator.simple.DescriptionLiteralExtractor;
import com.endava.cats.generator.simple.SemanticValidValueGenerator;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * Mutates a field during continuous random fuzzing using mined 2XX response vocabulary,
 * realistic multi-sentence prose for free-text fields, or schema-bounded small domain numbers.
 */
@Singleton
public class ResponseVocabularyAndSemanticMutator implements BodyMutator {
    private final RuntimeResourcePool runtimeResourcePool;

    @Inject
    public ResponseVocabularyAndSemanticMutator(RuntimeResourcePool runtimeResourcePool) {
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public String mutate(String inputJson, String selectedField) {
        return mutate(inputJson, selectedField, null);
    }

    @Override
    public String mutate(String inputJson, String selectedField, FuzzingData fuzzingData) {
        if (StringUtils.isBlank(inputJson) || StringUtils.isBlank(selectedField)) {
            return inputJson;
        }
        Schema<?> schema = Mutator.resolveFieldSchema(fuzzingData, selectedField);
        Object replacement = selectReplacementValue(inputJson, selectedField, schema);
        return CatsUtil.justReplaceField(inputJson, selectedField, replacement).json();
    }

    private Object selectReplacementValue(String inputJson, String selectedField, Schema<?> schema) {
        List<Object> vocabulary = runtimeResourcePool.vocabularyValuesForField(selectedField).stream()
                .filter(candidate -> SemanticValidValueGenerator.matchesSchema(candidate, schema))
                .toList();
        if (!vocabulary.isEmpty()) {
            return pickRandom(vocabulary);
        }
        List<String> descriptionLiterals = DescriptionLiteralExtractor.extractLiterals(schema);
        if (!descriptionLiterals.isEmpty()) {
            return pickRandom(descriptionLiterals);
        }
        if (SemanticValidValueGenerator.isProseField(selectedField, schema)) {
            List<String> prose = SemanticValidValueGenerator.proseSamplesFor(
                    selectedField, schema, runtimeResourcePool.observedFreeTextValues());
            if (!prose.isEmpty()) {
                return pickRandom(prose);
            }
        }
        Object currentValue = JsonUtils.getVariableFromJson(inputJson, selectedField);
        if (currentValue instanceof Boolean bool) {
            return !bool;
        }
        if (SemanticValidValueGenerator.isNumericSchema(schema) || currentValue instanceof Number) {
            return SemanticValidValueGenerator.randomDomainNumber(schema);
        }
        List<String> fallbackProse = SemanticValidValueGenerator.proseSamplesFor(schema);
        return fallbackProse.isEmpty() ? "example value" : pickRandom(fallbackProse);
    }

    private static <T> T pickRandom(List<T> items) {
        return items.get(CatsRandom.instance().nextInt(items.size()));
    }

    @Override
    public String description() {
        return "replace field with mined 2XX response vocabulary, realistic prose, or small domain-boundary numbers";
    }
}
