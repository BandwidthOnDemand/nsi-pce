package net.es.nsi.pce.topology.notification;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.xml.bind.JAXBException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.es.nsi.pce.jaxb.dds.DocumentEventType;
import net.es.nsi.pce.jaxb.dds.FilterCriteriaType;
import net.es.nsi.pce.jaxb.dds.FilterType;
import net.es.nsi.pce.jaxb.dds.SubscriptionRequestType;
import net.es.nsi.pce.jaxb.dds.SubscriptionType;
import net.es.nsi.pce.jersey.RestClient;
import net.es.nsi.pce.schema.DdsParser;
import net.es.nsi.pce.schema.NsiConstants;
import net.es.nsi.pce.util.UrlHelper;
import org.glassfish.jersey.client.ClientProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps one subscription for this PCE at the DDS, so that the DDS notifies the PCE of changed documents.
 *
 * The DDS keeps subscriptions in memory and deletes one after a failed delivery, so the subscription is
 * checked every audit interval and created again when it is gone. A DDS that cannot be reached at startup
 * is no problem either: the next audit subscribes.
 *
 * The subscriber owns the trigger that it hands the notifications to, and stops it at shutdown.
 */
public class DdsSubscriber implements NotificationReceiver {
    private static final int TIMEOUT_MILLIS = 10_000;

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final String ddsURL;
    private final String notificationURL;
    private final String requesterId;
    private final long auditIntervalMillis;
    private final RestClient restClient;
    private final TopologyRefreshTrigger trigger;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactoryBuilder().setNameFormat("dds-subscriber").setDaemon(true).build());

    // The subscription at the DDS, or null while there is none. It always has an address, see subscribe().
    private volatile SubscriptionType subscription = null;

    public DdsSubscriber(String ddsURL, String notificationURL, String requesterId, long auditIntervalMillis,
            RestClient restClient, TopologyRefreshTrigger trigger) {
        this.ddsURL = ddsURL;
        this.notificationURL = notificationURL;
        this.requesterId = requesterId;
        this.auditIntervalMillis = auditIntervalMillis;
        this.restClient = restClient;
        this.trigger = trigger;
    }

    /**
     * Subscribe now, without waiting for the DDS, and check the subscription from then on.
     */
    public void start() {
        executor.scheduleWithFixedDelay(this::runOnce, 0, auditIntervalMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * Delete the subscription, so the DDS does not keep notifying a PCE that is gone, and stop the trigger.
     */
    public void shutdown() {
        // A subscribe that is still busy would set the subscription after it was read.
        executor.shutdownNow();
        try {
            executor.awaitTermination(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        SubscriptionType current = subscription;
        try {
            if (current != null) {
                delete(hrefOf(current));
            }
        }
        catch (RuntimeException ex) {
            log.warn("DDS subscription {}: delete at shutdown failed: {}", current.getId(), ex.getMessage());
        }
        finally {
            trigger.shutdown();
        }
    }

    @Override
    public String getSubscriptionId() {
        SubscriptionType current = subscription;
        return current == null ? null : current.getId();
    }

    @Override
    public void notificationReceived() {
        trigger.trigger();
    }

    // One step of the subscription: subscribe when there is none, check it when there is. Never throws,
    // because a scheduled task that throws is not run again.
    void runOnce() {
        try {
            if (subscription == null) {
                subscribe();
            }
            else {
                audit();
            }
        }
        catch (RuntimeException ex) {
            log.warn("DDS subscription: failed against {}: {}", ddsURL, ex.getMessage());
            log.debug("DDS subscription: failure", ex);
        }
    }

    private void subscribe() {
        // Subscriptions from a previous run would send every notification more than once. When they cannot
        // be listed the DDS is not in a state to subscribe to, so try again at the next audit.
        if (!deleteOldSubscriptions()) {
            return;
        }

        try (Response response = target(ddsURL).path("subscriptions").request(NsiConstants.NSI_DDS_V1_XML)
                .post(Entity.entity(subscriptionRequest(), NsiConstants.NSI_DDS_V1_XML))) {
            if (response.getStatus() != Status.CREATED.getStatusCode()) {
                log.warn("DDS subscription: POST {}/subscriptions answered {}", ddsURL, response.getStatus());
                return;
            }

            SubscriptionType created = DdsParser.getInstance().xml2Subscription(response.readEntity(String.class));
            String address = hrefOf(created);
            if (address == null) {
                log.warn("DDS subscription: the DDS answered a subscription without href and id");
                return;
            }

            subscription = created;
            log.info("DDS subscription: subscribed, callback {}, id {}, href {}", notificationURL, created.getId(), address);
        }
        catch (JAXBException ex) {
            log.warn("DDS subscription: the DDS answered with a subscription that cannot be read: {}", ex.getMessage());
        }
    }

    private String subscriptionRequest() throws JAXBException {
        FilterCriteriaType criteria = new FilterCriteriaType();
        criteria.getEvent().add(DocumentEventType.ALL);
        FilterType filter = new FilterType();
        filter.getInclude().add(criteria);

        SubscriptionRequestType request = new SubscriptionRequestType();
        request.setRequesterId(requesterId);
        request.setCallback(notificationURL);
        request.setFilter(filter);
        return DdsParser.getInstance().subscriptionRequest2Xml(request);
    }

    // The DDS lists subscriptions by requester. Every one of them is from an earlier run of this PCE.
    private boolean deleteOldSubscriptions() {
        try (Response response = target(ddsURL).path("subscriptions").queryParam("requesterId", requesterId)
                .request(NsiConstants.NSI_DDS_V1_XML).get()) {
            if (response.getStatus() == Status.NOT_FOUND.getStatusCode()) {
                return true;
            }

            if (response.getStatus() != Status.OK.getStatusCode()) {
                log.warn("DDS subscription: GET {}/subscriptions?requesterId={} answered {}", ddsURL, requesterId,
                        response.getStatus());
                return false;
            }

            List<SubscriptionType> old = DdsParser.getInstance().xml2Subscriptions(response.readEntity(String.class)).getSubscription();
            if (!old.isEmpty()) {
                log.warn("DDS subscription: deleting {} subscriptions of requesterId {} that exist at the DDS, from an "
                        + "earlier run or from another PCE with the same requesterId", old.size(), requesterId);
            }
            old.stream().map(this::hrefOf).filter(Objects::nonNull).forEach(this::delete);
            return true;
        }
        catch (JAXBException ex) {
            log.warn("DDS subscription: the list of subscriptions cannot be read: {}", ex.getMessage());
            return false;
        }
    }

    private void audit() {
        String address = hrefOf(subscription);
        try (Response response = target(address).request(NsiConstants.NSI_DDS_V1_XML).get()) {
            int status = response.getStatus();
            if (status == Status.OK.getStatusCode() || status == Status.NOT_MODIFIED.getStatusCode()) {
                log.info("DDS subscription: audit of {}: status {}", address, status);
            }
            else if (status == Status.NOT_FOUND.getStatusCode()) {
                log.warn("DDS subscription: audit of {}: status {}, subscribing again", address, status);
                subscription = null;
                subscribe();
            }
            else {
                log.warn("DDS subscription: audit of {}: status {}", address, status);
            }
        }
    }

    private void delete(String address) {
        try (Response response = target(address).request(NsiConstants.NSI_DDS_V1_XML).delete()) {
            log.info("DDS subscription: deleted {}, status {}", address, response.getStatus());
        }
    }

    private WebTarget target(String url) {
        return restClient.get().target(url)
                .property(ClientProperties.CONNECT_TIMEOUT, TIMEOUT_MILLIS)
                .property(ClientProperties.READ_TIMEOUT, TIMEOUT_MILLIS);
    }

    // The address of a subscription: its href, which the DDS can make relative to its own URL, or its id when
    // the DDS leaves the href out. Null when the DDS gave neither.
    private String hrefOf(SubscriptionType subscriptionOfDds) {
        String href = subscriptionOfDds.getHref();
        if (href == null && subscriptionOfDds.getId() != null) {
            href = "subscriptions/" + subscriptionOfDds.getId();
        }
        if (href == null) {
            return null;
        }
        return (UrlHelper.isAbsolute(href) ? target(href) : target(ddsURL).path(href)).getUri().toString();
    }
}
