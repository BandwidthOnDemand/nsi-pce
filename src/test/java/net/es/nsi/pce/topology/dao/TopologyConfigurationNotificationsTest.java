package net.es.nsi.pce.topology.dao;

import java.io.File;
import java.nio.file.Files;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.Assert.assertThat;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Notifications are optional: without a notificationURL the PCE does not subscribe, and a configuration
 * that cannot work leaves notifications off instead of stopping the PCE.
 */
public class TopologyConfigurationNotificationsTest {
    private static final String URL = "http://nsi-pce.nsi.svc.cluster.local:8400/dds/notifications";
    private static final String REQUESTER = "urn:ogf:network:example.net:2026:nsa:pce";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void withoutNotificationElementsNothingChanges() throws Exception {
        TopologyConfiguration configuration = load("");

        assertThat(configuration.getNotificationURL(), nullValue());
        assertThat(configuration.getRequesterId(), nullValue());
        assertThat(configuration.getSubscriptionAuditInterval(), is(300L));
        assertThat(configuration.getNotificationDelay(), is(2L));
        assertThat(configuration.getAuditInterval(), is(3600L));
    }

    @Test
    public void allNotificationElementsAreRead() throws Exception {
        TopologyConfiguration configuration = load(notifications(URL, REQUESTER, "120", "5"));

        assertThat(configuration.getNotificationURL(), is(URL));
        assertThat(configuration.getRequesterId(), is(REQUESTER));
        assertThat(configuration.getSubscriptionAuditInterval(), is(120L));
        assertThat(configuration.getNotificationDelay(), is(5L));
    }

    @Test
    public void aNotificationURLNeedsARequesterId() throws Exception {
        assertThat(load(notifications(URL, null, null, null)).getNotificationURL(), nullValue());
        assertThat(load(notifications(URL, "  ", null, null)).getNotificationURL(), nullValue());
    }

    @Test
    public void aNotificationURLThatTheDdsCannotCallIsNotEnabled() throws Exception {
        assertThat(load(notifications("/dds/notifications", REQUESTER, null, null)).getNotificationURL(), nullValue());
        assertThat(load(notifications("ftp://nsi-pce.example.net/dds/notifications", REQUESTER, null, null)).getNotificationURL(), nullValue());
        assertThat(load(notifications("not a url", REQUESTER, null, null)).getNotificationURL(), nullValue());
    }

    @Test
    public void aBlankNotificationURLIsNoNotificationURL() throws Exception {
        assertThat(load(notifications(" ", REQUESTER, null, null)).getNotificationURL(), nullValue());
    }

    @Test
    public void valuesThatCannotWorkGiveTheDefaults() throws Exception {
        TopologyConfiguration configuration = load(notifications(URL, REQUESTER, "0", "-1"));

        assertThat(configuration.getNotificationURL(), is(URL));
        assertThat(configuration.getSubscriptionAuditInterval(), is(300L));
        assertThat(configuration.getNotificationDelay(), is(2L));
    }

    @Test
    public void aNotificationDelayOfZeroIsAllowed() throws Exception {
        assertThat(load(notifications(URL, REQUESTER, null, "0")).getNotificationDelay(), is(0L));
    }

    private TopologyConfiguration load(String extra) throws Exception {
        File file = folder.newFile();
        Files.writeString(file.toPath(), "<top:topology xmlns:top=\"http://schemas.es.net/nsi/2013/08/pce/topology/configuration\">"
                + "<baseURL>http://localhost:8400/topology</baseURL>"
                + "<ddsURL>http://localhost:8401/dds</ddsURL>"
                + "<auditInterval>3600</auditInterval>"
                + extra
                + "</top:topology>");

        TopologyConfiguration configuration = new TopologyConfiguration();
        configuration.setFilename(file.getAbsolutePath());
        configuration.load();
        return configuration;
    }

    // The elements are optional and have to come in this order.
    private static String notifications(String url, String requesterId, String auditInterval, String delay) {
        return element("notificationURL", url) + element("requesterId", requesterId)
                + element("subscriptionAuditInterval", auditInterval) + element("notificationDelay", delay);
    }

    private static String element(String name, String value) {
        return value == null ? "" : "<" + name + ">" + value + "</" + name + ">";
    }
}
