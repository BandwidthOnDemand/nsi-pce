package net.es.nsi.pce.schema;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.es.nsi.pce.jaxb.dds.NotificationListType;
import net.es.nsi.pce.test.DdsFixtures;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.junit.Assert.assertThat;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A notification comes from whoever can reach the PCE, so the parser must not follow a DOCTYPE: an entity
 * would read a file or call a URL, and the content would end up in the log.
 */
public class DdsParserUntrustedXmlTest {
    private static final String SECRET = "SECRET-CONTENT-OF-A-FILE";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void anExternalEntityIsNotRead() throws Exception {
        Path secret = folder.newFile("secret.txt").toPath();
        Files.writeString(secret, SECRET);

        String xml = withEntity("<!DOCTYPE n [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>");

        assertThat(parsedNsa(xml), not(containsString(SECRET)));
    }

    @Test
    public void anInternalEntityIsNotExpanded() throws Exception {
        String xml = withEntity("<!DOCTYPE n [<!ENTITY x \"EXPANDED-ENTITY\">]>");

        assertThat(parsedNsa(xml), not(containsString("EXPANDED-ENTITY")));
    }

    @Test
    public void aNotificationWithoutADoctypeIsParsed() throws Exception {
        NotificationListType parsed = parse(DdsFixtures.notificationXml("subscription-1", DdsFixtures.PROVIDER));

        assertThat(parsed.getNotification().size(), is(1));
        assertThat(parsed.getNotification().get(0).getDocument().getNsa(), is(DdsFixtures.PROVIDER));
    }

    // What the parser makes of the nsa element, or the text of the failure when it refuses the document.
    private static String parsedNsa(String xml) {
        try {
            return String.valueOf(parse(xml).getNotification().get(0).getDocument().getNsa());
        }
        catch (Exception ex) {
            return "refused: " + ex.getClass().getSimpleName();
        }
    }

    private static NotificationListType parse(String xml) throws Exception {
        return DdsParser.getInstance().xml2Notifications(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    // A valid notification whose nsa element is the entity reference &x;, with the DOCTYPE after the declaration.
    private static String withEntity(String doctype) throws Exception {
        String xml = DdsFixtures.notificationXml("subscription-1", "ENTITY-PLACEHOLDER");
        int declarationEnd = xml.indexOf("?>") + 2;
        return xml.substring(0, declarationEnd) + "\n" + doctype
                + xml.substring(declarationEnd).replace("ENTITY-PLACEHOLDER", "&x;");
    }
}
