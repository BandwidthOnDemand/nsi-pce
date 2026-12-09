package net.es.nsi.pce.topology.dao;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * The audit interval is in seconds. A missing or not positive value gives 30 minutes.
 */
@RunWith(Parameterized.class)
public class TopologyConfigurationAuditIntervalTest {
    @Parameters(name = "auditInterval {0} gives {1} seconds")
    public static Collection<Object[]> cases() {
        return Arrays.asList(new Object[][] {
            { null, 1800L },
            { "0", 1800L },
            { "-5", 1800L },
            { "300", 300L },
        });
    }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Parameter(0)
    public String auditInterval;

    @Parameter(1)
    public long expectedSeconds;

    @Test
    public void theAuditIntervalIsInSeconds() throws Exception {
        assertThat(load().getAuditInterval(), is(expectedSeconds));
    }

    private TopologyConfiguration load() throws Exception {
        File file = folder.newFile();
        Files.writeString(file.toPath(), "<top:topology xmlns:top=\"http://schemas.es.net/nsi/2013/08/pce/topology/configuration\">"
                + "<baseURL>http://localhost:8400/topology</baseURL>"
                + "<ddsURL>http://localhost:8401/dds</ddsURL>"
                + (auditInterval == null ? "" : "<auditInterval>" + auditInterval + "</auditInterval>")
                + "</top:topology>");

        TopologyConfiguration configuration = new TopologyConfiguration();
        configuration.setFilename(file.getAbsolutePath());
        configuration.load();
        return configuration;
    }
}
