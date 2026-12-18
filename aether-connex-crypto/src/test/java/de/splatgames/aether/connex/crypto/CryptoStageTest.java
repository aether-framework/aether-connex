package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CryptoStageTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId STATUS = PhaseId.of("status");

    private static final PhaseId PLAY = PhaseId.of("play");

    // Unresolved so building this fixture never touches DNS; nothing under test reads anything but
    // the object identity and, in the two tests that ask for one, the host and port it carries.
    private static final SocketAddress PEER = InetSocketAddress.createUnresolved("peer.example", 25565);

    @Test
    void aStageHandsOverAtTheBoundaryItChoosesAndAnswersWithNothingAtEveryOther() {
        final CryptoStage late = handover ->
                handover.entering().equals(PLAY) ? new FirstAlgorithmHandler() : null;

        assertThat(late.handoverAt(boundary(HANDSHAKE, STATUS)))
                .as("a boundary this stage does not hand over at is answered with nothing, which "
                        + "is what most boundaries of most protocols are")
                .isNull();
        assertThat(late.handoverAt(boundary(STATUS, PLAY)))
                .as("the boundary it chose is the one it answers at")
                .isInstanceOf(FirstAlgorithmHandler.class);
    }

    @Test
    void anyPhaseBoundaryCanBeTheOneAStageHandsOverAt() {
        final CryptoStage immediate = handover ->
                HANDSHAKE.equals(handover.leaving()) ? new FirstAlgorithmHandler() : null;
        final CryptoStage late = handover ->
                handover.entering().equals(PLAY) ? new FirstAlgorithmHandler() : null;

        assertThat(immediate.handoverAt(boundary(HANDSHAKE, STATUS)))
                .as("a boundary that is not the connection's very first is expressible")
                .isNotNull();
        assertThat(late.handoverAt(boundary(HANDSHAKE, STATUS)))
                .as("and so is a later one, over the same two phases, without either stage having "
                        + "been told which boundaries exist")
                .isNull();
        assertThat(late.handoverAt(boundary(STATUS, PLAY))).isNotNull();
    }

    @Test
    void handingOverBeforeTheConnectionEntersItsInitialPhaseCanBeExpressed() {
        final CryptoStage fromTheFirstByte = handover ->
                handover.leaving() == null ? new FirstAlgorithmHandler() : null;

        assertThat(fromTheFirstByte.handoverAt(
                new CryptoHandover(null, HANDSHAKE, PEER, CryptoHandover.Role.INITIATOR)))
                .as("a connection is placed into its initial phase without ever leaving one, so TLS "
                        + "from the first byte - the default this project's own configuration "
                        + "chapter names - has to be expressible with no phase to leave, not just "
                        + "with two")
                .isInstanceOf(FirstAlgorithmHandler.class);
        assertThat(fromTheFirstByte.handoverAt(boundary(HANDSHAKE, STATUS)))
                .as("every later boundary does have a phase to leave, and this stage does not "
                        + "answer at any of them")
                .isNull();
    }

    @Test
    void anImplementationCanReachThePeersHostAndPortForEndpointIdentification() {
        final CryptoStage stage = handover -> {
            assertThat(handover.remoteAddress()).isSameAs(PEER);
            final InetSocketAddress peer = (InetSocketAddress) handover.remoteAddress();
            assertThat(peer.getHostString()).isEqualTo("peer.example");
            assertThat(peer.getPort()).isEqualTo(25565);
            return new FirstAlgorithmHandler();
        };

        assertThat(stage.handoverAt(boundary(HANDSHAKE, STATUS)))
                .as("without the peer's host and port, an implementation could never reach the "
                        + "SslContext.newHandler overload that performs endpoint identification at "
                        + "all")
                .isNotNull();
    }

    @Test
    void anImplementationCanTellWhichEndOfTheConnectionItIsAnsweringFor() {
        final CryptoStage stage = handover -> {
            assertThat(handover.role()).isEqualTo(CryptoHandover.Role.INITIATOR);
            return new FirstAlgorithmHandler();
        };

        assertThat(stage.handoverAt(
                new CryptoHandover(HANDSHAKE, STATUS, PEER, CryptoHandover.Role.INITIATOR)))
                .as("endpoint identification is the initiator's job, so an implementation has to be "
                        + "told which end it is before it can decide whether to configure it")
                .isNotNull();
    }

    @Test
    void twoStagesBuiltOnUnrelatedHandlersAreOneTypeToWhateverAsksThem() {
        final List<CryptoStage> stages = List.of(
                handover -> new FirstAlgorithmHandler(),
                handover -> new SecondAlgorithmHandler());

        assertThat(stages)
                .extracting(stage -> stage.handoverAt(boundary(STATUS, PLAY)))
                .as("what comes back is a ChannelHandler and nothing narrower, so a caller can "
                        + "neither read nor branch on which algorithm was chosen")
                .allMatch(ChannelHandler.class::isInstance)
                .extracting(Object::getClass)
                .containsExactly(FirstAlgorithmHandler.class, SecondAlgorithmHandler.class);
    }

    @Test
    void noArgumentAnImplementationIsHandedIsANettyTypeAtAll() {
        final List<Class<?>> parameterTypes = Arrays.stream(CryptoStage.class.getMethods())
                .filter(method -> !method.isSynthetic())
                .map(Method::getParameterTypes)
                .flatMap(Arrays::stream)
                .toList();

        assertThat(parameterTypes)
                .as("a ChannelHandlerContext, a ChannelPipeline or a Channel handed to an "
                        + "implementer is one used from the wrong thread sooner or later, and the "
                        + "way to prevent that is to hand none over; the one argument here is this "
                        + "framework's own vocabulary")
                .containsExactly(CryptoHandover.class);
    }

    @Test
    void theWholeSurfaceIsOneQuestionAboutOneBoundary() {
        final List<Method> published = Arrays.stream(CryptoStage.class.getMethods())
                .filter(method -> !method.isSynthetic())
                .toList();

        assertThat(published)
                .as("one method is what makes a stage writable as a lambda over an audited "
                        + "context, and what keeps the engine from asking it anything else")
                .singleElement()
                .satisfies(method -> {
                    assertThat(method.getName()).isEqualTo("handoverAt");
                    assertThat(method.getParameterTypes()).containsExactly(CryptoHandover.class);
                    assertThat(method.getReturnType()).isEqualTo(ChannelHandler.class);
                });
    }

    private static CryptoHandover boundary(final PhaseId leaving, final PhaseId entering) {
        return new CryptoHandover(leaving, entering, PEER, CryptoHandover.Role.INITIATOR);
    }

    // Two handlers standing in for two audited implementations that agree about nothing a caller
    // could branch on. Neither does anything: what is under test is the shape of the answer, and a
    // handler that transformed bytes would be the cryptography this module does not write.
    private static final class FirstAlgorithmHandler extends ChannelInboundHandlerAdapter {
    }

    private static final class SecondAlgorithmHandler extends ChannelInboundHandlerAdapter {
    }
}
