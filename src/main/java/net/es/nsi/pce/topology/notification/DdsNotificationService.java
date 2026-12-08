package net.es.nsi.pce.topology.notification;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.xml.bind.JAXBException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;
import net.es.nsi.pce.jaxb.dds.DocumentType;
import net.es.nsi.pce.jaxb.dds.NotificationListType;
import net.es.nsi.pce.jaxb.dds.NotificationType;
import net.es.nsi.pce.schema.DdsParser;
import org.apache.commons.io.input.BoundedInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The callback of the PCE's subscription at the DDS.
 *
 * The DDS deletes a subscription when a notification is not answered with 202 within 60 seconds, so every
 * notification gets 202 whatever it contains. A notification asks for the topology to be read again, which
 * happens on another thread. The body is only logged: it is read with a limit, which a slow sender can
 * stretch to the read timeout of the server (30 seconds), and then parsed and logged on another thread.
 *
 * The body comes from whoever can reach the PCE: it is read with a limit and parsed without DOCTYPE. The
 * gzip encoding that the DDS uses is decoded here, because a Jersey feature for it would also compress the
 * responses of every other resource.
 */
@Path("/dds/notifications")
public class DdsNotificationService {
    private static final Logger log = LoggerFactory.getLogger(DdsNotificationService.class);

    // A notification carries 5 documents at most, compressed. The limits keep a bad sender from filling the memory.
    static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    static final int MAX_DECODED_BYTES = 32 * 1024 * 1024;

    // Notifications that wait to be logged. A notification that finds the queue full is not logged.
    private static final int LOG_QUEUE_SIZE = 4;

    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}");

    private static final ThreadPoolExecutor logExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(LOG_QUEUE_SIZE),
            new ThreadFactoryBuilder().setNameFormat("dds-notification-log").setDaemon(true).build());

    private static volatile NotificationReceiver receiver = null;

    /**
     * Set when the PCE subscribes, and cleared at shutdown. Without a receiver the PCE has no subscription,
     * so a notification gets 404, which makes the DDS delete a subscription that is left from an earlier run.
     *
     * @param newReceiver the receiver, or null
     */
    public static void setReceiver(NotificationReceiver newReceiver) {
        receiver = newReceiver;
    }

    @POST
    public Response notifications(@HeaderParam(HttpHeaders.CONTENT_ENCODING) String contentEncoding, InputStream body) {
        NotificationReceiver current = receiver;
        if (current == null) {
            log.warn("DDS notification received while the PCE has no subscription");
            return Response.status(Status.NOT_FOUND).build();
        }

        current.notificationReceived();
        logLater(current, contentEncoding, body);

        return Response.accepted().build();
    }

    private void logLater(NotificationReceiver current, String contentEncoding, InputStream body) {
        byte[] bytes;
        try {
            bytes = body.readNBytes(MAX_BODY_BYTES + 1);
        }
        catch (IOException ex) {
            log.warn("DDS notification with a body that cannot be read: {}", ex.toString());
            return;
        }

        if (bytes.length > MAX_BODY_BYTES) {
            log.warn("DDS notification with a body larger than {} bytes is not logged", MAX_BODY_BYTES);
            return;
        }

        try {
            logExecutor.execute(() -> logNotification(current, contentEncoding, bytes));
        }
        catch (RejectedExecutionException ex) {
            log.warn("DDS notification not logged: {} notifications are waiting to be logged", LOG_QUEUE_SIZE);
        }
    }

    private static void logNotification(NotificationReceiver current, String contentEncoding, byte[] bytes) {
        NotificationListType notifications;
        try {
            notifications = DdsParser.getInstance().xml2Notifications(decode(bytes, contentEncoding));
        }
        catch (IOException | JAXBException | RuntimeException ex) {
            log.warn("DDS notification with a body that cannot be read ({}): {}", contentEncoding, plain(ex.toString()));
            return;
        }

        if (notifications == null) {
            log.warn("DDS notification without content");
            return;
        }

        if (!Objects.equals(current.getSubscriptionId(), notifications.getId())) {
            log.warn("DDS notification for subscription {}, but the current subscription is {}",
                    plain(notifications.getId()), current.getSubscriptionId());
        }

        log.info("DDS notification: subscription {}, provider {}, {} documents: {}", plain(notifications.getId()),
                plain(notifications.getProviderId()), notifications.getNotification().size(),
                notifications.getNotification().stream().map(DdsNotificationService::describe).collect(Collectors.joining("; ")));
    }

    // The version is the one that the provider, the DDS and the audit of the PCE log as well.
    private static String describe(NotificationType notification) {
        DocumentType document = notification.getDocument();
        if (document == null) {
            return notification.getEvent() + " without document";
        }

        return notification.getEvent() + " " + plain(document.getNsa()) + " " + plain(document.getType()) + " "
                + plain(document.getId()) + " " + (document.getVersion() == null ? null : document.getVersion().toXMLFormat());
    }

    // What the sender wrote ends up in the log, so it cannot start a line of its own.
    private static String plain(String text) {
        return text == null ? null : CONTROL_CHARACTERS.matcher(text).replaceAll("?");
    }

    // The body as it was sent, or decompressed with a limit. A body that is not compressed after all is read as it is.
    private static InputStream decode(byte[] bytes, String contentEncoding) throws IOException {
        if (contentEncoding == null || !contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
            return new ByteArrayInputStream(bytes);
        }

        try {
            return BoundedInputStream.builder()
                    .setInputStream(new GZIPInputStream(new ByteArrayInputStream(bytes)))
                    .setMaxCount(MAX_DECODED_BYTES)
                    .setOnMaxCount((max, count) -> {
                        throw new IOException("decompressed body is larger than " + max + " bytes");
                    })
                    .get();
        }
        catch (ZipException ex) {
            return new ByteArrayInputStream(bytes);
        }
    }
}
