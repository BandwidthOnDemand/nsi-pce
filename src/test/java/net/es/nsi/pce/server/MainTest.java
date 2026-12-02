package net.es.nsi.pce.server;

import static org.junit.Assert.assertEquals;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

public class MainTest {
    private final Logger mainLog = (Logger) LoggerFactory.getLogger(Main.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Thread.UncaughtExceptionHandler previous;

    @Before
    public void attach() {
        previous = Thread.getDefaultUncaughtExceptionHandler();
        appender.start();
        mainLog.addAppender(appender);
    }

    @After
    public void detach() {
        mainLog.detachAppender(appender);
        appender.stop();
        Thread.setDefaultUncaughtExceptionHandler(previous);
    }

    @Test
    public void exceptionEndingAThreadIsLoggedWithItsStackTrace() throws InterruptedException {
        Main.installUncaughtExceptionHandler();

        Thread thread = new Thread(() -> {
            throw new NullPointerException("boom");
        }, "worker-under-test");
        thread.start();
        thread.join();

        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.get(0);
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals("Uncaught exception in thread worker-under-test", event.getFormattedMessage());
        assertEquals("boom", event.getThrowableProxy().getMessage());
    }
}
