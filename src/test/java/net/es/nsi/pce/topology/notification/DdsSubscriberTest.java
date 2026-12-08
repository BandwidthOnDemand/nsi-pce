package net.es.nsi.pce.topology.notification;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.xml.datatype.DatatypeFactory;
import net.es.nsi.pce.jaxb.dds.ObjectFactory;
import net.es.nsi.pce.jaxb.dds.SubscriptionListType;
import net.es.nsi.pce.jaxb.dds.SubscriptionRequestType;
import net.es.nsi.pce.jaxb.dds.SubscriptionType;
import net.es.nsi.pce.jersey.RestClient;
import net.es.nsi.pce.schema.DdsParser;
import net.es.nsi.pce.schema.NsiConstants;
import net.es.nsi.pce.test.DdsFixtures;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The subscription of the PCE at a DDS that keeps its subscriptions in memory and forgets them after a
 * failed delivery. The DDS here is a fake that records what the PCE asks.
 */
public class DdsSubscriberTest {
    private static final String REQUESTER = "urn:ogf:network:example.net:2026:nsa:pce";
    private static final String CALLBACK = "http://nsi-pce.nsi.svc.cluster.local:8400/dds/notifications";
    private static final String SUBSCRIPTIONS = "/dds/subscriptions";

    private final ObjectFactory factory = new ObjectFactory();

    // Subscription id to requester id, in the order of the ids so that the requests are in a known order.
    private final Map<String, String> subscriptions = new ConcurrentSkipListMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final AtomicInteger runs = new AtomicInteger();
    private final AtomicReference<String> postAccept = new AtomicReference<>();
    private final AtomicReference<String> postContentType = new AtomicReference<>();
    private final AtomicReference<String> postBody = new AtomicReference<>();
    private volatile int postStatus = 201;
    private volatile int listStatus = 200;
    private volatile int getStatus = 0;
    private volatile boolean relativeHref = false;
    private volatile boolean omitHref = false;

    private HttpServer dds;
    private String ddsURL;
    private RestClient restClient;
    private TopologyRefreshTrigger trigger;
    private DdsSubscriber subject;

    @Before
    public void startDds() throws Exception {
        dds = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        dds.createContext(SUBSCRIPTIONS, this::handle);
        dds.start();
        ddsURL = "http://localhost:" + dds.getAddress().getPort() + "/dds";

        restClient = new RestClient();
        trigger = new TopologyRefreshTrigger(() -> runs.incrementAndGet() > 0, 10, 60_000);
        subject = new DdsSubscriber(ddsURL, CALLBACK, REQUESTER, 1000, restClient, trigger);
    }

    @After
    public void stopDds() {
        trigger.shutdown();
        restClient.close();
        dds.stop(0);
    }

    @Test
    public void subscribesWithTheDdsMediaTypeAndTheCallback() {
        subject.runOnce();

        assertThat(subject.getSubscriptionId(), is("1"));
        // The DDS uses the Accept of the request as the Content-Type of every notification it sends.
        assertThat(postAccept.get(), is(NsiConstants.NSI_DDS_V1_XML));
        assertThat(postContentType.get(), is(NsiConstants.NSI_DDS_V1_XML));
        assertThat(postBody.get(), containsString(REQUESTER));
        assertThat(postBody.get(), containsString(CALLBACK));
        assertThat(postBody.get(), containsString("All"));
    }

    @Test
    public void deletesTheSubscriptionsOfAnEarlierRunBeforeSubscribing() {
        subscriptions.put("old-1", REQUESTER);
        subscriptions.put("old-2", REQUESTER);
        subscriptions.put("other-1", "urn:ogf:network:example.net:2026:nsa:other");

        subject.runOnce();

        assertThat(requests, is(List.of(
                "GET " + SUBSCRIPTIONS + "?requesterId=" + REQUESTER,
                "DELETE " + SUBSCRIPTIONS + "/old-1",
                "DELETE " + SUBSCRIPTIONS + "/old-2",
                "POST " + SUBSCRIPTIONS)));
        assertThat(subscriptions.keySet().stream().sorted().collect(Collectors.toList()), is(List.of("1", "other-1")));
    }

    @Test
    public void anAuditOfASubscriptionThatExistsLeavesItAlone() {
        subject.runOnce();
        requests.clear();

        subject.runOnce();

        assertThat(requests, is(List.of("GET " + SUBSCRIPTIONS + "/1")));
        assertThat(subject.getSubscriptionId(), is("1"));
    }

    @Test
    public void subscribesAgainWhenTheDdsForgotTheSubscription() {
        subject.runOnce();
        subscriptions.clear();
        requests.clear();

        subject.runOnce();

        assertThat(requests, is(List.of(
                "GET " + SUBSCRIPTIONS + "/1",
                "GET " + SUBSCRIPTIONS + "?requesterId=" + REQUESTER,
                "POST " + SUBSCRIPTIONS)));
        assertThat(subject.getSubscriptionId(), is("2"));
    }

    @Test
    public void keepsTheSubscriptionWhenTheAuditFails() {
        subject.runOnce();
        getStatus = 500;
        requests.clear();

        subject.runOnce();

        assertThat(requests, is(List.of("GET " + SUBSCRIPTIONS + "/1")));
        assertThat(subject.getSubscriptionId(), is("1"));
    }

    @Test
    public void triesAgainWhenSubscribingFails() {
        postStatus = 500;
        subject.runOnce();
        assertThat(subject.getSubscriptionId(), nullValue());

        postStatus = 201;
        subject.runOnce();
        assertThat(subject.getSubscriptionId(), notNullValue());
    }

