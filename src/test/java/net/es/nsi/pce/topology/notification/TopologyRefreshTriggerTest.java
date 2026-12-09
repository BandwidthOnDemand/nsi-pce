package net.es.nsi.pce.topology.notification;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;
import org.junit.After;
import org.junit.Test;

/**
 * The rules of a notification: a burst is one run, a notification during a run is exactly one more run,
 * and runs never overlap.
 */
public class TopologyRefreshTriggerTest {
    private static final long DELAY_MILLIS = 50;
    private static final long WAIT_MILLIS = 5_000;

    private final AtomicInteger runs = new AtomicInteger();
    private TopologyRefreshTrigger subject;

    @After
    public void stop() {
        subject.shutdown();
    }

    @Test
    public void aNotificationGivesOneRunAfterTheDelay() throws Exception {
        subject = create(this::countRun, DELAY_MILLIS);
        long start = System.nanoTime();

        subject.trigger();

        awaitRuns(1);
        assertTrue("the run came before the delay", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= DELAY_MILLIS);
        settle();
        assertThat(runs.get(), is(1));
    }

    @Test
    public void notificationsWithinTheDelayGiveOneRun() throws Exception {
        subject = create(this::countRun, 300);

        for (int i = 0; i < 5; i++) {
            subject.trigger();
        }

        awaitRuns(1);
        settle();
        assertThat(runs.get(), is(1));
    }

    @Test
    public void aNotificationDuringARunGivesExactlyOneMoreRun() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        subject = create(() -> {
            boolean first = runs.incrementAndGet() == 1;
            if (first) {
                started.countDown();
                release.await(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            }
            return true;
        }, DELAY_MILLIS);

        subject.trigger();
        assertTrue("the first run did not start", started.await(WAIT_MILLIS, TimeUnit.MILLISECONDS));
        subject.trigger();
        subject.trigger();
        subject.trigger();
        release.countDown();

        awaitRuns(2);
        settle();
        assertThat(runs.get(), is(2));
    }

    @Test
    public void runsNeverOverlap() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger overlaps = new AtomicInteger();
        subject = create(() -> {
            if (active.incrementAndGet() > 1) {
                overlaps.incrementAndGet();
            }
            Thread.sleep(30);
            active.decrementAndGet();
            runs.incrementAndGet();
            return true;
        }, 10);

        for (int i = 0; i < 30; i++) {
            subject.trigger();
            Thread.sleep(7);
        }

        settleLonger();
        assertTrue("no run happened", runs.get() > 0);
        assertThat(overlaps.get(), is(0));
    }

    @Test
    public void aFailedRunDoesNotStopLaterRuns() throws Exception {
        subject = create(() -> {
            if (runs.incrementAndGet() == 1) {
                throw new IllegalStateException("the DDS is gone");
            }
            return true;
        }, DELAY_MILLIS);

        subject.trigger();
        awaitRuns(1);
        settle();
        subject.trigger();

        awaitRuns(2);
    }

    @Test
    public void nothingRunsAfterShutdown() throws Exception {
        subject = create(this::countRun, DELAY_MILLIS);

        subject.shutdown();
        subject.trigger();

        settle();
        assertThat(runs.get(), is(0));
    }

    @Test
    public void aRunThatFailsIsTriedAgainAfterTheRetryDelay() throws Exception {
        subject = new TopologyRefreshTrigger(() -> runs.incrementAndGet() > 1, DELAY_MILLIS, 200);
        long start = System.nanoTime();

        subject.trigger();

        awaitRuns(2);
        assertTrue("the retry came before the retry delay", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 200);
        settleLonger();
        assertThat(runs.get(), is(2));
    }

    @Test
    public void aRunThatThrowsIsTriedAgainAfterTheRetryDelay() throws Exception {
        subject = new TopologyRefreshTrigger(() -> {
            if (runs.incrementAndGet() == 1) {
                throw new IllegalStateException("the DDS is gone");
            }
            return true;
        }, DELAY_MILLIS, 100);

        subject.trigger();

        awaitRuns(2);
    }

    @Test
    public void aNotificationBringsAWaitingRetryForward() throws Exception {
        subject = new TopologyRefreshTrigger(() -> runs.incrementAndGet() > 1, DELAY_MILLIS, 30_000);
        subject.trigger();
        awaitRuns(1);
        settle();
        long start = System.nanoTime();

        subject.trigger();

        awaitRuns(2);
        assertTrue("the notification waited for the retry", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5_000);
        settle();
        assertThat(runs.get(), is(2));
    }

    @Test
    public void aRetryIsOnlyTriedWhileTheRunsFail() throws Exception {
        subject = new TopologyRefreshTrigger(() -> runs.incrementAndGet() > 2, DELAY_MILLIS, 100);

        subject.trigger();

        awaitRuns(3);
        settleLonger();
        assertThat(runs.get(), is(3));
    }

    // A retry delay that never comes within a test, for the tests that have no use for a retry.
    private static TopologyRefreshTrigger create(Callable<Boolean> audit, long delayMillis) {
        return new TopologyRefreshTrigger(audit, delayMillis, 60_000);
    }

    private boolean countRun() {
        runs.incrementAndGet();
        return true;
    }

    private void awaitRuns(int expected) throws InterruptedException {
        await(() -> runs.get() >= expected);
        assertTrue("expected " + expected + " runs but saw " + runs.get(), runs.get() >= expected);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    // Long enough for a run that should not happen to show up.
    private static void settle() throws InterruptedException {
        Thread.sleep(DELAY_MILLIS * 6);
    }

    private static void settleLonger() throws InterruptedException {
        settle();
        settle();
    }
}
