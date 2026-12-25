package de.splatgames.aether.connex.examples.docs.diagnose;

import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.BasicMDCAdapter;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A log for the samples: prints level, logger and message without a time, and traces only what LogMain names. */
public final class PlainLogProvider implements SLF4JServiceProvider {

    private final Map<String, PlainLogger> loggers = new ConcurrentHashMap<>();
    private final IMarkerFactory markers = new BasicMarkerFactory();
    private final MDCAdapter context = new BasicMDCAdapter();

    @Override
    public ILoggerFactory getLoggerFactory() {
        return name -> this.loggers.computeIfAbsent(name, PlainLogger::new);
    }

    @Override
    public IMarkerFactory getMarkerFactory() {
        return this.markers;
    }

    @Override
    public MDCAdapter getMDCAdapter() {
        return this.context;
    }

    @Override
    public String getRequestedApiVersion() {
        return "2.0.99";
    }

    @Override
    public void initialize() {
        // Nothing to load: the loggers are created when somebody asks for them.
    }

    private static final class PlainLogger extends LegacyAbstractLogger {

        private static final long serialVersionUID = 1L;

        private PlainLogger(final String name) {
            this.name = name;
        }

        @Override
        public boolean isTraceEnabled() {
            return LogMain.TRACED.contains(this.name);
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        protected void handleNormalizedLoggingCall(final Level level, final Marker marker, final String message,
                                                   final Object[] arguments, final Throwable failure) {
            final String text = MessageFormatter.basicArrayFormat(message, arguments);
            System.out.println(level + " " + this.name + " - " + text + (failure == null ? "" : " " + failure));
        }
    }
}
