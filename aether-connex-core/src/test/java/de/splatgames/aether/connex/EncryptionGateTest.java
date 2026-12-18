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
import de.splatgames.aether.connex.core.internal.EncryptionGate;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptionGateTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId CONFIGURATION = PhaseId.of("configuration");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    // Room for a ClientHello, which the frame encoder carries like any other bytes when a TLS handler
    // sits behind it. How large one is depends on the platform: a JDK that offers a post-quantum key
    // share sends more than one and a half thousand bytes where an older one sent four hundred, and a
    // frame too small for it closes the connection before the gate is ever asked.
    private static final int MAX_FRAME_LENGTH = 65_536;

    private static final int LARGEST_NAME = 64;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    @ParameterizedTest
    @MethodSource("everyRouteIntoTheEncryptedPhase")
    void aPhaseRequiringEncryptionIsRefusedOnAnUnprotectedChannelWhicheverRouteIsTaken(
            final @NotNull PhaseId from) {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        walkTo(connection, from);

        assertThatThrownBy(() -> connection.enterPhase(PLAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AC3004")
                .hasMessageContaining("play")
                .hasMessageContaining("ENCRYPTED");
        assertThat(connection.phase())
                .as("a refusal leaves the connection in the phase it was in, so no packet of the "
                        + "phase being entered is read or written in the clear")
                .isEqualTo(from);
        channel.finishAndReleaseAll();
    }

    @Test
    void theRoutesUnderTestAreEveryTransitionTheProtocolDeclaresIntoTheEncryptedPhase() {
        final Protocol protocol = protocol();
        final List<PhaseId> declared = new ArrayList<>();
        for (final PhaseId phase : protocol.phases()) {
            if (protocol.allowsTransition(phase, PLAY)) {
                declared.add(phase);
            }
        }

        assertThat(declared)
                .as("the parameters above are read off this same protocol, and this is what proves "
                        + "the reading is exhaustive rather than the one route a reader expects; "
                        + "play follows itself here too, and that route is the one no unprotected "
                        + "connection can be standing on to take")
                .containsExactlyInAnyOrder(HANDSHAKE, LOGIN, CONFIGURATION, PLAY);
    }

    @Test
    void aPhaseRequiringNothingOfTheChannelIsEnteredOnTheSameUnprotectedChannel() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        assertThatCode(() -> connection.enterPhase(LOGIN))
                .as("the gate refuses what a phase requires and never a phase change as such")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aPhaseRequiringEncryptionIsEnteredOnceAHandlerProtectsTheChannel() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());

        assertThatCode(() -> connection.enterPhase(PLAY))
                .as("the pipeline is the whole of what the gate reads, so a handler in it is the "
                        + "whole of what opens the gate")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    // The handover itself is tested in aether-connex-crypto, which core may not depend on; the fixture
    // below calls Netty's own addFirst to stand in for one, so this proves addFirst leaves a handler
    // already at PipelineSlots.USER_HANDLER where it was, not that this framework's own handover does.
    @Test
    void insertingAHandlerAheadOfEverythingWithNettysAddFirstLeavesAPreviouslyPlacedUserHandlerInPlace()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final ChannelHandler mine = new ChannelInboundHandlerAdapter();
        final ChannelPipeline pipeline = channel.pipeline();
        pipeline.addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, mine);
        final List<String> before = new ArrayList<>(pipeline.names());

        final String tls = PipelineSlots.userSlot("tls");
        pipeline.addFirst(tls, tlsHandler());
        connection.enterPhase(PLAY);

        assertThat(pipeline.get(PipelineSlots.USER_HANDLER))
                .as("Netty's addFirst inserts ahead of everything and touches nothing already in the "
                        + "pipeline, so the slot still holds the very object that was put in it")
                .isSameAs(mine);
        final List<String> after = new ArrayList<>(pipeline.names());
        after.remove(tls);
        assertThat(after)
                .as("and every other handler is where it was, in the same order, so the reserved "
                        + "slot still sits behind both framing handlers and ahead of dispatch")
                .isEqualTo(before);
        assertThat(connection.phase()).isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    @Test
    void theGateAskedDirectlyRefusesAnUnprotectedPipelineAndPassesAProtectedOne() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();

        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), protocol, PLAY, PipelineSlots.FRAME_DECODER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AC3004");
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());
        assertThatCode(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), protocol, PLAY, PipelineSlots.FRAME_DECODER))
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void theGateRefusesAPhaseTheProtocolDoesNotDeclareRatherThanTreatingItAsRequiringNothing() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), protocol(), PhaseId.of("nowhere"), PipelineSlots.FRAME_DECODER))
                .as("a phase with no declared level is a question about a phase that does not "
                        + "exist, and answering it with PLAINTEXT would make a typo open the gate")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no phase named \"nowhere\"");
        channel.finishAndReleaseAll();
    }

    @Test
    void everyArgumentTheGateTakesIsRejectedWhenItIsNull() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();

        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                null, protocol, PLAY, PipelineSlots.FRAME_DECODER))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("pipeline");
        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), null, PLAY, PipelineSlots.FRAME_DECODER))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("protocol");
        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), protocol, null, PipelineSlots.FRAME_DECODER))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("entering");
        assertThatThrownBy(() -> EncryptionGate.requireAProtectedChannel(
                channel.pipeline(), protocol, PLAY, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("frameDecoderSlot");
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerProtectingTheChannelFromBehindTheFrameDecoderDoesNotOpenTheGate() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        // Installed at the tail, behind the framework's own three handlers - including the frame
        // decoder - so it never sees the bytes the decoder itself reads.
        channel.pipeline().addLast(PipelineSlots.userSlot("tls"), tlsHandler());

        assertThat(channel.isOpen())
                .as("a closed connection ignores a phase change, so the gate would not be asked")
                .isTrue();
        assertThatThrownBy(() -> connection.enterPhase(PLAY))
                .as("an SslHandler behind the frame decoder decrypts nothing the decoder reads, so "
                        + "its mere presence in the pipeline must not open the gate")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AC3004");
        channel.finishAndReleaseAll();
    }

    @Test
    void anInitialPhaseRequiringEncryptionIsRefusedByInstallItselfWithNoTransitionInvolvedAtAll() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocolWithAnEncryptedInitialPhase(), PacketDirection.TO_ACCEPTOR,
                        MAX_FRAME_LENGTH);

        assertThatThrownBy(() -> connex.install(channel, (phase, connection) -> new Recorder()))
                .as("the initial phase is entered by install itself, never through enterPhase, and "
                        + "is the one route into an encrypted phase that a transition-based gate "
                        + "would never see")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AC3004")
                .hasMessageContaining("play");
        assertThat(channel.pipeline().names())
                .as("a refused install leaves the channel exactly as it was found - no framework "
                        + "handler was ever added")
                .doesNotContain(PipelineSlots.FRAME_DECODER, PipelineSlots.FRAME_ENCODER,
                        PipelineSlots.PACKET_DISPATCHER);
        channel.finishAndReleaseAll();
    }

    @Test
    void anInitialPhaseRequiringEncryptionInstallsCleanlyOnceAHandlerProtectsTheChannelFirst()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocolWithAnEncryptedInitialPhase(), PacketDirection.TO_ACCEPTOR,
                        MAX_FRAME_LENGTH);

        final Connection connection = connex.install(channel, (phase, established) -> new Recorder());

        assertThat(connection.phase()).isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    private static List<PhaseId> everyRouteIntoTheEncryptedPhase() {
        final Protocol protocol = protocol();
        final List<PhaseId> routes = new ArrayList<>();
        for (final PhaseId phase : protocol.phases()) {
            // A route out of the encrypted phase and back into it cannot be taken by a connection
            // that is not already in it, and one already in it has been through the gate.
            if (!phase.equals(PLAY) && protocol.allowsTransition(phase, PLAY)) {
                routes.add(phase);
            }
        }
        return routes;
    }

    private static void walkTo(final @NotNull Connection connection, final @NotNull PhaseId phase) {
        if (!phase.equals(HANDSHAKE)) {
            connection.enterPhase(phase);
        }
        assertThat(connection.phase())
                .as("the walk has to reach the phase the route starts from, or the refusal below "
                        + "would be about a route this test never took")
                .isEqualTo(phase);
    }

    private static Connection install(final @NotNull EmbeddedChannel channel) {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> new Recorder());
    }

    // A client engine from the platform's own default context: this framework installs an audited
    // implementation and never writes one, and what the gate reads is that a handler of this type is
    // in the pipeline rather than anything about the handshake it is running.
    private static SslHandler tlsHandler() throws Exception {
        final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
        engine.setUseClientMode(true);
        return new SslHandler(engine);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(LOGIN)
                .declarePhase(CONFIGURATION)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, LOGIN)
                .declareTransition(HANDSHAKE, CONFIGURATION)
                .declareTransition(HANDSHAKE, PLAY)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(CONFIGURATION, PLAY)
                .declareTransition(PLAY, PLAY)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .build();
    }

    // The one route into an encrypted phase that never passes through PhaseSwitch.enterPhase at
    // all: a connection is already in its initial phase the moment install returns one, with no
    // transition and no packet that caused the move.
    private static Protocol protocolWithAnEncryptedInitialPhase() {
        return new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    record Hello(String name) implements Packet<HelloListener> {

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
        public void onHello(final Hello packet) {
        }
    }
}