    @Test
    public void doesNotSubscribeWhenTheSubscriptionsCannotBeListed() {
        listStatus = 500;

        subject.runOnce();

        assertThat(requests, is(List.of("GET " + SUBSCRIPTIONS + "?requesterId=" + REQUESTER)));
        assertThat(subject.getSubscriptionId(), nullValue());
    }

    @Test
    public void aDdsWithoutSubscriptionsForTheRequesterAnswering404IsNoProblem() {
        listStatus = 404;

        subject.runOnce();

        assertThat(subject.getSubscriptionId(), is("1"));
    }

    @Test
    public void aRelativeHrefIsResolvedAgainstTheDdsUrl() {
        relativeHref = true;
        subject.runOnce();
        requests.clear();

        subject.runOnce();

        assertThat(requests, is(List.of("GET " + SUBSCRIPTIONS + "/1")));
    }

    // A subscription whose address is not known would be deleted and created again by every audit.
    @Test
    public void aSubscriptionWithoutHrefIsAddressedByItsId() {
        omitHref = true;
        subject.runOnce();
        requests.clear();

        subject.runOnce();

        assertThat(requests, is(List.of("GET " + SUBSCRIPTIONS + "/1")));
        assertThat(subject.getSubscriptionId(), is("1"));
    }

    @Test
    public void deletesTheSubscriptionAtShutdown() {
        subject.runOnce();
        assertThat(subscriptions.size(), is(1));

        subject.shutdown();

        assertThat(subscriptions.isEmpty(), is(true));
    }

    @Test
    public void aDdsThatCannotBeReachedIsNoProblem() throws Exception {
        int closedPort = DdsFixtures.freePort();
        DdsSubscriber unreachable = new DdsSubscriber("http://localhost:" + closedPort + "/dds", CALLBACK, REQUESTER, 1000,
                restClient, trigger);

        unreachable.runOnce();

        assertThat(unreachable.getSubscriptionId(), nullValue());
        // The next audit tries again.
        unreachable.runOnce();
        unreachable.shutdown();
    }

    @Test
    public void aNotificationAsksTheTriggerForARun() throws Exception {
        subject.notificationReceived();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (runs.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue("the notification did not cause a run", runs.get() >= 1);
    }

    @Test
    public void startSubscribesWithoutBlockingTheCaller() throws Exception {
        subject.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (subject.getSubscriptionId() == null && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        subject.shutdown();

        assertTrue("the DDS was not asked anything", !requests.isEmpty());
        assertThat(subscriptions.isEmpty(), is(true));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String id = path.length() > SUBSCRIPTIONS.length() ? path.substring(SUBSCRIPTIONS.length() + 1) : null;
        String query = exchange.getRequestURI().getRawQuery();
        String requester = query == null ? null : URLDecoder.decode(query.replace("requesterId=", ""), StandardCharsets.UTF_8);

        try {
            if ("POST".equals(method) && id == null) {
                post(exchange);
            }
            else if ("GET".equals(method) && id == null) {
                requests.add("GET " + SUBSCRIPTIONS + "?requesterId=" + requester);
                list(exchange, requester);
            }
            else if ("GET".equals(method)) {
                requests.add("GET " + SUBSCRIPTIONS + "/" + id);
                get(exchange, id);
            }
            else if ("DELETE".equals(method)) {
                requests.add("DELETE " + SUBSCRIPTIONS + "/" + id);
                respond(exchange, subscriptions.remove(id) == null ? 404 : 204, "");
            }
            else {
                respond(exchange, 405, "");
            }
        }
        catch (Exception ex) {
            respond(exchange, 500, "");
        }
    }

    private void post(HttpExchange exchange) throws Exception {
        requests.add("POST " + SUBSCRIPTIONS);
        postAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
        postContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        postBody.set(body);

        if (postStatus != 201) {
            respond(exchange, postStatus, "");
            return;
        }

        SubscriptionRequestType request = DdsParser.getInstance().xml2Jaxb(SubscriptionRequestType.class, body);
        String id = Integer.toString(nextId.getAndIncrement());
        subscriptions.put(id, request.getRequesterId());
        respond(exchange, 201, DdsParser.getInstance().jaxb2Xml(factory.createSubscription(subscription(id))));
    }

    private void list(HttpExchange exchange, String requester) throws Exception {
        if (listStatus != 200) {
            respond(exchange, listStatus, "");
            return;
        }

        SubscriptionListType list = new SubscriptionListType();
        subscriptions.entrySet().stream()
                .filter(entry -> entry.getValue().equals(requester))
                .forEach(entry -> list.getSubscription().add(subscription(entry.getKey())));
        respond(exchange, 200, DdsParser.getInstance().jaxb2Xml(factory.createSubscriptions(list)));
    }

    private void get(HttpExchange exchange, String id) throws Exception {
        if (getStatus != 0) {
            respond(exchange, getStatus, "");
        }
        else if (subscriptions.containsKey(id)) {
            respond(exchange, 200, DdsParser.getInstance().jaxb2Xml(factory.createSubscription(subscription(id))));
        }
        else {
            respond(exchange, 404, "");
        }
    }

    private SubscriptionType subscription(String id) {
        try {
            SubscriptionType subscription = new SubscriptionType();
            subscription.setId(id);
            subscription.setHref(omitHref ? null : relativeHref ? "subscriptions/" + id : ddsURL + "/subscriptions/" + id);
            subscription.setRequesterId(subscriptions.get(id));
            subscription.setCallback(CALLBACK);
            subscription.setVersion(DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-12-08T19:02:03Z"));
            return subscription;
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", NsiConstants.NSI_DDS_V1_XML);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
