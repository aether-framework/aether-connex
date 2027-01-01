package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Frames held back in a clear phase that leads into an encrypted phase count against the phase's
 * offload queue limit, plus one frame: past it the connection is refused with {@code AC4013} instead
 * of holding more.
 */
class HeldFramesLimitTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int QUEUE_LIMIT = 24;

    private static final int FRAMES = 10;

    @Test
    void framesHeldPastTheQueueLimitRefuseTheConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        try {
            ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> (HelloListener) packet -> delivered.add(packet.name()));
            final ByteArrayOutputStream all = new ByteArrayOutputStream();
            for (int i = 0; i < FRAMES; i++) {
                all.writeBytes(framed("packet-" + i));
            }
            final Throwable refusal = catchThrowable(() ->
                    channel.writeInbound(channel.alloc().buffer().writeBytes(all.toByteArray())));
            final Throwable reported = refusal != null ? refusal : catchThrowable(channel::checkException);

            assertThat(reported).isInstanceOf(ProtocolViolationException.class)
                    .extracting(failure -> ((ProtocolViolationException) failure).code())
                    .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
            assertThat(channel.isOpen()).isFalse();
            assertThat(delivered).as("only the packet that started the pause").containsExactly("packet-0");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * An empty frame carries no bytes of its own, and is counted all the same: a pause behind the first
     * packet with many empty frames behind it in the same read ends the connection rather than holding
     * every one of them.
     */
    @Test
    void emptyFramesHeldPastTheQueueLimitRefuseTheConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        try {
            ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> (HelloListener) packet -> delivered.add(packet.name()));
            final ByteBuf read = channel.alloc().buffer();
            read.writeBytes(framed("packet-0"));
            // Length prefixes of zero with nothing behind them: empty frames, many more than the
            // limit has bytes.
            read.writeZero(16 * QUEUE_LIMIT);
            final Throwable refusal = catchThrowable(() -> channel.writeInbound(read));
            final Throwable reported = refusal != null ? refusal : catchThrowable(channel::checkException);

            assertThat(reported).isInstanceOf(ProtocolViolationException.class)
                    .extracting(failure -> ((ProtocolViolationException) failure).code())
                    .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
            assertThat(channel.isOpen()).isFalse();
            assertThat(delivered).as("only the packet that started the pause").containsExactly("packet-0");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withOffloadQueueLimit(QUEUE_LIMIT))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        PacketBuffer.wrapping(body).writeVarInt(HELLO_ID);
        PacketBuffer.wrapping(body).writeString(name);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
        frame.writeBytes(body);
        body.release();
        final byte[] bytes = new byte[frame.readableBytes()];
        frame.readBytes(bytes);
        frame.release();
        return bytes;
    }
}
