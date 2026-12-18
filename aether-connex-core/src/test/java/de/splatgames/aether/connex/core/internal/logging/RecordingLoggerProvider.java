package de.splatgames.aether.connex.core.internal.logging;

import org.jetbrains.annotations.NotNull;
import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.helpers.BasicMDCAdapter;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

// Named by META-INF/services/org.slf4j.spi.SLF4JServiceProvider in this module's test resources,
// which is the whole of the binding: the marker factory and the MDC adapter are slf4j's own, and
// only the logger is this repository's.
public final class RecordingLoggerProvider implements SLF4JServiceProvider {

    // LoggerFactory accepts anything beginning "2.0" and reports the provider as incompatible
    // otherwise, on System.err, before any test has run.
    private static final String REQUESTED_API_VERSION = "2.0.99";

    private final ILoggerFactory loggerFactory = new RecordingLoggerFactory();

    private final IMarkerFactory markerFactory = new BasicMarkerFactory();

    private final MDCAdapter mdcAdapter = new BasicMDCAdapter();

    @Override
    public @NotNull ILoggerFactory getLoggerFactory() {
        return this.loggerFactory;
    }

    @Override
    public @NotNull IMarkerFactory getMarkerFactory() {
        return this.markerFactory;
    }

    @Override
    public @NotNull MDCAdapter getMDCAdapter() {
        return this.mdcAdapter;
    }

    @Override
    public @NotNull String getRequestedApiVersion() {
        return REQUESTED_API_VERSION;
    }

    @Override
    public void initialize() {
        // Nothing to stand up: the logger factory and its two collaborators are already built.
    }
}
