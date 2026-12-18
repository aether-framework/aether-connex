package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class CryptoInstallerTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final CryptoHandover.Role ROLE = CryptoHandover.Role.ACCEPTOR;

    private static final int WAIT_SECONDS = 120;

    // A real event loop, because an EmbeddedChannel's own answers inEventLoop() with true from every
    // thread and nothing about the loop this class refuses a call from could be shown with one.
    private EventLoopGroup sockets;

    @BeforeEach
    void startTheEventLoop() {
        this.sockets = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheEventLoop() throws InterruptedException {
        this.sockets.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aStagesHandlerIsInstalledAtTheBoundaryItChoseAndAtNoOtherBoundaryItWasAskedAbout() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final List<CryptoHandover> asked = new ArrayList<>();
        final ChannelHandler protector = new ChannelInboundHandlerAdapter();
        final CryptoStage stage = handover -> {
            asked.add(handover);
            return PLAY.equals(handover.entering()) ? protector : null;
        };

        assertThat(CryptoInstaller.handOverBeforeInstalling(channel, protocol(), stage, ROLE))
                .as("the boundary into the initial phase is not the one this stage chose")
                .isFalse();
        assertThat(pipeline.get(PipelineSlots.ENCRYPTION_HANDOVER)).isNull();

        final Connection connection = install(channel);

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, stage, ROLE))
                .as("nor is the boundary into login")
                .isFalse();
        assertThat(pipeline.get(PipelineSlots.ENCRYPTION_HANDOVER)).isNull();
        connection.enterPhase(LOGIN);

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY, stage, ROLE))
                .as("the boundary into play is the one it chose")
                .isTrue();
        assertThat(pipeline.get(PipelineSlots.ENCRYPTION_HANDOVER)).isSameAs(protector);
        connection.enterPhase(PLAY);

        assertThat(asked)
                .as("every boundary the connection took was offered to the stage, in the order it "
                        + "took them, and the one it answered for is the only one anything was "
                        + "installed at")
                .extracting(CryptoHandover::entering)
                .containsExactly(HANDSHAKE, LOGIN, PLAY);
        assertThat(asked)
                .extracting(CryptoHandover::leaving)
                .containsExactly(null, HANDSHAKE, LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aBoundaryTheStageAnswersNothingForLeavesThePipelineExactlyAsItWas() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final Connection connection = install(channel);
        final List<String> before = new ArrayList<>(pipeline.names());

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> null, ROLE))
                .isFalse();

        assertThat(pipeline.names())
                .as("a stage answering with nothing is an ordinary outcome, not an omission, and "
                        + "nothing is added under any name for it")
                .isEqualTo(before);
        channel.finishAndReleaseAll();
    }

    @Test
    void theHandlerLandsAtTheHeadOfThePipelineAheadOfTheFrameDecoder() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final Connection connection = install(channel);

        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> new ChannelInboundHandlerAdapter(), ROLE);

        final List<String> names = pipeline.names();
        assertThat(names.indexOf(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a handler behind the frame decoder protects nothing that decoder reads, and a "
                        + "length prefix read out of ciphertext is a number the peer never wrote")
                .isZero()
                .isLessThan(names.indexOf(PipelineSlots.FRAME_DECODER));
        channel.finishAndReleaseAll();
    }

    @Test
    void aPhaseRequiringEncryptionIsRefusedWhileTheStageHasHandedNothingOverAndEnteredOnceItHas()
            throws Exception {
        final EmbeddedChannel refused = new EmbeddedChannel();
        final Connection unprotected = install(refused, protocolWithAnEncryptedPlayPhase());
        unprotected.enterPhase(LOGIN);
        CryptoInstaller.handOverBeforeEntering(refused, unprotected, PLAY, handover -> null, ROLE);

        assertThatThrownBy(() -> unprotected.enterPhase(PLAY))
                .as("a stage that hands nothing over leaves the gate exactly where it was")
                .isInstanceOf(PhaseBoundaryRefusedException.class)
                .hasMessageContaining("AC3004");
        refused.finishAndReleaseAll();

        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel, protocolWithAnEncryptedPlayPhase());
        connection.enterPhase(LOGIN);
        final SslHandler protector = tlsHandler();

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY,
                handover -> protector, ROLE))
                .isTrue();

        assertThatCode(() -> connection.enterPhase(PLAY))
                .as("the handover happens first and the move follows it, which is the whole of what "
                        + "the gate ahead of that move is asking about")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    @Test
    void aChannelHandedOverBeforeInstallingCarriesAProtocolWhoseInitialPhaseRequiresEncryption()
            throws Exception {
        final EmbeddedChannel refused = new EmbeddedChannel();
        final Protocol protocol = protocolWithAnEncryptedInitialPhase();

        assertThatThrownBy(() -> install(refused, protocol))
                .as("the initial phase is entered by the install itself, so nothing installed "
                        + "afterwards could have opened that gate")
                .isInstanceOf(PhaseBoundaryRefusedException.class)
                .hasMessageContaining("AC3004");
        refused.finishAndReleaseAll();

        final EmbeddedChannel channel = new EmbeddedChannel();
        final SslHandler protector = tlsHandler();

        assertThat(CryptoInstaller.handOverBeforeInstalling(channel, protocol,
                handover -> protector, ROLE))
                .isTrue();
        final Connection connection = install(channel, protocol);

        assertThat(connection.phase()).isEqualTo(PLAY);
        assertThat(channel.pipeline().names().indexOf(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the handler was there before the framework's own three arrived and is still "
                        + "ahead of all of them")
                .isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void theBoundaryHandedToTheStageNamesThePhasesTheConnectionIsBetweenAndThePeerItIsTalkingTo() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final AtomicReference<CryptoHandover> asked = new AtomicReference<>();

        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, handover -> {
            asked.set(handover);
            return null;
        }, ROLE);

        final CryptoHandover handover = asked.get();
        assertThat(handover.leaving()).isEqualTo(HANDSHAKE);
        assertThat(handover.entering()).isEqualTo(LOGIN);
        assertThat(handover.remoteAddress()).isEqualTo(channel.remoteAddress());
        assertThat(handover.role()).isEqualTo(ROLE);
        channel.finishAndReleaseAll();
    }

    @Test
    void aUserHandlerInTheReservedSlotKeepsItsPositionAcrossTheInstall() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final Connection connection = install(channel);
        final ChannelHandler mine = new ChannelInboundHandlerAdapter();
        pipeline.addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, mine);
        final List<String> before = new ArrayList<>(pipeline.names());

        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> new ChannelInboundHandlerAdapter(), ROLE);
        connection.enterPhase(LOGIN);

        assertThat(pipeline.get(PipelineSlots.USER_HANDLER))
                .as("the handover installs ahead of everything and touches nothing already in the "
                        + "pipeline, so the reserved slot still holds the very object put in it")
                .isSameAs(mine);
        final List<String> after = new ArrayList<>(pipeline.names());
        assertThat(after.indexOf(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the handover lands at the head of the pipeline - addFirst, not addLast and not "
                        + "an install skipped entirely, which removing the name before comparing "
                        + "could never tell apart from this")
                .isZero();
        assertThat(after)
                .as("every handler that was already there is still there, in the same relative "
                        + "order, so before survives inside after as an order-preserving "
                        + "subsequence rather than only after the new name has been subtracted out")
                .hasSize(before.size() + 1)
                .containsSubsequence(before.toArray(new String[0]));
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aSecondHandoverAtALaterBoundaryIsRefusedRatherThanLayeringASecondHandler() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final Connection connection = install(channel);
        final List<CryptoHandover> asked = new ArrayList<>();
        final ChannelHandler first = new ChannelInboundHandlerAdapter();
        final CryptoStage stage = handover -> {
            asked.add(handover);
            return asked.size() == 1 ? first : new ChannelInboundHandlerAdapter();
        };
        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, stage, ROLE);
        connection.enterPhase(LOGIN);

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY, stage, ROLE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(PipelineSlots.ENCRYPTION_HANDOVER)
                .hasMessageContaining("handed over once");

        assertThat(pipeline.get(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the handler that was already protecting the channel is the one still there")
                .isSameAs(first);
        assertThat(pipeline.names())
                .filteredOn(PipelineSlots.ENCRYPTION_HANDOVER::equals)
                .hasSize(1);
        assertThat(asked)
                .as("the stage is asked at every boundary, exactly as its own contract requires, and "
                        + "only its second non-null answer is refused - the refusal comes after the "
                        + "stage was asked, not instead of asking it, so the second handler is built "
                        + "and then discarded rather than never built at all")
                .hasSize(2);
        channel.finishAndReleaseAll();
    }

    @Test
    void theSameBoundaryAskedAgainAfterItHandedOverIsRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final CryptoStage stage = handover -> new ChannelInboundHandlerAdapter();
        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, stage, ROLE);

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, stage, ROLE))
                .as("a boundary retried after it handed over is the same channel handed over twice, "
                        + "whether or not the connection has moved in between")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(PipelineSlots.ENCRYPTION_HANDOVER);
        channel.finishAndReleaseAll();
    }

    @Test
    void aChannelHandedOverBeforeInstallingIsRefusedASecondHandoverBeforeInstallingToo() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();
        final CryptoStage stage = handover -> new ChannelInboundHandlerAdapter();
        CryptoInstaller.handOverBeforeInstalling(channel, protocol, stage, ROLE);

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol, stage, ROLE))
                .as("both entry points read the same slot, so which of the two asked first makes no "
                        + "difference to the second")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(PipelineSlots.ENCRYPTION_HANDOVER);
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverBeforeInstallingAskedForAfterInstallItselfIsRefusedWhenTheFrameDecoderIsHoldingBytes() {
        // handOverBeforeInstalling's own javadoc documents this as "not reachable in the order this
        // class documents" - nothing before this call actually forbids asking for a handover after
        // the protocol is already installed, and a frame decoder that arrived first can be holding
        // bytes the peer sent before this handover ran, exactly as it can for handOverBeforeEntering.
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();
        install(channel, protocol);
        channel.writeInbound(Unpooled.buffer().writeByte(0x05).writeByte(0x01).writeByte(0x02));

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol,
                handover -> new ChannelInboundHandlerAdapter(), ROLE))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3006");
        // The violation is also fired into the pipeline, and EmbeddedChannel rethrows what it
        // recorded reaching the tail unhandled from finishAndReleaseAll unless it is consumed first.
        assertThatThrownBy(channel::checkException).isInstanceOf(ProtocolViolationException.class);
        channel.finishAndReleaseAll();
    }

    @Test
    void aBoundaryAskedAgainAfterTheStageAnsweredNothingIsNotASecondHandover() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final ChannelHandler protector = new ChannelInboundHandlerAdapter();
        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, handover -> null, ROLE);

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> protector, ROLE))
                .as("nothing was installed the first time, so nothing is being layered over")
                .isTrue();
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER)).isSameAs(protector);
        channel.finishAndReleaseAll();
    }

    @Test
    void everyBoundaryAfterTheOneAHandoverHappenedAtMayStillAnswerNullWithoutBeingRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> new ChannelInboundHandlerAdapter(), ROLE);
        connection.enterPhase(LOGIN);

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY, handover -> null, ROLE))
                .as("a stage answers null at most boundaries, including every boundary after the one "
                        + "it actually handed over at, and that is ordinary rather than a second "
                        + "handover attempt to be refused before the stage is even asked")
                .isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSecondHandoverIsStillRefusedAfterASelfReplacingHandlerHasVacatedTheReservedSlot() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final ChannelHandler selfRemoving = new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
                ctx.pipeline().remove(this);
                ReferenceCountUtil.release(msg);
            }
        };
        CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, handover -> selfRemoving, ROLE);
        connection.enterPhase(LOGIN);

        // Netty's own SNI-dispatching handler replaces itself once it has read a ClientHello, and its
        // optional-TLS probe removes itself once it has read enough bytes to decide either way - both
        // leave the name this class installed under resolving to nothing, exactly as this does.
        channel.writeInbound(Unpooled.buffer().writeByte(0x16));
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the slot the pipeline names is empty, the way it would be after a real "
                        + "self-replacing handler ran")
                .isNull();

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY,
                handover -> new ChannelInboundHandlerAdapter(), ROLE))
                .as("the channel was handed over once already, and a pipeline scan that trusted the "
                        + "empty slot would wrongly accept this as a first handover and land a second "
                        + "protecting handler ahead of the one the peer's timing already vacated")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("handed over once");
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverTheGateWillNotAcceptLeavesTheConnectionWithAWayForwardOnceTheHandlerBecomesOne()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel, protocolWithAnEncryptedPlayPhase());
        connection.enterPhase(LOGIN);
        // Shaped like Netty's own SNI-dispatching handler at the moment it is installed: not yet an
        // SslHandler, because it has not read the bytes that would make it replace itself with one.
        final ChannelHandler notYetProtecting = new ChannelInboundHandlerAdapter();

        assertThat(CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY,
                handover -> notYetProtecting, ROLE))
                .as("the stage answered with a handler, so a handover happened, whether or not the "
                        + "gate will recognize what was installed as protecting the channel yet")
                .isTrue();

        assertThatThrownBy(() -> connection.enterPhase(PLAY))
                .as("the gate reads the type installed at this moment, and a handler that only "
                        + "becomes an SslHandler later is not one yet")
                .isInstanceOf(PhaseBoundaryRefusedException.class)
                .hasMessageContaining("AC3004");
        assertThat(connection.phase())
                .as("a refusal leaves the connection exactly where it was, per Connection.enterPhase's "
                        + "own documentation, rather than corrupting or closing it")
                .isEqualTo(LOGIN);

        // The handler completes the self-replacement a real SniHandler would make once bytes arrive,
        // under the same name - nothing here is a second handover, and CryptoInstaller is not called
        // again: the way forward is retrying the move this connection already tried.
        final SslHandler nowProtecting = tlsHandler();
        channel.pipeline().replace(PipelineSlots.ENCRYPTION_HANDOVER, PipelineSlots.ENCRYPTION_HANDOVER,
                nowProtecting);

        assertThatCode(() -> connection.enterPhase(PLAY))
                .as("the connection was never wedged: the same move, retried without a second "
                        + "handover, succeeds once the handler the first handover installed has "
                        + "become one the gate recognizes")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    @Test
    void aChannelAndAConnectionThatDoNotShareAPeerAreRefused() {
        // Two plain EmbeddedChannel instances would not do here: they share one static remote
        // address, so no two of them could ever be told apart by it. A real connected channel gives
        // a genuinely different peer address to compare against.
        final EmbeddedChannel first = new EmbeddedChannel();
        final Connection connectionOfFirst = install(first);
        final Channel second = registeredAndConnected();

        final Throwable refusal = second.eventLoop().submit(() -> catchThrowable(() ->
                        CryptoInstaller.handOverBeforeEntering(second, connectionOfFirst, LOGIN,
                                handover -> new ChannelInboundHandlerAdapter(), ROLE)))
                .syncUninterruptibly().getNow();

        assertThat(refusal)
                .as("the pipeline about to be edited belongs to a different conversation than the one "
                        + "the phase and peer address were read from")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("do not speak to the same peer");
        assertThat(second.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the wrong channel was never touched")
                .isNull();
        first.finishAndReleaseAll();
        second.close().awaitUninterruptibly(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aHandoverBeforeEnteringAskedForFromAnotherThreadIsRefusedBeforeItTouchesThePipeline() {
        final Channel channel = registeredAndConnected();
        final Protocol protocol = protocol();
        final Connection connection = channel.eventLoop().submit(() ->
                        ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                                .install(channel, (phase, installed) -> new Recorder()))
                .syncUninterruptibly().getNow();
        final List<CryptoHandover> asked = new ArrayList<>();

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, handover -> {
            asked.add(handover);
            return new ChannelInboundHandlerAdapter();
        }, ROLE))
                .as("the class javadoc claims the off-loop refusal for both entry points, and this is "
                        + "the one handOverBeforeInstalling's own test does not exercise")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("on its own event loop");
        assertThat(asked).isEmpty();
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER)).isNull();
        channel.close().awaitUninterruptibly(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aHandoverAskedForFromAnotherThreadIsRefusedBeforeItTouchesThePipeline() {
        final Channel channel = registered();
        final List<CryptoHandover> asked = new ArrayList<>();

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol(), handover -> {
            asked.add(handover);
            return new ChannelInboundHandlerAdapter();
        }, ROLE))
                .as("two calls cannot race for one connection, because a pipeline is edited on the "
                        + "channel's own loop and that loop runs whatever reaches it one at a time")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("on its own event loop");
        assertThat(asked).isEmpty();
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER)).isNull();
    }

    @Test
    void aHandoverOnAChannelThatIsRegisteredWithNoEventLoopIsRefused() {
        final Channel channel = registered();
        channel.deregister().syncUninterruptibly();

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol(),
                handover -> new ChannelInboundHandlerAdapter(), ROLE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("registered with none");
        channel.close().awaitUninterruptibly(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aHandoverBeforeInstallingIsRefusedOnAChannelWithNoPeerAddressYet() {
        final Channel channel = registered();

        final Throwable refusal = channel.eventLoop().submit(() -> {
            return catchThrowable(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol(),
                    handover -> new ChannelInboundHandlerAdapter(), ROLE));
        }).syncUninterruptibly().getNow();

        assertThat(refusal)
                .as("a handover names the peer it is answered for, and a channel that has not "
                        + "connected yet has no peer to name")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no address for one yet");
    }

    @Test
    void aStageThatRefusesTheBoundaryByThrowingHasItsRefusalPropagatedAndInstallsNothing() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN,
                handover -> {
                    throw new IllegalArgumentException("this transport carries no name to check");
                }, ROLE))
                .as("a stage may refuse a boundary it cannot answer at all rather than guess, and "
                        + "that refusal is the caller's to see")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("this transport carries no name to check");
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER)).isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void everyArgumentOfTheHandoverBeforeInstallingIsRequired() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();
        final CryptoStage stage = handover -> null;

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(null, protocol, stage, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("channel");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, null, stage, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("protocol");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol, null, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("stage");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeInstalling(channel, protocol, stage, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("role");
        channel.finishAndReleaseAll();
    }

    @Test
    void everyArgumentOfTheHandoverBeforeEnteringIsRequired() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final CryptoStage stage = handover -> null;

        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(null, connection, LOGIN, stage, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("channel");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, null, LOGIN, stage, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("connection");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, null, stage, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("entering");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, null, ROLE))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("stage");
        assertThatThrownBy(() -> CryptoInstaller.handOverBeforeEntering(channel, connection, LOGIN, stage, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("role");
        channel.finishAndReleaseAll();
    }

    // Registered with a real event loop and never connected: enough of a channel to hold a pipeline
    // and to have a loop the calling thread is not.
    private Channel registered() {
        final Channel channel = new NioSocketChannel();
        this.sockets.register(channel).syncUninterruptibly();
        return channel;
    }

    // A real loopback TCP connection, needed wherever a peer address has to be genuine: install()
    // itself, like handOverBeforeInstalling, refuses a channel with none.
    private Channel registeredAndConnected() {
        final ServerBootstrap acceptor = new ServerBootstrap()
                .group(this.sockets)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInboundHandlerAdapter());
        final Channel server = acceptor.bind(0).syncUninterruptibly().channel();
        final Bootstrap connector = new Bootstrap()
                .group(this.sockets)
                .channel(NioSocketChannel.class)
                .handler(new ChannelInboundHandlerAdapter());
        final Channel client = connector.connect(server.localAddress()).syncUninterruptibly().channel();
        server.close().syncUninterruptibly();
        return client;
    }

    private static Connection install(final @NotNull EmbeddedChannel channel) {
        return install(channel, protocol());
    }

    private static Connection install(final @NotNull EmbeddedChannel channel,
                                      final @NotNull Protocol protocol) {
        return ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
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
        return registry(SecurityLevel.PLAINTEXT).build();
    }

    private static Protocol protocolWithAnEncryptedPlayPhase() {
        return registry(SecurityLevel.ENCRYPTED).build();
    }

    private static Protocol protocolWithAnEncryptedInitialPhase() {
        return new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static PacketRegistry registry(final @NotNull SecurityLevel play) {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(play))
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec());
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
