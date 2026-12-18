package de.splatgames.aether.connex.core.internal.logging;

import org.jetbrains.annotations.NotNull;
import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

final class RecordingLoggerFactory implements ILoggerFactory {

    private final ConcurrentMap<String, Logger> loggers = new ConcurrentHashMap<>();

    @Override
    public @NotNull Logger getLogger(final @NotNull String name) {
        return this.loggers.computeIfAbsent(name, RecordingLogger::new);
    }
}
