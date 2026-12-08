package net.es.nsi.pce.topology.dao;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import jakarta.xml.bind.JAXBException;
import net.es.nsi.pce.jaxb.config.TopologyConfigurationType;
import net.es.nsi.pce.management.logs.PceErrors;
import net.es.nsi.pce.management.logs.PceLogger;
import net.es.nsi.pce.schema.TopologyConfigurationParser;
import net.es.nsi.pce.spring.SpringApplicationContext;

/**
 *
 * @author hacksaw
 */
public class TopologyConfiguration {
    private final PceLogger pceLogger = PceLogger.getLogger();

    private String filename = null;

    private long lastModified = 0;

    private String baseURL = null;

    // Document Discovery Service endpoint.
    private String ddsURL = null;

    // Time between topology refreshes.
    private long auditInterval = 30*60*1000;  // Default 30 minute polling time.

    // Time of last audit.
    private long lastAudit = 0;

    // Default serviceType provided by topology.
    private String defaultServiceType = "http://services.ogf.org/nsi/2013/12/descriptions/EVTS.A-GOLE";

    // Where the DDS can send notifications to this PCE; without it the PCE does not subscribe.
    private String notificationURL = null;

    // The identity of this PCE as subscriber of the DDS, unique per PCE.
    private String requesterId = null;

    // Time between checks that the subscription at the DDS still exists, in seconds.
    private long subscriptionAuditInterval = 300;

    // Time a notification waits for more notifications before the topology is read, in seconds.
    private long notificationDelay = 2;

    /**
     * @return the filename
     */
    public String getFilename() {
        return filename;
    }

    /**
     * @return the filename
     */
    public void setFilename(String filename) {
        this.filename = filename;
    }

    public static TopologyConfiguration getInstance() {
        TopologyConfiguration configurationReader = SpringApplicationContext.getBean("topologyConfiguration", TopologyConfiguration.class);
        return configurationReader;
    }

