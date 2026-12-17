package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

@QuarkusTest
class XmlUtilsTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "{\"a\":1}", "plain text", "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x>&e;</x>",
            "<?xml version=\"1.0\"?><!doctype x><x/>"})
    void shouldRejectNonXmlAndDocumentTypeDeclarations(String body) {
        Assertions.assertThat(XmlUtils.isParsableXml(body)).isFalse();
    }

    @Test
    void shouldReadElementsWithoutResolvingEntities() throws XMLStreamException {
        Assertions.assertThat(XmlUtils.isParsableXml("  <error><code>E1</code></error>")).isTrue();
        var reader = XmlUtils.safeReader("<error><code>E1</code></error>");
        try {
            Assertions.assertThat(reader.next()).isEqualTo(XMLStreamConstants.START_ELEMENT);
            Assertions.assertThat(reader.getLocalName()).isEqualTo("error");
        } finally {
            reader.close();
        }
    }

    @Test
    void shouldRefuseUndeclaredEntitiesInsteadOfExpandingThem() {
        Assertions.assertThatThrownBy(() -> {
            var reader = XmlUtils.safeReader("<x>&e;</x>");
            while (reader.hasNext()) {
                reader.next();
            }
        }).isInstanceOf(XMLStreamException.class);
    }
}
