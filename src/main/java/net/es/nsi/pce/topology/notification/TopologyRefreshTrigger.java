package net.es.nsi.pce.topology.notification;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the topology audit when a notification says that a document changed.
 *
 * A notification waits for the delay, so a burst of notifications gives one run. A notification during a
 * run gives exactly one more run after it. One thread does all the runs, so they never overlap, and the
 * audit that the scheduler starts stays the safety net.
 *
 * The DDS notifies a change once, so a run that fails is tried again after the retry delay, as the
 * scheduler does with an audit that fails. A notification brings a waiting retry forward.
 */
public class TopologyRefreshTrigger {
    private enum State {
        IDLE,
        WAITING,
        RETRY_WAITING,
        RUNNING,
        RUNNING_AGAIN,
        STOPPED
    }

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final Callable<Boolean> audit;
    private final long delayMillis;
    private final long retryMillis;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactoryBuilder().setNameFormat("topology-refresh").setDaemon(true).build());

    private State state = State.IDLE;

    // Numbers the run that is waiting. A run that finds a newer number was replaced and does nothing.
    private long generation = 0;

    /**
     * @param audit the topology audit, which returns whether it succeeded
     * @param delayMillis how long a notification waits for more notifications
     * @param retryMillis how long after a run that failed the next run is
     */
    public TopologyRefreshTrigger(Callable<Boolean> audit, long delayMillis, long retryMillis) {
        this.audit = audit;
        this.delayMillis = delayMillis;
        this.retryMillis = retryMillis;
    }

    /**
     * A notification arrived: ask for a run. Returns at once; the run happens on the trigger's own thread.
     */
    public synchronized void trigger() {
        switch (state) {
            case RUNNING, RUNNING_AGAIN -> {
                state = State.RUNNING_AGAIN;
                log.info("Topology refresh by notification: a run is in progress, one more run follows it");
            }
            case WAITING -> log.debug("Topology refresh by notification: a run is already waiting");
            case IDLE, RETRY_WAITING -> {
                schedule(delayMillis, State.WAITING);
                log.info("Topology refresh by notification: run in {} ms", delayMillis);
            }
            case STOPPED -> { }
        }
    }

    public synchronized void shutdown() {
        state = State.STOPPED;
        executor.shutdownNow();
    }

    private void schedule(long millis, State waiting) {
        long id = ++generation;
        state = waiting;
        executor.schedule(() -> run(id), millis, TimeUnit.MILLISECONDS);
    }

    private void run(long id) {
        synchronized (this) {
            if (id != generation || state == State.STOPPED) {
                return;
            }
            state = State.RUNNING;
        }

        boolean success = false;
        long start = System.nanoTime();
        try {
            success = audit.call();
            log.info("Topology refresh by notification {} in {} ms", success ? "completed" : "failed",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
        catch (OutOfMemoryError ex) {
            log.error("Topology refresh by notification: out of memory, exiting", ex);
            System.exit(-1);
        }
        catch (Exception ex) {
            log.error("Topology refresh by notification: failed to audit topology", ex);
        }
        finally {
            finish(success);
        }
    }

    private synchronized void finish(boolean success) {
        if (state == State.STOPPED) {
            return;
        }

        if (state == State.RUNNING_AGAIN) {
            schedule(delayMillis, State.WAITING);
        }
        else if (success) {
            state = State.IDLE;
        }
        else {
            log.warn("Topology refresh by notification: trying again in {} ms", retryMillis);
            schedule(retryMillis, State.RETRY_WAITING);
        }
    }
}
