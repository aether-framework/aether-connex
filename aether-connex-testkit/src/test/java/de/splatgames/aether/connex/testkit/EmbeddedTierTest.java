package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmbeddedTierTest extends EmbeddedProtocolTest {

    @Test
    void anInstallOffTheLoopIsRefusedOnARealEventLoopAndAcceptedOnAnEmbeddedOne() throws Exception {
        final EmbeddedChannel embedded = new EmbeddedChannel();
        final EventLoopGroup loops = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        final LocalChannel real = new LocalChannel();
        try {
            loops.register(real).sync();
            final ConnexChannel connex = ConnexChannel.forProtocol(GreetingConversation.protocol(),
                    PacketDirection.TO_ACCEPTOR, GreetingConversation.MAX_FRAME_LENGTH);
            final AtomicBoolean answeredYesFromAnotherThread = new AtomicBoolean();
            final AtomicReference<Connection> installedFromAnotherThread = new AtomicReference<>();
            final AtomicReference<Throwable> refusedTheOtherThread = new AtomicReference<>();

            final Thread elsewhere = Thread.ofPlatform().start(() -> {
                answeredYesFromAnotherThread.set(embedded.eventLoop().inEventLoop());
                try {
                    installedFromAnotherThread.set(connex.install(embedded,
                            (phase, connection) -> new GreetingConversation.Answering(connection)));
                } catch (final Throwable refused) {
                    refusedTheOtherThread.set(refused);
                }
            });
            elsewhere.join();

            assertThat(answeredYesFromAnotherThread)
                    .as("an embedded event loop answers every thread that it is the event loop")
                    .isTrue();
            assertThat(refusedTheOtherThread.get()).isNull();
            assertThat(installedFromAnotherThread.get())
                    .as("so the refusal ConnexChannel makes off its own loop cannot fire here")
                    .isNotNull();
            assertThatThrownBy(() -> connex.install(real,
                    (phase, connection) -> new GreetingConversation.Answering(connection)))
                    .as("the same call on a channel with a real event loop is refused")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("on its own event loop");
        } finally {
            embedded.finishAndReleaseAll();
            real.close().sync();
            loops.shutdownGracefully(0L, 0L, TimeUnit.MILLISECONDS).await(10L, TimeUnit.SECONDS);
        }
    }

    @Test
    void theRefusalThisTierCannotExerciseIsNamedInTheDocumentationOfTheClassAUserExtends() throws Exception {
        final String source = Files.readString(ownSource());
        final String classDocumentation = source.substring(0, source.indexOf("public abstract class"));
        // Collapses javadoc's leading " * " and every line break into single spaces, so the sentence
        // below - wrapped over several source lines - reads as the one sentence it actually is.
        final String prose = classDocumentation.replaceAll("(?m)^\\s*\\*\\s?", " ").replaceAll("\\s+", " ");

        assertThat(prose)
                .as("a user reaching for this tier reads the actual sentence explaining why the off-loop "
                        + "refusal is not testable here, not just words that could appear anywhere else "
                        + "in this class's documentation")
                .contains("A test that means to exercise it is testing nothing here and belongs at "
                        + "{@link LocalProtocolTest}, whose ends run on real event loop threads the test "
                        + "thread is not.");
    }

    /**
     * Locates {@code EmbeddedProtocolTest.java} from where this test class was itself loaded from,
     * rather than from the process's working directory - which Surefire happens to set to this
     * module's root, but nothing run from anywhere else (an IDE, a different working directory) is
     * bound to.
     */
    private static @NotNull Path ownSource() throws URISyntaxException {
        final CodeSource codeSource = EmbeddedTierTest.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("this test class must have been loaded from a location on disk").isNotNull();
        // .../aether-connex-testkit/target/test-classes -> .../aether-connex-testkit
        final Path moduleRoot = Path.of(codeSource.getLocation().toURI()).getParent().getParent();
        return moduleRoot.resolve("src/main/java/de/splatgames/aether/connex/testkit/EmbeddedProtocolTest.java");
    }

    @Test
    void awaitUntilReturnsForAConditionThatAlreadyHolds() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> heard.names().size() == 1);
        assertThat(heard.names()).containsExactly("ada");
    }

    @Test
    void awaitUntilRefusesAConditionThatIsStillFalseRatherThanWaitingForAThreadThatDoesNotExist() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        assertThatThrownBy(() -> awaitUntil(() -> false))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("no thread of its own");
    }

    @Test
    void awaitUntilIsRefusedFromInsideADeliveryRatherThanReturningImmediatelyForTheWrongReason() {
        final WaitingListener waiting = new WaitingListener();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                (phase, connection) -> waiting, GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        assertThat(waiting.refused.get())
                .as("a listener runs inside the delivery this tier is still making when it runs, and "
                        + "a wait called from there has no thread of its own to finish it either")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inside a delivery");
    }

    @Test
    void aSecondConnectIsRefusedSoTheConnectionsATestHoldsStayTheOnesItsPacketsTravelOver() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
        final Connection first = acceptorSide();

        assertThatThrownBy(() -> connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already connected");
        assertThat(acceptorSide()).isSameAs(first);
    }

    @Test
    void askingForAConnectionBeforeConnectIsRefusedRatherThanAnsweredWithNothing() {
        assertThatThrownBy(this::acceptorSide)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");
        assertThatThrownBy(this::initiatorSide)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");
    }

    private final class WaitingListener
            implements GreetingConversation.HelloListener, GreetingConversation.GreetingListener {

        private final AtomicReference<Throwable> refused = new AtomicReference<>();

        @Override
        public void onHello(final @NotNull Hello packet) {
            // The initiating end reads no hello.
        }

        @Override
        public void onGreeting(final GreetingConversation.@NotNull Greeting packet) {
            try {
                awaitUntil(() -> true);
            } catch (final Throwable caught) {
                this.refused.set(caught);
            }
        }
    }
}
