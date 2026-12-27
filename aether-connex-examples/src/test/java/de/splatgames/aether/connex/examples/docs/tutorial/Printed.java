package de.splatgames.aether.connex.examples.docs.tutorial;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/** Keeps apart what the station prints, on the thread of the test, and what the collector prints on its own. */
public final class Printed implements AutoCloseable {

    private final Thread stationThread = Thread.currentThread();
    private final ByteArrayOutputStream station = new ByteArrayOutputStream();
    private final ByteArrayOutputStream collector = new ByteArrayOutputStream();
    private final PrintStream before = System.out;

    /** Starts to record. */
    public Printed() {
        System.setOut(new PrintStream(new OutputStream() {
            @Override
            public void write(final int b) {
                current().write(b);
            }

            @Override
            public void write(final byte[] bytes, final int offset, final int length) {
                current().write(bytes, offset, length);
            }
        }, true, StandardCharsets.UTF_8));
    }

    private ByteArrayOutputStream current() {
        return Thread.currentThread() == this.stationThread ? this.station : this.collector;
    }

    public String byStation() {
        return text(this.station.toByteArray());
    }

    public String byCollector() {
        return text(this.collector.toByteArray());
    }

    /** Reads an output file that a page shows. */
    public static String file(final String name) throws IOException {
        try (InputStream in = Printed.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("There is no file " + name);
            }
            return text(in.readAllBytes());
        }
    }

    private static String text(final byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Override
    public void close() {
        System.setOut(this.before);
    }
}
