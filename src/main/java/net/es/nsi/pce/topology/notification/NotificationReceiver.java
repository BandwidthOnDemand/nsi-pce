package net.es.nsi.pce.topology.notification;

/**
 * What the notification resource needs from the PCE side of a DDS subscription.
 */
public interface NotificationReceiver {
    /**
     * @return the id of the subscription at the DDS, or null while there is none
     */
    String getSubscriptionId();

    /**
     * A notification arrived: read the topology again.
     */
    void notificationReceived();
}
