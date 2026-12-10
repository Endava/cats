package com.endava.cats.openapi.diff;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class SchemaFingerprinterTest {
    @Test
    void shouldFingerprintCompositionIndependentlyOfMemberOrderButDetectConstraintChanges() {
        var base = new Schema<>().oneOf(List.of(new IntegerSchema(), new StringSchema()))
                .anyOf(List.of(new ArraySchema().items(new StringSchema())))
                .allOf(List.of(new ObjectSchema().additionalProperties(new StringSchema())))
                .not(new ObjectSchema().additionalProperties(false))
                .discriminator(new Discriminator().propertyName("kind").mapping(Map.of("a", "#/components/schemas/A")));
        var target = new Schema<>().oneOf(List.of(new StringSchema(), new IntegerSchema()))
                .anyOf(List.of(new ArraySchema().items(new StringSchema())))
                .allOf(List.of(new ObjectSchema().additionalProperties(new StringSchema())))
                .not(new ObjectSchema().additionalProperties(false))
                .discriminator(new Discriminator().propertyName("kind").mapping(Map.of("a", "#/components/schemas/A")));
        var baseFingerprint = SchemaFingerprinter.fingerprint(null, base, new HashSet<>());

        Assertions.assertThat(SchemaFingerprinter.fingerprint(null, target, new HashSet<>())).isEqualTo(baseFingerprint);
        target.getDiscriminator().setMapping(Map.of("a", "#/components/schemas/B"));
        Assertions.assertThat(SchemaFingerprinter.fingerprint(null, target, new HashSet<>())).isNotEqualTo(baseFingerprint);
        target.setDiscriminator(new Discriminator().propertyName("kind"));
        Assertions.assertThat(SchemaFingerprinter.fingerprint(null, target, new HashSet<>())).isNotEqualTo(baseFingerprint);
    }

    @Test
    void shouldTrackMissingReferencesAndRetainTheOriginalSchemaWhenUnresolved() {
        var missing = new Schema<>().$ref("#/components/schemas/Unknown");
        var api = new OpenAPI().components(new Components().addSchemas("Known", new StringSchema()));
        var references = new HashSet<String>();

        Assertions.assertThat(SchemaFingerprinter.fingerprint(api, missing, references)).isEqualTo("$ref:Unknown");
        Assertions.assertThat(references).containsExactly("Unknown");
        Assertions.assertThat(SchemaFingerprinter.fingerprintComponentSchema(api, "Unknown")).isEqualTo("missing");
        Assertions.assertThat(SchemaFingerprinter.fingerprintComponentSchema(new OpenAPI(), "Known")).isEqualTo("missing");
        Assertions.assertThat(SchemaFingerprinter.fingerprintComponentSchema(null, "Known")).isEqualTo("missing");
        Assertions.assertThat(SchemaFingerprinter.resolveSchema(api, missing)).isSameAs(missing);
        Assertions.assertThat(SchemaFingerprinter.resolveSchema(api, null)).isNull();
        Assertions.assertThat(SchemaFingerprinter.fingerprint(api, null, Set.of())).isEqualTo("null");
    }
}
