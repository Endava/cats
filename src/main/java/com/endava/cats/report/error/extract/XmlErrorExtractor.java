package com.endava.cats.report.error.extract;

import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.report.error.fields.ErrorTypeFields;
import com.endava.cats.report.error.fields.ErrorTypeFields.ErrorType;
import com.endava.cats.util.XmlUtils;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Reads simple XML, SOAP 1.1/1.2 and RFC 9457 XML error envelopes without resolving external resources or DTDs. */
final class XmlErrorExtractor implements ErrorBodyExtractor {
    private static final int MAX_DEPTH = 64;
    private static final Set<String> DETAILS = Set.of("message", "detail", "faultstring", "description");
    private static final Set<String> SOAP = Set.of("http://www.w3.org/2003/05/soap-envelope", "http://schemas.xmlsoap.org/soap/envelope/");
    private static final Set<String> CODES = Set.of("code", "errorcode", "faultcode");

    @Override
    public Optional<ErrorCause> extract(String body) {
        if (!XmlUtils.isParsableXml(body)) {
            return Optional.empty();
        }
        try {
            var reader = XmlUtils.safeReader(body);
            try {
                return read(reader);
            } finally {
                reader.close();
            }
        } catch (XMLStreamException | IllegalArgumentException | MissingResourceException _) {
            return Optional.empty();
        }
    }

    private static Optional<ErrorCause> read(XMLStreamReader reader) throws XMLStreamException {
        var envelope = new Envelope();
        while (reader.hasNext()) {
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> envelope.start(reader);
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> envelope.text.append(reader.getText());
                case XMLStreamConstants.END_ELEMENT -> envelope.end(reader);
                default -> { /* Ignore comments and processing instructions. */ }
            }
        }
        return envelope.cause();
    }

    private record Element(String name, int start, int messageCount) {
        boolean codeContainer() {
            return "code".equals(name) || "subcode".equals(name);
        }
    }

    /** Offsets into one text buffer retain mixed content without copying every nested subtree. */
    private static final class Envelope {
        private final Deque<Element> stack = new ArrayDeque<>();
        private final StringBuilder text = new StringBuilder();
        private final List<String> messages = new ArrayList<>();
        private String title = "";
        private String problemType = "";
        private String instance = "";
        private String code = "";
        private String codeNamespace = "";
        private boolean soap;
        private int faultDepth;

        private void start(XMLStreamReader reader) throws XMLStreamException {
            if (stack.size() >= MAX_DEPTH) {
                throw new XMLStreamException("Excessive error envelope depth");
            }
            String name = reader.getLocalName().toLowerCase(Locale.ROOT);
            boolean soapElement = SOAP.contains(Objects.toString(reader.getNamespaceURI(), ""));
            if (stack.isEmpty()) {
                soap = soapElement && ("envelope".equals(name) || "fault".equals(name));
            }
            if (soapElement && "fault".equals(name) && atFaultPosition()) {
                faultDepth = stack.size() + 1;
            }
            stack.push(new Element(name, text.length(), messages.size()));
        }

        private boolean atFaultPosition() {
            return stack.isEmpty() || (stack.size() == 2 && "body".equals(stack.peek().name()));
        }

        private void end(XMLStreamReader reader) {
            Element element = stack.pop();
            if (soap && (faultDepth == 0 || stack.size() < faultDepth)) {
                faultDepth = 0;
                return;
            }
            String parent = stack.isEmpty() ? "" : stack.peek().name();
            String value = text.substring(element.start()).strip();
            if (!value.isEmpty()) {
                recordElement(reader, element, parent, value);
            }
        }

        private void recordElement(XMLStreamReader reader, Element element, String parent, String value) {
            String name = element.name();
            if (FingerprintingContext.current().isIgnoredField(name)) {
                return;
            }
            if (isFaultCode(name, parent)) {
                faultCode(reader, value);
            } else if (element.messageCount() == messages.size() && isMessage(name, parent)) {
                messages.add(value);
            } else if (!soap) {
                simpleElement(name, parent, value);
            }
        }

        private static boolean isMessage(String name, String parent) {
            return DETAILS.contains(name) || ("text".equals(name) && "reason".equals(parent));
        }

        private boolean isFaultCode(String name, String parent) {
            if (!soap) {
                return false;
            }
            if ("faultcode".equals(name)) {
                return stack.size() == faultDepth;
            }
            // A Code/Value inside application-specific Detail is not part of the SOAP code hierarchy.
            return "value".equals(name) && ("code".equals(parent) || "subcode".equals(parent))
                    && stack.stream().limit((long) stack.size() - faultDepth).allMatch(Element::codeContainer);
        }

        // SOAP puts each more specific subcode after its parent value. Prefixes are document-local aliases.
        private void faultCode(XMLStreamReader reader, String value) {
            int colon = value.indexOf(':');
            String prefix = colon < 0 ? "" : value.substring(0, colon);
            String namespace = reader.getNamespaceURI(prefix);
            code = namespace == null ? value : value.substring(colon + 1);
            codeNamespace = namespace == null || SOAP.contains(namespace) ? "" : namespace;
        }

        private void simpleElement(String name, String parent, String value) {
            if (code.isEmpty() && CODES.contains(name)) {
                code = value;
            } else if ("title".equals(name) && title.isEmpty()) {
                title = value;
            } else if ("problem".equals(parent) && "type".equals(name)) {
                problemType = value;
            } else if ("problem".equals(parent) && "instance".equals(name)) {
                instance = value;
            }
        }

        private Optional<ErrorCause> cause() {
            String type = soap ? codeNamespace : ErrorTypeFields.problemType(problemType, instance, title);
            String label = code.isEmpty() ? title : code;
            if (label.isEmpty() && messages.isEmpty() && !type.isEmpty()) {
                label = "Problem";
            }
            ErrorCause cause = new ErrorCause(new ErrorType(label, !code.isEmpty(), type, ""), messages, "");
            return cause.isEmpty() ? Optional.empty() : Optional.of(cause);
        }
    }
}