    public synchronized void load() throws IllegalArgumentException, JAXBException, IOException, NullPointerException {
        // Make sure the condifuration file is set.
        if (getFilename() == null || getFilename().isEmpty()) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_FILENAME, "filename", getFilename());
            throw new IllegalArgumentException();
        }

        File file = null;
        try {
            file = new File(getFilename());
        }
        catch (NullPointerException ex) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_FILENAME, "filename", getFilename());
            throw ex;
        }

        long lastMod = file.lastModified();

        // If file was not modified since out last load then return.
        if (lastMod <= lastModified) {
            return;
        }

        TopologyConfigurationType config;

        try {
            config = TopologyConfigurationParser.getInstance().parse(getFilename());
        }
        catch (FileNotFoundException nf) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_FILENAME, "filename", getFilename());
            throw nf;
        }
        catch (JAXBException | IOException jaxb) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_XML, "filename", getFilename());
            throw jaxb;
        }

        if (config.getBaseURL() == null || config.getBaseURL().isEmpty()) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_MISSING_BASE_URL, "baseURL");
            throw new FileNotFoundException(PceErrors.CONFIGURATION_MISSING_BASE_URL.getDescription());
        }

        setBaseURL(config.getBaseURL());

        if (config.getDdsURL() == null || config.getDdsURL().isEmpty()) {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_MISSING_DDS_URL, "ddsURL");
            throw new FileNotFoundException(PceErrors.CONFIGURATION_MISSING_DDS_URL.getDescription());
        }

        setDdsURL(config.getDdsURL());

        if (config.getAuditInterval() > 0) {
            setAuditInterval(config.getAuditInterval());
        }
        else {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_AUDIT_INTERVAL, "auditInterval", Long.toString(config.getAuditInterval()));
        }

        if (config.getDefaultServiceType() != null &&
                !config.getDefaultServiceType().isEmpty()) {
            setDefaultServiceType(config.getDefaultServiceType());
        }
        else {
            pceLogger.errorAudit(PceErrors.CONFIGURATION_MISSING_SERVICETYPE, "defaultServiceType", getDefaultServiceType());
        }

        loadNotifications(config);

        lastModified = lastMod;
    }

    // Notifications are optional. A configuration that cannot work leaves them off and says so.
    private void loadNotifications(TopologyConfigurationType config) {
        setNotificationURL(null);
        setRequesterId(blankToNull(config.getRequesterId()));

        String url = blankToNull(config.getNotificationURL());
        if (url != null) {
            if (!isHttpUrl(url)) {
                pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_NOTIFICATION_URL, "notificationURL", url);
            }
            else if (getRequesterId() == null) {
                pceLogger.errorAudit(PceErrors.CONFIGURATION_MISSING_REQUESTER_ID, "requesterId");
            }
            else {
                setNotificationURL(url);
            }
        }

        Long auditInterval = config.getSubscriptionAuditInterval();
        if (auditInterval != null) {
            if (auditInterval > 0) {
                setSubscriptionAuditInterval(auditInterval);
            }
            else {
                pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_SUBSCRIPTION_AUDIT_INTERVAL, "subscriptionAuditInterval", Long.toString(auditInterval));
            }
        }

        Long delay = config.getNotificationDelay();
        if (delay != null) {
            if (delay >= 0) {
                setNotificationDelay(delay);
            }
            else {
                pceLogger.errorAudit(PceErrors.CONFIGURATION_INVALID_NOTIFICATION_DELAY, "notificationDelay", Long.toString(delay));
            }
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean isHttpUrl(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            return uri.getHost() != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
        }
        catch (URISyntaxException ex) {
            return false;
        }
    }

    /**
     * @return the location
     */
    public String getDdsURL() {
        return ddsURL;
    }

    /**
     * @param location the location to set
     */
    public void setDdsURL(String ddsURL) {
        this.ddsURL = ddsURL;
    }

    /**
     * @return the auditInterval
     */
    public long getAuditInterval() {
        return auditInterval;
    }

    /**
     * @param auditInterval the auditInterval to set
     */
    public void setAuditInterval(long auditInterval) {
        this.auditInterval = auditInterval;
    }

    /**
     * @return the lastAudit
     */
    public long getLastAudit() {
        return lastAudit;
    }

    /**
     * @param lastAudit the lastAudit to set
     */
    public void setLastAudit(long lastAudit) {
        this.lastAudit = lastAudit;
    }

    /**
     * @return the defaultServiceType
     */
    public String getDefaultServiceType() {
        return defaultServiceType;
    }

    /**
     * @param defaultServiceType the defaultServiceType to set
     */
    public void setDefaultServiceType(String defaultServiceType) {
        this.defaultServiceType = defaultServiceType;
    }

    /**
     * @return where the DDS sends notifications to, or null when the PCE does not subscribe
     */
    public String getNotificationURL() {
        return notificationURL;
    }

    public void setNotificationURL(String notificationURL) {
        this.notificationURL = notificationURL;
    }

    /**
     * @return the identity of this PCE as subscriber of the DDS
     */
    public String getRequesterId() {
        return requesterId;
    }

    public void setRequesterId(String requesterId) {
        this.requesterId = requesterId;
    }

    /**
     * @return the time between checks of the subscription, in seconds
     */
    public long getSubscriptionAuditInterval() {
        return subscriptionAuditInterval;
    }

    public void setSubscriptionAuditInterval(long subscriptionAuditInterval) {
        this.subscriptionAuditInterval = subscriptionAuditInterval;
    }

    /**
     * @return the time a notification waits for more notifications, in seconds
     */
    public long getNotificationDelay() {
        return notificationDelay;
    }

    public void setNotificationDelay(long notificationDelay) {
        this.notificationDelay = notificationDelay;
    }

    /**
     * @return the baseURL
     */
    public String getBaseURL() {
        return baseURL;
    }

    /**
     * @param baseURL the baseURL to set
     */
    public void setBaseURL(String baseURL) {
        this.baseURL = baseURL;
    }
}
