package net.es.nsi.pce.topology.provider;

import jakarta.ws.rs.NotFoundException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.es.nsi.pce.jaxb.dds.DocumentListType;
import net.es.nsi.pce.topology.dao.TopologyConfiguration;
import net.es.nsi.pce.topology.model.NsiTopology;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.junit.Assert.assertThat;
import org.junit.Before;
import org.junit.Test;

/**
 * A reader reports a change once. A change that was read but not built, because the other reader failed,
 * has to be built by the next audit, or the topology stays as it was until a document changes again.
 */
public class DdsTopologyProviderTest {
    private ScriptedReader nsa;
    private ScriptedReader topology;
    private DdsTopologyProvider subject;

    @Before
    public void createProvider() {
        TopologyConfiguration configuration = new TopologyConfiguration();
        configuration.setBaseURL("http://localhost:8400/topology");
        configuration.setDdsURL("http://localhost:8401/dds");
        nsa = new ScriptedReader();
        topology = new ScriptedReader();
        subject = new DdsTopologyProvider(configuration, nsa, topology);
    }

    @Test
    public void aChangeIsBuilt() throws Exception {
        NsiTopology before = subject.getTopology();
        nsa.change();
        topology.change();

        assertThat(subject.loadTopology(), is(true));

        assertThat(subject.getTopology(), not(sameInstance(before)));
    }

    @Test
    public void withoutAChangeNothingIsBuilt() throws Exception {
        nsa.change();
        topology.change();
        subject.loadTopology();
        NsiTopology built = subject.getTopology();

        nsa.noChange();
        topology.noChange();
        assertThat(subject.loadTopology(), is(true));

        assertThat(subject.getTopology(), sameInstance(built));
    }

    // The NSA documents changed, and the topology documents did not: after the failed audit the NSA reader has
    // nothing more to report and the topology reader reports nothing either.
    @Test
    public void aChangeThatWasReadWhenTheOtherReaderFailedIsBuiltByTheNextAudit() throws Exception {
        nsa.change();
        topology.change();
        subject.loadTopology();
        NsiTopology built = subject.getTopology();

        nsa.change();
        topology.fail(new NotFoundException("the DDS failed to answer"));
        assertThat(subject.loadTopology(), is(false));
        assertThat(subject.getTopology(), sameInstance(built));

        nsa.noChange();
        topology.noChange();
        assertThat(subject.loadTopology(), is(true));

        assertThat(subject.getTopology(), not(sameInstance(built)));
    }

    @Test
    public void aFirstLoadWhereTheTopologyReaderFailsIsBuiltByTheNextAudit() throws Exception {
        NsiTopology before = subject.getTopology();
        nsa.change();
        topology.fail(new NotFoundException("the DDS failed to answer"));
        assertThat(subject.loadTopology(), is(false));

        nsa.noChange();
        topology.noChange();
        assertThat(subject.loadTopology(), is(true));

        assertThat(subject.getTopology(), not(sameInstance(before)));
    }

    /**
     * Answers what the test scripted for each read: a change, no change (null), or a failure.
     */
    private static class ScriptedReader implements DocumentReader {
        private final Deque<Supplier<Map<String, DdsWrapper>>> answers = new ArrayDeque<>();

        void change() {
            answers.add(HashMap::new);
        }

        void noChange() {
            answers.add(() -> null);
        }

        void fail(RuntimeException failure) {
            answers.add(() -> {
                throw failure;
            });
        }

        @Override
        public Map<String, DdsWrapper> get() {
            return answers.removeFirst().get();
        }

        @Override
        public Map<String, DdsWrapper> getIfModified() {
            return answers.removeFirst().get();
        }

        @Override
        public long getLastModified() {
            return 0;
        }

        @Override
        public DocumentListType getLocalDocuments() {
            return new DocumentListType();
        }

        @Override
        public void setLastModified(long lastModified) {
        }

        @Override
        public void setTarget(String target) {
        }

        @Override
        public void setType(String type) {
        }
    }
}
