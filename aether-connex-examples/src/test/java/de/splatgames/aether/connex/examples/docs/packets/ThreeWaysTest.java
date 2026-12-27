package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator;
import de.splatgames.aether.connex.examples.docs.packets.annotated.SensorReportCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ThreeWaysTest {

    @Test
    void allThreeFormsReadAndWriteTheSameBytes(@TempDir final Path work) throws Exception {
        assertThat(roundTrip(de.splatgames.aether.connex.examples.docs.packets.hand.SensorReport.class,
                de.splatgames.aether.connex.examples.docs.packets.hand.SensorListener.class,
                de.splatgames.aether.connex.examples.docs.packets.hand.SensorReport.CODEC,
                new de.splatgames.aether.connex.examples.docs.packets.hand.SensorReport(300, -125, "roof")))
                .isEqualTo(Samples.bytesIn("three-ways.txt"));
        assertThat(roundTrip(de.splatgames.aether.connex.examples.docs.packets.annotated.SensorReport.class,
                de.splatgames.aether.connex.examples.docs.packets.annotated.SensorListener.class,
                SensorReportCodec.codec(),
                new de.splatgames.aether.connex.examples.docs.packets.annotated.SensorReport(300, -125, "roof")))
                .isEqualTo(Samples.bytesIn("three-ways.txt"));
        assertThat(roundTrip(de.splatgames.aether.connex.examples.docs.packets.schema.SensorReport.class,
                de.splatgames.aether.connex.examples.docs.packets.schema.SensorListener.class,
                codecOfTheSchema(work),
                new de.splatgames.aether.connex.examples.docs.packets.schema.SensorReport(300, -125, "roof")))
                .isEqualTo(Samples.bytesIn("three-ways.txt"));
    }

    private static <L extends PacketListener, P extends Packet<L>> String roundTrip(
            final Class<P> type, final Class<L> listener, final Codec<P> codec, final P packet) {
        final Protocol protocol = Samples.protocol(5, type, listener, codec);
        final List<String> events = new ArrayList<>();
        final L recording = listener.cast(Proxy.newProxyInstance(listener.getClassLoader(),
                new Class<?>[]{listener}, (proxy, method, arguments) -> {
                    if (method.getName().equals("onReport")) {
                        events.add(arguments[0].toString());
                    }
                    return null;
                }));
        try (Samples.End station = Samples.initiator(protocol, 1024);
             Samples.End collector = Samples.acceptor(protocol, 1024, recording, events)) {
            final String frame = station.sent(packet);
            assertThat(collector.read(frame)).isEqualTo(packet.toString());
            return frame;
        }
    }

    @SuppressWarnings("unchecked")
    private static Codec<de.splatgames.aether.connex.examples.docs.packets.schema.SensorReport> codecOfTheSchema(
            final Path work) throws Exception {
        final Parser.Result result;
        try (InputStream in = ThreeWaysTest.class.getResourceAsStream("sensor-report.connex")) {
            result = Parser.parse(in, 100, 200);
        }
        assertThat(result.problems()).isEmpty();
        final SchemaCodeGenerator.GeneratedCodec generated =
                SchemaCodeGenerator.generate(result.schema()).getFirst();
        final Path source = Files.writeString(work.resolve(generated.fileName()), generated.source());
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", work.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString())).isZero();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{work.toUri().toURL()},
                ThreeWaysTest.class.getClassLoader())) {
            return (Codec<de.splatgames.aether.connex.examples.docs.packets.schema.SensorReport>) loader
                    .loadClass(generated.packageName() + "." + generated.typeName()).getMethod("codec").invoke(null);
        }
    }
}
