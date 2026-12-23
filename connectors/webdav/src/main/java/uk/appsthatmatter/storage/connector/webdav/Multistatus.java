package uk.appsthatmatter.storage.connector.webdav;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads the {@code DAV:multistatus} bodies of 207 responses. Documents with a DTD are refused, so there are no
 * entities to expand and nothing outside the document is ever read.
 */
final class Multistatus {
    private static final String DAV = "DAV:";
    private static final Pattern STATUS_LINE = Pattern.compile("HTTP/\\S+\\s+(\\d{3})(?:\\s.*)?", Pattern.DOTALL);
    private static final XMLInputFactory XML = factory();

    /**
     * One {@code DAV:response}.
     *
     * @param status     the status of the resource itself, or 200 when only its properties have one
     * @param collection whether it is a folder
     * @param properties the {@code DAV:} properties the server returned with text, by local name
     */
    record Response(String href, int status, boolean collection, Map<String, String> properties) {}

    private Multistatus() {}

    private static XMLInputFactory factory() {
        // The JDK's own parser: a lookup could find another one through the host's context class loader.
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        // With replacement off, the parser would drop undeclared entities from names without an error.
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true);
        factory.setXMLResolver((publicId, systemId, base, namespace) -> {
            throw new XMLStreamException("External entities are not allowed");
        });
        return factory;
    }

    static List<Response> parse(byte[] body) throws StorageException {
        var responses = new ArrayList<Response>();
        try {
            XMLStreamReader xml = XML.createXMLStreamReader(new ByteArrayInputStream(body));
            while (xml.next() != XMLStreamConstants.START_ELEMENT) {
                if (xml.getEventType() == XMLStreamConstants.DTD) throw new XMLStreamException("DTDs are not allowed");
            }
            if (!isDav(xml, "multistatus")) throw new XMLStreamException("Not a multistatus document");
            while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
                if (isDav(xml, "response")) responses.add(response(xml));
                else skip(xml);
            }
            // Reads to the end, so a document that was cut short is an error.
            while (xml.hasNext()) xml.next();
        } catch (XMLStreamException | RuntimeException invalid) {
            // The cause can quote the response, so it is not kept.
            throw new StorageException(Reason.OTHER, "The WebDAV server sent an invalid multi-status response");
        }
        return responses;
    }

    private static Response response(XMLStreamReader xml) throws XMLStreamException {
        String href = null;
        int status = 200;
        var properties = new HashMap<String, String>();
        while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
            if (isDav(xml, "href")) {
                String value = xml.getElementText().strip();
                if (href == null) href = value;
            } else if (isDav(xml, "status")) {
                status = status(xml);
            } else if (isDav(xml, "propstat")) {
                propstat(xml, properties);
            } else {
                skip(xml);
            }
        }
        if (href == null) throw new XMLStreamException("A response has no href");
        return new Response(href, status, properties.remove("resourcetype") != null, properties);
    }

    /** Adds the properties to {@code found} if the server returned them, rather than an error for them. */
    private static void propstat(XMLStreamReader xml, Map<String, String> found) throws XMLStreamException {
        int status = 200;
        var properties = new HashMap<String, String>();
        while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
            if (isDav(xml, "status")) {
                status = status(xml);
            } else if (isDav(xml, "prop")) {
                while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
                    boolean dav = DAV.equals(xml.getNamespaceURI());
                    String name = xml.getLocalName();
                    if (dav && name.equals("resourcetype")) {
                        if (containsCollection(xml)) properties.put(name, "collection");
                    } else {
                        String text = text(xml);
                        if (dav && !text.isEmpty()) properties.put(name, text);
                    }
                }
            } else {
                skip(xml);
            }
        }
        if (status >= 200 && status < 300) found.putAll(properties);
    }

    private static boolean containsCollection(XMLStreamReader xml) throws XMLStreamException {
        boolean collection = false;
        for (int depth = 1; depth > 0; ) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                if (depth == 1 && isDav(xml, "collection")) collection = true;
                depth++;
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        return collection;
    }

    /** The text directly inside the current element, leaving the reader at its end. */
    private static String text(XMLStreamReader xml) throws XMLStreamException {
        var text = new StringBuilder();
        for (int depth = 1; depth > 0; ) {
            switch (xml.next()) {
                case XMLStreamConstants.START_ELEMENT -> depth++;
                case XMLStreamConstants.END_ELEMENT -> depth--;
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (depth == 1) text.append(xml.getText());
                }
                default -> { }
            }
        }
        return text.toString().strip();
    }

    private static void skip(XMLStreamReader xml) throws XMLStreamException { text(xml); }

    private static int status(XMLStreamReader xml) throws XMLStreamException {
        var line = STATUS_LINE.matcher(xml.getElementText().strip());
        if (!line.matches()) throw new XMLStreamException("Invalid status line");
        return Integer.parseInt(line.group(1));
    }

    private static boolean isDav(XMLStreamReader xml, String name) {
        return DAV.equals(xml.getNamespaceURI()) && name.equals(xml.getLocalName());
    }
}
