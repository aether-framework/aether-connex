package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.diagnostic.Describable;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.lang.reflect.Method;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnexChannelConnectionDescriptionTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 120;

    private static final Set<String> OBJECT_METHOD_NAMES = Arrays.stream(Object.class.getMethods())
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

    private EventLoopGroup locals;

    @BeforeEach
    void startEventLoops() {
        this.locals = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.locals.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aConnectionDescriptionNamesTheCurrentPhaseTheSecurityLevelInForceAndTheDispatchModeItDeclared() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        // The backslashes join the next line onto this one: an entry and a detail are each one
        // line, too long for this file.
        assertThat(ConnexChannel.describe(connection)).isEqualTo("""
                Connection[peer=embedded, phase=login]
                  in phase "login", which declares PhaseAttributes[policy=drop, \
                securityLevel=PLAINTEXT, dispatchMode=ORDERED_OFFLOAD]
                    the security level, PLAINTEXT, is what this phase requires of the channel it \
                speaks over rather than a reading of this one: nothing here observes whether this \
                connection is encrypted
                    the dispatch mode, ORDERED_OFFLOAD, is where this phase declares its packets \
                are handled once they have been decoded""");
        channel.finishAndReleaseAll();
    }

    @Test
    void aDescriptionSaysTheSecurityLevelIsWhatThePhaseRequiresRatherThanAReadingOfTheChannel() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        // An SslHandler that has handshaked with nobody: the gate reads that a handler of this type
        // is in the pipeline, and the description reads what the phase declared. Neither of them
        // reads whether one byte of this connection has actually been encrypted, which is the
        // distinction the line asserted below has to make in its own words.
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());
        connection.enterPhase(PLAY);

        assertThat(ConnexChannel.describe(connection))
                .contains("securityLevel=ENCRYPTED")
                .contains("the security level, ENCRYPTED, is what this phase requires of the "
                        + "channel it speaks over rather than a reading of this one: nothing here "
                        + "observes whether this connection is encrypted");
        channel.finishAndReleaseAll();
    }

    @Test
    void aDescriptionNamesThePhaseTheConnectionMovedIntoRatherThanTheOneItStartedIn() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());
        connection.enterPhase(PLAY);

        assertThat(ConnexChannel.describe(connection).lines().toList())
                .as("what a phase declares is read fresh on every call, so a description of a "
                        + "connection that has moved on describes the phase it moved into")
                .containsExactly(
                        "Connection[peer=embedded, phase=play]",
                        "  in phase \"play\", which declares PhaseAttributes[policy=close, "
                                + "securityLevel=ENCRYPTED, dispatchMode=EVENT_LOOP]",
                        "    the security level, ENCRYPTED, is what this phase requires of the "
                                + "channel it speaks over rather than a reading of this one: "
                                + "nothing here observes whether this connection is encrypted",
                        "    the dispatch mode, EVENT_LOOP, is where this phase declares its "
                                + "packets are handled once they have been decoded");
        channel.finishAndReleaseAll();
    }

    @Test
    void aConnectionDescribesItselfTheWayEverythingDescribableDoes() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        assertThat(ConnexChannel.describe(connection))
                .as("the layout is three levels, two spaces apart, and the description ends with "
                        + "its last line")
                .doesNotContain("\r")
                .doesNotEndWith("\n")
                .containsPattern("(?m)^ {2}\\S")
                .containsPattern("(?m)^ {4}\\S");
        channel.finishAndReleaseAll();
    }

    @Test
    void theFirstLineOfADescriptionIsExactlyWhatTheConnectionsToStringReturns() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        assertThat(ConnexChannel.describe(connection).lines().findFirst())
                .as("one spelling of the summary, so that changing it changes both renderings")
                .contains(connection.toString());
        channel.finishAndReleaseAll();
    }

    @Test
    void aPhaseIsDescribedBySpellingTheProtocolDescriptionUsesForTheSamePhaseRatherThanASecondOne() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Protocol protocol = protocol();
        final Connection connection =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> new Listening());
        final String declared = protocol.attributes(LOGIN).toString();

        assertThat(ConnexChannel.describe(connection))
                .as("the connection and the protocol name what a phase declares with one string "
                        + "rather than with two that agree by hand")
                .contains(declared);
        assertThat(protocol.describe()).contains(declared);
        channel.finishAndReleaseAll();
    }

    @Test
    void aPeerAddressCarryingALineBreakIsPutOnOneLineRatherThanOpeningASecondHeadline() {
        final EmbeddedChannel channel = new ChannelWhosePeerAddressCarriesALineBreak();
        final Connection connection = install(channel);

        final String description = ConnexChannel.describe(connection);
        assertThat(description.lines().toList())
                .as("the peer's address is the one part of this description made outside this "
                        + "process, and a line break in it would put what follows at column zero")
                .hasSize(4);
        assertThat(description.lines().findFirst())
                .contains("Connection[peer=first line second line, phase=login]");
        channel.finishAndReleaseAll();
    }

    @Test
    void aConnectionThisFrameworkDidNotInstallIsDescribedRatherThanRefusedWithAClassCastException() {
        final Connection foreign = new ForeignConnection();

        assertThatCode(() -> ConnexChannel.describe(foreign)).doesNotThrowAnyException();
        assertThat(ConnexChannel.describe(foreign).lines().toList()).containsExactly(
                "Connection[not installed by this framework]",
                "  this connection is a " + ForeignConnection.class.getName() + ", which "
                        + "ConnexChannel did not install, so the phase it is in, the security "
                        + "level that phase declares and its dispatch mode are not known here");
    }

    @Test
    void describingNothingIsRefusedRatherThanAnsweredWithADescriptionOfNothing() {
        assertThatThrownBy(() -> ConnexChannel.describe(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("connection");
    }

    @Test
    void theSecurityLevelIsWhatThePhaseDeclaresRatherThanWhatThePipelineCurrentlyCarries() throws Exception {
        // The gate that separates "declared" from "achieved" a mutation could quietly cross: reading
        // pipeline().get(SslHandler.class) != null instead of the phase's own declaration would agree
        // with the declaration in every other test in this file, because every other test either has
        // no SslHandler while the phase is PLAINTEXT or has one while the phase is ENCRYPTED. This is
        // the one fixture where the two disagree - an SslHandler present while the phase in force
        // still declares PLAINTEXT - so only a description that reads the declaration answers
        // PLAINTEXT here.
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());

        assertThat(ConnexChannel.describe(connection))
                .as("the phase in force, login, still declares PLAINTEXT, and an SslHandler already "
                        + "sitting in the pipeline at a slot of its own must not change that answer")
                .contains("securityLevel=PLAINTEXT")
                .contains("the security level, PLAINTEXT, is what this phase requires of the "
                        + "channel it speaks over rather than a reading of this one: nothing here "
                        + "observes whether this connection is encrypted");
        channel.finishAndReleaseAll();
    }

    @Test
    void theConnectionInstallHandsBackIsDescribableAndBuildsItsDescriptionThroughDescription() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);

        assertThat(connection)
                .as("a description nobody holding only a Connection can reach is not a diagnostic; "
                        + "the handle install(...) hands back has to itself be Describable")
                .isInstanceOf(Describable.class);
        assertThat(((Describable) connection).describe())
                .as("ConnexChannel.describe(Connection) and the connection's own describe() are one "
                        + "route to one text, both built through Describable.Description rather than "
                        + "assembled by hand")
                .isEqualTo(ConnexChannel.describe(connection));
        channel.finishAndReleaseAll();
    }

    @Test
    void aConnectionMovedIntoAPhaseItsOwnProtocolDoesNotDeclareIsDescribedRatherThanThrown() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(channel);
        final PhaseId undeclared = PhaseId.of("undeclared");
        // recordPhase is package-private and documented as checking nothing: it is the seam
        // PhaseSwitch reaches through, and a connection's own copy of its phase can, in principle,
        // name a phase the protocol never declared. Protocol.attributes(PhaseId) would throw
        // IllegalArgumentException for exactly this state, which describe() must not let escape.
        ConnexChannel.recordPhase(connection, undeclared);

        assertThatCode(() -> ConnexChannel.describe(connection))
                .as("a diagnostic does not throw on the path somebody takes when things have already "
                        + "gone wrong")
                .doesNotThrowAnyException();
        assertThat(ConnexChannel.describe(connection).lines().toList()).containsExactly(
                "Connection[peer=embedded, phase=undeclared]",
                "  this connection is in phase \"undeclared\", which this connection's protocol "
                        + "does not declare, so the security level that phase requires and its "
                        + "dispatch mode are not known here");
        channel.finishAndReleaseAll();
    }

    @Test
    void aForeignConnectionThatAlsoImplementsDescribableIsNotDelegatedTo() {
        // If ConnexChannel.describe(Connection) matched instanceof Describable rather than this
        // class's own InstalledConnection, it would call this fixture's describe(), which throws to
        // make exactly that mistake fail loudly rather than silently agreeing with a looser branch.
        final Connection foreign = new ForeignConnectionThatAlsoImplementsDescribable();

        assertThat(ConnexChannel.describe(foreign))
                .as("a connection this framework did not install is answered with what is actually "
                        + "known about it, never by delegating to an arbitrary Describable of its own")
                .contains("Connection[not installed by this framework]");
    }

    @Test
    void aPeerAddressWithEveryLineTerminatorDescriptionRefusesIsFlattenedBeforeItReachesDescription() {
        // Describable.Description's own refusal pattern is private and not this file's to read, but
        // every character it matches is documented on it: \n, \r, \r\n and the rarer separators
        // String.lines() also splits on. This framework's own flattening has to cover exactly that
        // set - not a subset a mutation could quietly narrow to \n and \r alone - or one of these
        // would reach Description.of(...) unflattened and describe() would throw where it must not.
        final List<String> lineTerminatorsDescriptionRefuses =
                List.of("\n", "\r", "\r\n", "\u000B", "\f", "\u0085", "\u2028", "\u2029");

        for (final String terminator : lineTerminatorsDescriptionRefuses) {
            final EmbeddedChannel channel = new ChannelWhosePeerAddressCarries(terminator);
            final Connection connection = install(channel);

            assertThatCode(() -> ConnexChannel.describe(connection))
                    .as("Describable.Description refuses a headline carrying %s, so this class's own "
                            + "flattening of the peer's address has to cover it too",
                            terminator.codePoints().boxed().toList())
                    .doesNotThrowAnyException();
            final List<String> lines = ConnexChannel.describe(connection).lines().toList();
            assertThat(lines)
                    .as("a flattened terminator opens no second line: the description still has "
                            + "exactly one headline and three lines beneath it")
                    .hasSize(4);
            assertThat(lines.get(0))
                    .as("the terminator, wherever it fell in the address, was replaced by exactly "
                            + "one space rather than surviving into the headline")
                    .isEqualTo("Connection[peer=before after, phase=login]");
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aPeerAddressCarryingControlCharactersAndRunningLongIsNeutralisedAndBounded() {
        final EmbeddedChannel channel = new ChannelWhosePeerAddressIsHostileToATerminalAndTooLongToRead();
        final Connection connection = install(channel);

        final String headline = ConnexChannel.describe(connection).lines().findFirst().orElseThrow();

        assertThat(headline)
                .as("ESC starts a terminal escape sequence and NUL truncates the line for several log "
                        + "consumers; neither is a line terminator, so flattening \\R alone would have "
                        + "let both through unescaped")
                .doesNotContain("\u001B")
                .doesNotContain("\u0000")
                .as("a peer-made address that runs long is truncated rather than allowed to turn one "
                        + "diagnostic line into a paragraph")
                .contains("truncated");
        assertThat(headline.length())
                .as("the bound is documented and small; four hundred characters of address must not "
                        + "survive into the rendered line")
                .isLessThan(300);
        channel.finishAndReleaseAll();
    }

    @Test
    void aPeerAddressWhoseOwnToStringThrowsDoesNotEscapeADescription() {
        final EmbeddedChannel channel = new ChannelWhosePeerAddressThrowsFromItsOwnToString();
        final Connection connection = install(channel);

        assertThatCode(connection::toString)
                .as("toString() and the first line of describe() are one spelling, and a diagnostic "
                        + "does not throw because the peer's own SocketAddress misbehaves")
                .doesNotThrowAnyException();
        assertThatCode(() -> ConnexChannel.describe(connection)).doesNotThrowAnyException();
        assertThat(ConnexChannel.describe(connection))
                .as("what actually happened is named in the output rather than silently swallowed")
                .contains("address unavailable")
                .contains(IllegalStateException.class.getName());
        channel.finishAndReleaseAll();
    }

    @Test
    void everyDescriptionNamesOnePhaseInBothItsHeadlineAndItsEntryEvenWhileThePhaseIsMovingConcurrently()
            throws Exception {
        final LocalAddress address = new LocalAddress("connex-describe-race-" + System.nanoTime());
        final ConnexChannel acceptor = ConnexChannel.forProtocol(
                protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final AtomicReference<Connection> acceptorSide = new AtomicReference<>();
        final AtomicReference<Channel> acceptedChannel = new AtomicReference<>();
        final CountDownLatch installed = new CountDownLatch(1);
        final Channel server = new ServerBootstrap()
                .group(this.locals)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel child) {
                        acceptorSide.set(acceptor.install(child, (phase, connection) -> new Listening()));
                        acceptedChannel.set(child);
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();
        final Channel client = new Bootstrap()
                .group(this.locals)
                .channel(LocalChannel.class)
                .handler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel initiating) {
                    }
                })
                .connect(address)
                .sync()
                .channel();
        final AtomicBoolean keepFlipping = new AtomicBoolean(true);
        try {
            assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the accepted channel has to have been installed into before the test runs")
                    .isTrue();
            final Connection connection = acceptorSide.get();
            final EventLoop loop = acceptedChannel.get().eventLoop();
            // A self-rescheduling task run entirely on the connection's own event loop, through the
            // package-private seam PhaseSwitch itself reaches, rather than a second thread hopping
            // onto that loop for every flip: this is what gives the race the highest write frequency
            // it can have, which is what makes several thousand reads from the test thread below a
            // real chance of landing inside the narrow window between the two reads a double-read
            // mutation would introduce, rather than a test that passes by luck every time it runs.
            loop.execute(new PhaseFlipper(connection, loop, keepFlipping));

            final Pattern headlinePhase = Pattern.compile("phase=(\\S+)]");
            final Pattern entryPhase = Pattern.compile("in phase \"([^\"]+)\"");
            final int rounds = 20_000;
            for (int round = 0; round < rounds; round++) {
                final List<String> lines = ConnexChannel.describe(connection).lines().toList();
                final Matcher headlineMatch = headlinePhase.matcher(lines.get(0));
                final Matcher entryMatch = entryPhase.matcher(lines.get(1));
                assertThat(headlineMatch.find()).as("the headline names a phase").isTrue();
                assertThat(entryMatch.find()).as("the entry names a phase").isTrue();
                assertThat(entryMatch.group(1))
                        .as("round %d: the phase read once for this call must name the same phase in "
                                + "both the headline and the entry beneath it, even while the event "
                                + "loop keeps moving the connection on between calls", round)
                        .isEqualTo(headlineMatch.group(1));
            }
        } finally {
            keepFlipping.set(false);
            client.close().sync();
            server.close().sync();
        }
    }

    // Toggles a connection's own copy of its phase back and forth as fast as the event loop can run
    // it, by rescheduling itself on that same loop rather than being driven from outside it. Reaches
    // ConnexChannel.recordPhase directly - the package-private seam PhaseSwitch itself uses - rather
    // than Connection.enterPhase, so that every iteration is one field write and nothing more: no
    // transition lookup, no cross-thread hop to get back onto the loop, nothing that would slow the
    // write frequency down and shrink the chance of landing inside the window under test.
    private static final class PhaseFlipper implements Runnable {

        private final Connection connection;

        private final EventLoop loop;

        private final AtomicBoolean keepGoing;

        private PhaseId next = PLAY;

        PhaseFlipper(final Connection connection, final EventLoop loop, final AtomicBoolean keepGoing) {
            this.connection = connection;
            this.loop = loop;
            this.keepGoing = keepGoing;
        }

        @Override
        public void run() {
            if (!this.keepGoing.get()) {
                return;
            }
            ConnexChannel.recordPhase(this.connection, this.next);
            this.next = this.next == PLAY ? LOGIN : PLAY;
            this.loop.execute(this);
        }
    }

    @Test
    void aConnectionIsDescribedFromAThreadThatIsNotItsEventLoop() throws Exception {
        final LocalAddress address = new LocalAddress("connex-describe-" + System.nanoTime());
        final ConnexChannel acceptor =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final AtomicReference<Connection> acceptorSide = new AtomicReference<>();
        final CountDownLatch installed = new CountDownLatch(1);
        final Channel server = new ServerBootstrap()
                .group(this.locals)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel child) {
                        acceptorSide.set(acceptor.install(child, (phase, connection) -> new Listening()));
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();
        final Channel client = new Bootstrap()
                .group(this.locals)
                .channel(LocalChannel.class)
                .handler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel initiating) {
                    }
                })
                .connect(address)
                .sync()
                .channel();
        try {
            assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the accepted channel has to have been installed into before the test runs")
                    .isTrue();
            final Connection connection = acceptorSide.get();

            assertThat(ConnexChannel.describe(connection))
                    .as("everything a description reads is either final or safely published, so a "
                            + "thread that is not the connection's event loop assembles the same "
                            + "text that loop would")
                    .startsWith(connection.toString())
                    .contains("in phase \"login\", which declares "
                            + protocol().attributes(LOGIN).toString());
        } finally {
            client.close().sync();
            server.close().sync();
        }
    }

    @Test
    void aConnectionPublishesNoDescribeOfItsOwnAndNoRouteIntoTheChannelBehindIt() {
        final List<String> published = Arrays.stream(Connection.class.getMethods())
                .filter(method -> !method.isSynthetic())
                .map(Method::getName)
                .filter(name -> !OBJECT_METHOD_NAMES.contains(name))
                .distinct()
                .sorted()
                .toList();

        assertThat(published)
                .as("a description is reached through ConnexChannel.describe(Connection) precisely "
                        + "so that the handle itself grows nothing beyond the moves a conversation "
                        + "makes; requestPhase is the eighth because a listener of an offloaded "
                        + "phase has no other way to move its connection on, and sendAndRequestPhase "
                        + "the ninth because a thread off the event loop has no other way to answer "
                        + "and move with nothing read in between, and isWritable the tenth because an "
                        + "application has no other way to see that a peer does not keep up")
                .containsExactly("attributes", "close", "enterPhase", "isWritable", "onClose", "phase",
                        "remoteAddress", "requestPhase", "send", "sendAndRequestPhase");
        assertThat(Arrays.stream(Connection.class.getMethods())
                .flatMap(method -> Stream.concat(
                        Stream.of(method.getReturnType()),
                        Arrays.stream(method.getParameterTypes())))
                .map(Class::getName)
                .filter(name -> name.startsWith("io.netty"))
                .toList())
                .as("nothing a user is handed names a channel, a pipeline, an event loop or a "
                        + "handler context")
                .isEmpty();
    }

    private static Connection install(final @NotNull EmbeddedChannel channel) {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> new Listening());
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
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(PLAY, PhaseAttributes.defaults()
                        .withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();
    }

    private static final class Listening implements PacketListener {
    }

    private static final class ChannelWhosePeerAddressCarriesALineBreak extends EmbeddedChannel {

        @Override
        protected SocketAddress remoteAddress0() {
            return new SocketAddress() {
                @Override
                public String toString() {
                    return "first line\nsecond line";
                }
            };
        }
    }

    private static final class ChannelWhosePeerAddressCarries extends EmbeddedChannel {

        private final String terminator;

        ChannelWhosePeerAddressCarries(final String terminator) {
            this.terminator = terminator;
        }

        @Override
        protected SocketAddress remoteAddress0() {
            return new SocketAddress() {
                @Override
                public String toString() {
                    return "before" + ChannelWhosePeerAddressCarries.this.terminator + "after";
                }
            };
        }
    }

    private static final class ChannelWhosePeerAddressIsHostileToATerminalAndTooLongToRead extends EmbeddedChannel {

        @Override
        protected SocketAddress remoteAddress0() {
            return new SocketAddress() {
                @Override
                public String toString() {
                    // ESC starts a terminal escape sequence and NUL truncates the line for several
                    // log consumers; neither is a line terminator, so onOneLine alone would not have
                    // caught either. The run of four hundred 'x' characters is what a bound has to
                    // cut, not merely flatten.
                    return "\u001B[31m" + "x".repeat(400) + "\u0000";
                }
            };
        }
    }

    private static final class ChannelWhosePeerAddressThrowsFromItsOwnToString extends EmbeddedChannel {

        @Override
        protected SocketAddress remoteAddress0() {
            return new SocketAddress() {
                @Override
                public String toString() {
                    throw new IllegalStateException("this address refuses to render itself");
                }
            };
        }
    }

    private static final class ForeignConnectionThatAlsoImplementsDescribable
            implements Connection, Describable {

        private final ConnectionAttributes attributes = new ConnectionAttributes();

        @Override
        public void send(final @NotNull Packet<?> packet) {
        }

        @Override
        public @NotNull PhaseId phase() {
            return LOGIN;
        }

        @Override
        public void enterPhase(final @NotNull PhaseId newPhase) {
        }

        @Override
        public @NotNull ConnectionAttributes attributes() {
            return this.attributes;
        }

        @Override
        public @NotNull SocketAddress remoteAddress() {
            return new LocalAddress("nowhere");
        }

        @Override
        public void close() {
        }

        @Override
        public void onClose(final @NotNull CloseListener listener) {
        }

        @Override
        public @NotNull String describe() {
            // ConnexChannel.describe(Connection) must never reach this: it is a user's own
            // Describable, not this framework's InstalledConnection, and delegating to it is
            // exactly what would let an arbitrary implementation return null out of a @NotNull
            // method or throw out of the one call that promises never to.
            throw new AssertionError("ConnexChannel.describe(Connection) must not delegate to an "
                    + "arbitrary Connection's own Describable implementation");
        }
    }

    private static final class ForeignConnection implements Connection {

        private final ConnectionAttributes attributes = new ConnectionAttributes();

        @Override
        public void send(final @NotNull Packet<?> packet) {
        }

        @Override
        public @NotNull PhaseId phase() {
            return LOGIN;
        }

        @Override
        public void enterPhase(final @NotNull PhaseId newPhase) {
        }

        @Override
        public @NotNull ConnectionAttributes attributes() {
            return this.attributes;
        }

        @Override
        public @NotNull SocketAddress remoteAddress() {
            return new LocalAddress("nowhere");
        }

        @Override
        public void close() {
        }

        @Override
        public void onClose(final @NotNull CloseListener listener) {
        }
    }
}
