package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.OptionalSslHandler;
import io.netty.handler.ssl.SniHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;

import static org.assertj.core.api.Assertions.assertThat;

// The prologue record covers what a connection exchanged in the clear before its handover. A
// connection protected from its first byte has no such part, and no handover will ever close a
// record started for it, so it must not record at all.
class PrologueDigestTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int SHA_256_LENGTH = 32;

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3})
    void aConnectionProtectedFromItsFirstByteHasAnEmptyDigestHoweverManyPacketsItSent(final int packets)
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());
            final Connection connection = install(channel, encryptedFromTheStart());

            for (int sent = 0; sent < packets; sent++) {
                connection.send(new Hello("ada"));
            }
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("nothing of this connection travelled in the clear, so there is no prologue to "
                            + "describe, and %d packet(s) sent over TLS do not make one", packets)
                    .isEmpty();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aHandlerThatChoosesTheTlsContextByNameAlsoProtectsTheConnectionFromItsFirstByte() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final SslContext context = SslContextBuilder.forClient().build();
            channel.pipeline().addFirst(PipelineSlots.userSlot("sni"), new SniHandler(name -> context));
            final Connection connection = install(channel, encryptedLater());

            connection.send(new Hello("ada"));
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("a SniHandler refuses anything that is not a TLS record, the same as an SslHandler")
                    .isEmpty();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aConnectionThatStartsInTheClearRecordsWhatItSentBeforeTheHandover() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final Connection connection = install(channel, encryptedLater());

            connection.send(new Hello("ada"));
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("the control: a connection with a plaintext part still records it")
                    .hasSize(SHA_256_LENGTH);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aHandlerThatLetsAPeerGoOnInTheClearDoesNotCountAsProtection() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final SslContext context = SslContextBuilder.forClient().build();
            channel.pipeline().addFirst(PipelineSlots.userSlot("optional"), new OptionalSslHandler(context));
            final Connection connection = install(channel, encryptedLater());

            connection.send(new Hello("ada"));
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("an OptionalSslHandler hands plaintext on when the peer starts no TLS, so the "
                            + "connection may still have a plaintext part")
                    .hasSize(SHA_256_LENGTH);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void readingTheDigestClosesTheRecord() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final Connection connection = install(channel, encryptedLater());
            connection.send(new Hello("ada"));
            channel.runPendingTasks();

            final byte[] first = ConnexChannel.prologueDigest(connection);
            connection.send(new Hello("grace"));
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("the first read closes the record, so a packet sent after it is not part of it")
                    .isEqualTo(first);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static @NotNull Connection install(final @NotNull EmbeddedChannel channel,
                                               final @NotNull Protocol protocol) {
        return ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> new Recorder());
    }

    // A client engine from the platform's own default context: what the install reads is that a
    // handler of this type sits ahead of the framing, not anything about the handshake it runs.
    private static @NotNull ChannelHandler tlsHandler() throws Exception {
        final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
        engine.setUseClientMode(true);
        return new SslHandler(engine);
    }

    private static @NotNull Protocol encryptedFromTheStart() {
        return new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(PLAY, PacketDirection.TO_INITIATOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private static @NotNull Protocol encryptedLater() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(@NotNull Hello packet);
    }

    record Hello(@NotNull String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    static final class HelloCodec implements Codec<Hello> {

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            buffer.writeString(value.name());
        }
    }

    static final class Recorder implements HelloListener {

        @Override
        public void onHello(final @NotNull Hello packet) {
        }
    }
}
