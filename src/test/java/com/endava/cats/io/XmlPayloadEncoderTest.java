package com.endava.cats.io;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.media.XML;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class XmlPayloadEncoderTest {

    @ParameterizedTest
    @CsvSource({
            "application/xml, true",
            "text/xml, true",
            "application/problem+xml, true",
            "application/xml; charset=utf-8, true",
            "application/json, false",
            "'', false"
    })
    void shouldDetectXmlContentType(String contentType, boolean expected) {
        Assertions.assertThat(XmlPayloadEncoder.isXmlContentType(contentType)).isEqualTo(expected);
    }

    @Test
    void shouldEncodeJsonObjectWithXmlAttributesNestedObjectsAndWrappedArrays() {
        ObjectSchema actorSchema = new ObjectSchema();
        actorSchema.setXml(new XML().name("actor"));
        actorSchema.addProperty("billing", new IntegerSchema().xml(new XML().name("billing").attribute(true)));
        actorSchema.addProperty("name", new StringSchema());

        ObjectSchema directorSchema = new ObjectSchema();
        directorSchema.setXml(new XML().name("director"));
        directorSchema.addProperty("nationality", new StringSchema().xml(new XML().name("nationality").attribute(true)));
        directorSchema.addProperty("name", new StringSchema());

        ArraySchema castSchema = new ArraySchema();
        castSchema.setXml(new XML().name("cast").wrapped(true));
        castSchema.setItems(new Schema<>().$ref("#/components/schemas/ActorDto"));

        ObjectSchema movieSchema = new ObjectSchema();
        movieSchema.setXml(new XML().name("movie"));
        movieSchema.addProperty("id", new IntegerSchema().xml(new XML().name("id").attribute(true)));
        movieSchema.addProperty("year", new IntegerSchema().xml(new XML().name("year").attribute(true)));
        movieSchema.addProperty("title", new StringSchema());
        movieSchema.addProperty("genre", new StringSchema());
        movieSchema.addProperty("director", new Schema<>().$ref("#/components/schemas/DirectorDto"));
        movieSchema.addProperty("cast", castSchema);

        Map<String, Schema> schemaMap = Map.of(
                "ActorDto", actorSchema,
                "DirectorDto", directorSchema,
                "MovieDto", movieSchema);

        String payload = """
                {
                  "year": 1999,
                  "title": "The Matrix & Reloaded",
                  "genre": "SCIFI",
                  "director": {"nationality": "US", "name": "Wachowski"},
                  "cast": [{"billing": 1, "name": "Keanu Reeves"}]
                }
                """;

        String xml = XmlPayloadEncoder.encode(payload, new Schema<>().$ref("#/components/schemas/MovieDto"), schemaMap);

        Assertions.assertThat(xml).isEqualTo(
                "<movie year=\"1999\">" +
                        "<title>The Matrix &amp; Reloaded</title>" +
                        "<genre>SCIFI</genre>" +
                        "<director nationality=\"US\"><name>Wachowski</name></director>" +
                        "<cast><actor billing=\"1\"><name>Keanu Reeves</name></actor></cast>" +
                        "</movie>");
    }

    @Test
    void shouldReturnRawPayloadWhenInvalidJsonOrEmptyObject() {
        ObjectSchema emptySchema = new ObjectSchema();
        emptySchema.setXml(new XML().name("movie"));
        Assertions.assertThat(XmlPayloadEncoder.encode("{}", emptySchema, Map.of())).isEqualTo("<movie/>");
        Assertions.assertThat(XmlPayloadEncoder.encode("not-json", emptySchema, Map.of())).isEqualTo("not-json");
        Assertions.assertThat(XmlPayloadEncoder.encode("", emptySchema, Map.of())).isEmpty();
        Assertions.assertThat(XmlPayloadEncoder.encode(null, emptySchema, Map.of())).isEmpty();
    }

    @Test
    void shouldHandleStripRootIdRootArraysPrimitiveArraysAndSpecialCharacters() {
        ObjectSchema itemSchema = new ObjectSchema();
        itemSchema.setXml(new XML().name("entry"));
        itemSchema.addProperty("id", new IntegerSchema());
        itemSchema.addProperty("tags", new ArraySchema().items(new StringSchema()));
        itemSchema.addProperty("wrappedTags", new ArraySchema().xml(new XML().wrapped(true)).items(new StringSchema()));

        String objPayload = "{\"id\": 10, \"tags\": [\"a<b\", null, \"c>d\"], \"wrappedTags\": [\"x'y\", \"z\\\"w\"], \"nilField\": null}";
        String strippedXml = XmlPayloadEncoder.encode(objPayload, itemSchema, Map.of(), true);
        Assertions.assertThat(strippedXml)
                .doesNotContain("<id>")
                .contains("<tags>a&lt;b</tags><tags>c&gt;d</tags>")
                .contains("<wrappedTags><item>x&apos;y</item><item>z&quot;w</item></wrappedTags>");

        ArraySchema rootArraySchema = new ArraySchema();
        rootArraySchema.setXml(new XML().name("entries"));
        rootArraySchema.setItems(itemSchema);
        String rootArrayXml = XmlPayloadEncoder.encode("[{\"id\": 1}, \"raw<val\"]", rootArraySchema, null, false);
        Assertions.assertThat(rootArrayXml)
                .isEqualTo("<entries><entry><id>1</id></entry><entry>raw&lt;val</entry></entries>");

        String primitiveRootXml = XmlPayloadEncoder.encode("\"hello & world\"", new StringSchema(), Map.of());
        Assertions.assertThat(primitiveRootXml).isEqualTo("<root>hello &amp; world</root>");

        String alreadyXmlRoot = XmlPayloadEncoder.encode("\"<foo>bar</foo>\"", new StringSchema(), Map.of());
        Assertions.assertThat(alreadyXmlRoot).isEqualTo("<foo>bar</foo>");

        String jsonStringRootXml = XmlPayloadEncoder.encode("123", new IntegerSchema(), Map.of());
        Assertions.assertThat(jsonStringRootXml).isEqualTo("<root>123</root>");

        Assertions.assertThat(XmlPayloadEncoder.encode("null", new ObjectSchema().xml(new XML().name("empty")), Map.of()))
                .isEqualTo("<empty/>");
        Assertions.assertThat(XmlPayloadEncoder.encode("<broken>", new StringSchema(), Map.of()))
                .isEqualTo("<broken>");
        Assertions.assertThat(XmlPayloadEncoder.encode("{not<json", new StringSchema(), Map.of()))
                .isEqualTo("{not<json");
        Assertions.assertThat(XmlPayloadEncoder.encode("{\"name\":\"ok\"}",
                        new ObjectSchema().xml(new XML().name("   ")), Map.of(), true))
                .isEqualTo("<root><name>ok</name></root>");

        Schema<?> unresolvedRef = new Schema<>().$ref("#/components/schemas/Missing");
        Assertions.assertThat(XmlPayloadEncoder.encode("{\"a\":1}", unresolvedRef, Map.of()))
                .isEqualTo("<root><a>1</a></root>");

        ObjectSchema objAttrSchema = new ObjectSchema();
        objAttrSchema.addProperty("meta", new ObjectSchema().xml(new XML().name("  ").attribute(true)));
        Assertions.assertThat(XmlPayloadEncoder.encode("{\"meta\":{\"k\":\"v\"}}", objAttrSchema, Map.of()))
                .isEqualTo("<root><meta><k>v</k></meta></root>");

        Assertions.assertThat(XmlPayloadEncoder.encode("[null, 7]", null, null))
                .isEqualTo("<root><item>7</item></root>");
    }
}
