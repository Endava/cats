package com.endava.cats.util;

import org.apache.commons.lang3.Strings;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;

/**
 * Reads untrusted XML request and response bodies without DTDs or external entities.
 */
public abstract class XmlUtils {

    private XmlUtils() {
        // utility class
    }

    /**
     * Tells whether a body may be parsed as XML: it starts with an element and declares no DTD.
     *
     * @param body the body
     * @return {@code true} for a candidate XML document
     */
    public static boolean isParsableXml(String body) {
        return body != null && body.stripLeading().startsWith("<") && !Strings.CI.contains(body, "<!DOCTYPE");
    }

    /**
     * Creates a stream reader that never resolves DTDs or external entities.
     *
     * @param body the XML document
     * @return the reader, which the caller must close
     * @throws XMLStreamException when the reader cannot be created
     */
    public static XMLStreamReader safeReader(String body) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(new StringReader(body));
    }
}
