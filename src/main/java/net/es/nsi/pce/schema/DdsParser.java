package net.es.nsi.pce.schema;

import java.io.IOException;
import java.io.InputStream;
import jakarta.xml.bind.JAXBElement;
import jakarta.xml.bind.JAXBException;
import net.es.nsi.pce.jaxb.dds.CollectionType;
import net.es.nsi.pce.jaxb.dds.DocumentListType;
import net.es.nsi.pce.jaxb.dds.DocumentType;
import net.es.nsi.pce.jaxb.dds.NotificationListType;
import net.es.nsi.pce.jaxb.dds.ObjectFactory;
import net.es.nsi.pce.jaxb.dds.SubscriptionListType;
import net.es.nsi.pce.jaxb.dds.SubscriptionRequestType;
import net.es.nsi.pce.jaxb.dds.SubscriptionType;

/**
 * A singleton to load the very expensive NMWG JAXBContext once.
 *
 * @author hacksaw
 */
public class DdsParser extends JaxbParser {
    private static final String PACKAGES = "net.es.nsi.pce.jaxb.dds";
    private static final ObjectFactory factory = new ObjectFactory();

    private DdsParser() {
        super(PACKAGES);
    }

    /**
     * An internal static class that invokes our private constructor on object
     * creation.
     */
    private static class ParserHolder {
        public static final DdsParser INSTANCE = new DdsParser();
    }

    /**
     * Returns an instance of this singleton class.
     *
     * @return An object of the NmwgParser.
     */
    public static DdsParser getInstance() {
            return ParserHolder.INSTANCE;
    }

    public DocumentType readDocument(String filename) throws JAXBException, IOException {
        return this.parseFile(DocumentType.class, filename);
    }

    public void writeDocument(String file, DocumentType document) throws JAXBException, IOException {
        // Parse the specified file.
        JAXBElement<DocumentType> element = factory.createDocument(document);
        this.writeFile(element, file);
    }

    public CollectionType readCollection(String filename) throws JAXBException, IOException {
        return this.parseFile(CollectionType.class, filename);
    }

    public String xmlFormatter(DocumentType document) throws JAXBException {
        return this.jaxb2XmlFormatter(factory.createDocument(document));
    }

    public String xmlFormatter(DocumentListType documents) throws JAXBException {
        return this.jaxb2XmlFormatter(factory.createDocuments(documents));
    }

    public String subscriptionRequest2Xml(SubscriptionRequestType request) throws JAXBException {
        return this.jaxb2Xml(factory.createSubscriptionRequest(request));
    }

    public SubscriptionType xml2Subscription(String xml) throws JAXBException {
        return this.xml2Jaxb(SubscriptionType.class, xml);
    }

    public SubscriptionListType xml2Subscriptions(String xml) throws JAXBException {
        return this.xml2Jaxb(SubscriptionListType.class, xml);
    }

    // A notification is sent by whoever can reach the PCE.
    public NotificationListType xml2Notifications(InputStream xml) throws JAXBException {
        return this.xml2JaxbUntrusted(NotificationListType.class, xml);
    }
}
