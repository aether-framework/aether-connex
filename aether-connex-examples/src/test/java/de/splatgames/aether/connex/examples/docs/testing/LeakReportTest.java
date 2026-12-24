package de.splatgames.aether.connex.examples.docs.testing;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ResourceLeakDetector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Runs a handler that forgets to release, and reads what the leak detector of Netty says about it. */
class LeakReportTest {

    private final ResourceLeakDetector.Level before = ResourceLeakDetector.getLevel();

    @AfterEach
    void restoreTheDetector() {
        ByteBufUtil.setLeakListener(null);
        ResourceLeakDetector.setLevel(this.before);
    }

    @Test
    void theReportNamesTheHandlerThatForgotTheBuffer() throws Exception {
        final BlockingQueue<String> reports = new LinkedBlockingQueue<>();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
        ByteBufUtil.setLeakListener((type, records) -> {
            // Another test of the same process can have lost a buffer too.
            if (records.contains("ForgetfulPauseHandler")) {
                reports.add(records);
            }
        });
        loseABuffer();

        String report = null;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (report == null && System.nanoTime() - deadline < 0) {
            System.gc();
            PooledByteBufAllocator.DEFAULT.buffer().release();
            report = reports.poll(50, TimeUnit.MILLISECONDS);
        }
        assertNotNull(report, "no leak was reported");
        try (InputStream expected = LeakReportTest.class.getResourceAsStream("leak-report.txt")) {
            final List<String> firstLines = report.lines().map(String::strip)
                    .filter(line -> !line.isEmpty()).limit(3).toList();
            assertEquals(new String(expected.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::strip).toList(), firstLines);
        }
    }

    private static void loseABuffer() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ForgetfulPauseHandler());
        channel.writeInbound(PooledByteBufAllocator.DEFAULT.buffer().writeInt(42));
        channel.finishAndReleaseAll();
    }
}
