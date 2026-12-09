package net.es.nsi.pce.test;

import java.io.IOException;
import java.net.ServerSocket;
import javax.xml.datatype.DatatypeFactory;
import net.es.nsi.pce.jaxb.dds.DocumentEventType;
import net.es.nsi.pce.jaxb.dds.DocumentType;
import net.es.nsi.pce.jaxb.dds.NotificationListType;
import net.es.nsi.pce.jaxb.dds.NotificationType;
import net.es.nsi.pce.jaxb.dds.ObjectFactory;
import net.es.nsi.pce.schema.DdsParser;
import net.es.nsi.pce.schema.NsiConstants;

/**
 * What the tests of the DDS notifications have in common.
 */
public final class DdsFixtures {
    public static final String PROVIDER = "urn:ogf:network:example.net:2026:nsa:supa";

    private DdsFixtures() {
    }

    /**
     * @return a notification with one document, as the XML that a DDS sends, with the declaration
     */
    public static String notificationXml(String subscriptionId, String nsa) throws Exception {
        DocumentType document = new DocumentType();
        document.setId(PROVIDER);
        document.setNsa(nsa);
        document.setType(NsiConstants.NSI_DOC_TYPE_NSA_V1);
        document.setVersion(DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-12-08T18:43:40Z"));

        NotificationType notification = new NotificationType();
        notification.setEvent(DocumentEventType.UPDATED);
        notification.setDocument(document);

        NotificationListType notifications = new NotificationListType();
        notifications.setId(subscriptionId);
        notifications.setHref("https://dds.example.net/dds/subscriptions/" + subscriptionId);
        notifications.setProviderId(PROVIDER);
        notifications.getNotification().add(notification);

        return DdsParser.getInstance().jaxb2Xml(new ObjectFactory().createNotifications(notifications));
    }

    /**
     * @return a port that nothing listens on
     */
    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
