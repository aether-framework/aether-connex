package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

// The wiring, end to end, over Netty's in-memory transport: a real event loop the test thread is
// not, a connection installed through the facade, and a protocol declaring one phase offloaded and
// one not. What each test reads is the name of the thread the listener actually ran on.
class OffloadWiringTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId DONE = PhaseId.of("done");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 120;

    private EventLoopGroup serverLoops;

    private EventLoopGroup clientLoops;

    @BeforeEach
    void startEventLoops() {
        this.serverLoops = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        this.clientLoops = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.clientLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        this.serverLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aPacketOfAPhaseDeclaredOffloadedIsHandledOnAThreadOfThePoolRatherThanTheConnectionsLoop()
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("the phase this packet arrived in declared itself offloaded, so the "
                            + "connection's own loop is the one thread it must not have been handled "
                            + "on")
                    .isNotEqualTo(accepted.loopThread())
                    .startsWith("connex-offload");
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPacketOfAPhaseThatDeclaredNoModeIsHandledOnTheConnectionsOwnEventLoop() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        // Installed from the same instance, which owns a pool because the protocol declares an
        // offloaded phase elsewhere: this connection is in login, which declares no mode, and the
        // assertion is that the pool it could have been handed to was not used for it.
        final Accepted accepted = accept(connex, recorder);
        try {
            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("a phase that named no mode is handled where the bytes were read, and a "
                            + "handover it never asked for would cost it a thread hop per packet")
                    .isEqualTo(accepted.loopThread());
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerOfAnOffloadedPhaseIsRefusedWhenItAsksItsConnectionToEnterAnotherPhase()
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        recorder.enterWhenHandling = DONE;
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.refusal)
                    .as("a listener of an offloaded phase asked for a move the protocol declares, "
                            + "and it is the thread it asked from that refuses it - a listener that "
                            + "was obeyed would have moved a connection whose next frames had "
                            + "already been read against the phase it was leaving")
                    .isInstanceOf(PhaseBoundaryRefusedException.class);
            final PhaseBoundaryRefusedException refusal = (PhaseBoundaryRefusedException) recorder.refusal;
            assertThat(refusal.code()).isEqualTo(Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER);
            assertThat(refusal.getMessage())
                    .contains("AC4012")
                    .contains("ORDERED_OFFLOAD");
            assertThat(accepted.connection().phase())
                    .as("a refused move leaves the connection exactly where it was")
                    .isEqualTo(PLAY);
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerOfAnInlinePhaseStillMovesItsConnectionOnWhileTheSamePoolExists() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        recorder.enterWhenHandling = PLAY;
        // The same protocol and therefore the same pool, and a connection that has been given one of
        // its threads: what is asserted is that the refusal is about the thread the caller is on and
        // not about the connection having an offload thread at all.
        final Accepted accepted = accept(connex, recorder);
        try {
            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.refusal)
                    .as("a listener on the connection's own loop moves it on as it always has")
                    .isNull();
            assertThat(accepted.connection().phase()).isEqualTo(PLAY);
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerOfAnOffloadedPhaseThatThrowsStillEndsTheConnectionItWasHandlingFor() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        recorder.throwWhenHandling = true;
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(accepted.channel().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("a listener that threw ends its connection whichever thread it was handling "
                            + "on, and the ending is done on the connection's own loop rather than "
                            + "from the thread that caught it")
                    .isTrue();
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aProtocolThatDeclaresNoOffloadedPhaseOwnsNoThreadsAndHasNothingToShutDown() {
        final ConnexChannel connex = ConnexChannel.forProtocol(
                inlineOnlyProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);

        assertThat(connex.shutdownOffloadedDelivery().isDone())
                .as("a protocol that never asked to be offloaded must not have been given a pool to "
                        + "stop, and a caller that shuts one down anyway waits for nothing")
                .isTrue();
    }

    @Test
    void aPacketOfAnOffloadedPhaseArrivingAfterTheThreadsHaveStoppedEndsItsConnection() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));
            assertThat(connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the threads have to have stopped before a packet can fail to reach one")
                    .isTrue();

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(accepted.channel().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("a connection whose packets can no longer reach the thread that was to "
                            + "handle them is over, and reading on would decode packets nobody will "
                            + "answer")
                    .isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("and the packet that could not be handed over was not handled somewhere "
                            + "else instead")
                    .isNull();
        } finally {
            accepted.close();
        }
    }

    @Test
    void aConnectionInstalledAfterTheThreadsHaveStoppedHandlesAnOffloadedPhaseOnItsOwnEventLoop()
            throws Exception {
        // The other side of the test above, and the decision this framework makes about a connection
        // that arrives once the pool is going away: the one already installed keeps the thread it was
        // given and ends when its packets can no longer reach it, while one installed afterwards is
        // never given a thread at all and is served on its own loop instead. An install can still
        // choose, once and in one place; a connection already wired to a thread would have to be
        // re-decided on the path every packet takes.
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        assertThat(connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the pool has to have been asked to stop before an install can find it stopping")
                .isTrue();
        final Recorder recorder = new Recorder();
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the connection was installed rather than refused, so its packet is handled "
                            + "rather than ending it")
                    .isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("a phase that declared itself offloaded is handled on the connection's own "
                            + "loop when there is no pool left to hand it to, which is a documented "
                            + "fallback rather than a refusal")
                    .isEqualTo(accepted.loopThread());
            assertThat(accepted.channel().isOpen())
                    .as("and the connection is still the one the application accepted")
                    .isTrue();
            assertThat(ConnexChannel.describe(accepted.connection()))
                    .as("an operator watching a loop being blocked has the detector's report and no "
                            + "way to tell which connections it applies to, unless the connection "
                            + "says so itself; a degraded one reads as offloaded everywhere else")
                    .contains("has no offload thread")
                    .contains("handled on its own event loop");
        } finally {
            accepted.close();
        }
    }

    @Test
    void aConnectionThatKeptItsOffloadThreadSaysNothingAboutHavingBeenDegraded() throws Exception {
        // The control for the assertion above: the line's presence is the whole signal, so a healthy
        // connection has to be silent about it or the signal says nothing.
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            assertThat(ConnexChannel.describe(accepted.connection()))
                    .as("nothing is reported for a connection that was not degraded")
                    .doesNotContain("has no offload thread");
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aChannelInstalledIntoBySecondInstanceIsGivenAThreadOutOfThatInstancesOwnPool() throws Exception {
        final ConnexChannel first =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final ConnexChannel second =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        final Accepted accepted = accept(first, recorder);
        final AtomicReference<Connection> reinstalled = new AtomicReference<>();
        try {
            onTheAcceptedLoop(accepted, () -> {
                first.uninstall(accepted.channel());
                reinstalled.set(second.install(accepted.channel(), (phase, connection) -> recorder));
            });
            onTheAcceptedLoop(accepted, () -> reinstalled.get().enterPhase(PLAY));
            assertThat(first.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the first instance's threads have to have stopped before it can be told "
                            + "apart from the second's")
                    .isTrue();

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the thread remembered on a channel belongs to the instance that chose it, "
                            + "so a connection of the second instance is not handed a thread the "
                            + "first instance has just stopped")
                    .isTrue();
            assertThat(recorder.threadThatHandled).startsWith("connex-offload");
            assertThat(accepted.channel().isOpen()).isTrue();
        } finally {
            accepted.close();
            second.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRefusalTheListenerDidNotCatchLeavesTheConnectionInItsPhaseAndStillReading() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        recorder.enterWhenHandling = DONE;
        recorder.letTheRefusalOut = true;
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();
            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            // A second packet, sent after the first was refused, is what "it keeps reading" means:
            // a connection that had been closed or had auto-read turned off never handles this one.
            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handledTwice.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("AC4012's own documentation says nothing moves and the connection keeps "
                            + "reading; a listener that did not catch the refusal must not be the "
                            + "difference between that sentence being true and being false")
                    .isTrue();
            assertThat(accepted.channel().isOpen())
                    .as("the connection was not closed over a call this framework had already "
                            + "declined to make")
                    .isTrue();
            assertThat(accepted.channel().config().isAutoRead())
                    .as("and reading was not turned off underneath it")
                    .isTrue();
            assertThat(accepted.connection().phase())
                    .as("nothing moved, which is the other half of the same sentence")
                    .isEqualTo(PLAY);
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerOfAnOffloadedPhaseMovesItsConnectionOnByAskingTheEventLoopForTheMove()
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder recorder = new Recorder();
        recorder.requestWhenHandling = DONE;
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("the move has to have been asked for from the offload thread, which is the "
                            + "one thread enterPhase refuses")
                    .startsWith("connex-offload");
            assertThat(phaseReaches(accepted, DONE))
                    .as("without this an offloaded phase has no supported way out at all: its own "
                            + "listener is refused, and while the connection is in it every packet "
                            + "of it goes to the thread that is refused")
                    .isTrue();
            assertThat(accepted.channel().isOpen())
                    .as("asking for the move is not a mistake and does not end the connection")
                    .isTrue();
        } finally {
            accepted.close();
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aChannelReinstalledByTheSameInstanceAfterItsPoolHasFullyStoppedIsNotGivenTheStaleThread()
            throws Exception {
        // Reviewer finding 1: offloadThreadFor used to read the memo this instance left on the
        // channel before ever asking the pool whether it was still willing to stand behind it, and
        // uninstall never cleared that memo. A channel this instance installed into once, uninstalled
        // from, and installed into again - once the pool that gave it its first thread has fully
        // stopped in between - must not be handed a reference into a pool that has already terminated
        // that thread: install()'s own documentation promises such a connection is handled inline,
        // the same as a fresh channel would be, not ended by an uncoded RejectedExecutionException on
        // its first offloaded packet.
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder first = new Recorder();
        final Accepted accepted = accept(connex, first);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));
            accepted.client().writeAndFlush(framedHello()).sync();
            assertThat(first.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(first.threadThatHandled)
                    .as("the first install has to have actually taken a thread out of the pool for "
                            + "the memo this bug reads to exist at all")
                    .startsWith("connex-offload");

            onTheAcceptedLoop(accepted, () -> connex.uninstall(accepted.channel()));
            assertThat(connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the pool has to have fully stopped, not merely been asked to, before the "
                            + "reinstall below can find it stopped rather than still stopping")
                    .isTrue();

            final Recorder second = new Recorder();
            final AtomicReference<Connection> reinstalled = new AtomicReference<>();
            onTheAcceptedLoop(accepted, () ->
                    reinstalled.set(connex.install(accepted.channel(), (phase, installedInto) -> {
                        second.connection = installedInto;
                        return second;
                    })));
            onTheAcceptedLoop(accepted, () -> reinstalled.get().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(second.handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("a reinstall onto a channel whose pool has since fully stopped must be "
                            + "handled rather than end the connection over a stale reference")
                    .isTrue();
            assertThat(second.threadThatHandled)
                    .as("the stale memo from the first install must not have been trusted: that "
                            + "thread's pool has already terminated it, and this connection is "
                            + "handled inline instead, exactly as a fresh channel installed once the "
                            + "pool had stopped would be")
                    .isEqualTo(accepted.loopThread());
            assertThat(accepted.channel().isOpen()).isTrue();
        } finally {
            accepted.close();
        }
    }

    @Test
    void aConnectionInstalledOnceAPoolThatHadServedOtherChannelsHasStoppedHandlesAnOffloadedPhaseInline()
            throws Exception {
        // Reviewer finding 5: the degrade path was only exercised by a pool that never served at all
        // (PoolState.STOPPED_UNUSED). This drives the STOPPING arm instead - a real prior install took
        // a thread, so shutdownOffloadedDelivery() goes through a real, waiting teardown rather than
        // the never-served fast path - and checks a second, different channel installed afterwards
        // still degrades correctly rather than being handed a thread of the pool that is tearing down.
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Recorder onA = new Recorder();
        final Accepted acceptedA = accept(connex, onA);
        try {
            onTheAcceptedLoop(acceptedA, () -> acceptedA.connection().enterPhase(PLAY));
            acceptedA.client().writeAndFlush(framedHello()).sync();
            assertThat(onA.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(onA.threadThatHandled)
                    .as("channel A has to have actually taken a thread out of the pool so the pool's "
                            + "shutdown below is a real, waiting teardown rather than the never-served "
                            + "fast path")
                    .startsWith("connex-offload");

            assertThat(connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the pool has to have fully stopped before channel B's install below can find "
                            + "it stopped")
                    .isTrue();

            final Recorder onB = new Recorder();
            final Accepted acceptedB = accept(connex, onB);
            try {
                onTheAcceptedLoop(acceptedB, () -> acceptedB.connection().enterPhase(PLAY));

                acceptedB.client().writeAndFlush(framedHello()).sync();

                assertThat(onB.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                assertThat(onB.threadThatHandled)
                        .as("channel B was installed once a pool that had genuinely served another "
                                + "channel had stopped, so it is handled on its own event loop rather "
                                + "than a thread of that pool")
                        .isEqualTo(acceptedB.loopThread());
                assertThat(acceptedB.channel().isOpen()).isTrue();
            } finally {
                acceptedB.close();
            }
        } finally {
            acceptedA.close();
        }
    }

    @Test
    void aDegradedConnectionsListenerIsAlsoRefusedWhenItAsksItsConnectionToEnterAnotherPhase()
            throws Exception {
        // Reviewer finding 3: AC4012 used to be keyed on which thread asked, and a degraded connection
        // has no offload thread to compare the caller against, so the whole check fell through and
        // the move succeeded. A protocol's contract must not depend on which connection happened to
        // lose the pool-shutdown race; this drives the same listener that
        // aListenerOfAnOffloadedPhaseIsRefusedWhenItAsksItsConnectionToEnterAnotherPhase above drives,
        // but on a connection installed once the pool had already stopped, and asserts the same
        // refusal.
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        assertThat(connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the pool has to have stopped before the install below can find it stopped")
                .isTrue();
        final Recorder recorder = new Recorder();
        recorder.enterWhenHandling = DONE;
        final Accepted accepted = accept(connex, recorder);
        try {
            onTheAcceptedLoop(accepted, () -> accepted.connection().enterPhase(PLAY));

            accepted.client().writeAndFlush(framedHello()).sync();

            assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(recorder.threadThatHandled)
                    .as("this connection was installed once the pool had already stopped, so its "
                            + "offloaded phase is handled inline, on its own event loop")
                    .isEqualTo(accepted.loopThread());
            assertThat(recorder.refusal)
                    .as("a degraded connection's listener is refused the same way a healthy one's is: "
                            + "the phase it is handling declared itself offloaded, and which "
                            + "connection lost the race for a pool thread must not be something "
                            + "application code catching PhaseBoundaryRefusedException can observe")
                    .isInstanceOf(PhaseBoundaryRefusedException.class);
            final PhaseBoundaryRefusedException refusal = (PhaseBoundaryRefusedException) recorder.refusal;
            assertThat(refusal.code()).isEqualTo(Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER);
            assertThat(refusal.getMessage()).contains("AC4012").contains("ORDERED_OFFLOAD");
            assertThat(accepted.connection().phase())
                    .as("a refused move leaves the connection exactly where it was")
                    .isEqualTo(PLAY);
        } finally {
            accepted.close();
        }
    }

    private static boolean phaseReaches(final @NotNull Accepted accepted, final @NotNull PhaseId phase)
            throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (phase.equals(accepted.connection().phase())) {
                return true;
            }
            Thread.sleep(1L);
        }
        return false;
    }

    private @NotNull Accepted accept(final @NotNull ConnexChannel connex,
                                     final @NotNull Recorder listener) throws Exception {
        final LocalAddress address = new LocalAddress("connex-offload-wiring-" + System.nanoTime());
        final AtomicReference<Channel> child = new AtomicReference<>();
        final AtomicReference<Connection> connection = new AtomicReference<>();
        final AtomicReference<String> loopThread = new AtomicReference<>();
        final CountDownLatch installed = new CountDownLatch(1);
        final Channel server = new ServerBootstrap()
                .group(this.serverLoops, this.serverLoops)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel accepted) {
                        connection.set(connex.install(accepted, (phase, installedInto) -> {
                            // The handle the listener asks to be moved through, which only exists
                            // once the install that is building it hands it over.
                            listener.connection = installedInto;
                            return listener;
                        }));
                        child.set(accepted);
                        loopThread.set(Thread.currentThread().getName());
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();

        // Deliberately not this framework's: it writes the frame by hand, so nothing about the
        // reading end depends on a second installation of its own.
        final Channel client = new Bootstrap()
                .group(this.clientLoops)
                .channel(LocalChannel.class)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(address)
                .sync()
                .channel();
        assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the accepted channel has to have been installed into before the test runs")
                .isTrue();
        return new Accepted(server, client, child.get(), connection.get(), loopThread.get());
    }

    private static void onTheAcceptedLoop(final @NotNull Accepted accepted, final @NotNull Runnable work)
            throws Exception {
        accepted.channel().eventLoop().submit(work).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    // Direct rather than heap: this frame is handed to a pipeline that owns it afterwards, and
    // Netty's leak detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf framedHello() {
        final ByteBuf payload = Unpooled.directBuffer();
        PacketBuffer.wrapping(payload).writeVarInt(HELLO_ID);
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(DONE)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, DONE)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static @NotNull Protocol inlineOnlyProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private record Accepted(Channel server, Channel client, Channel channel, Connection connection,
                            String loopThread) {

        private void close() throws InterruptedException {
            this.client.close().await(WAIT_SECONDS, TimeUnit.SECONDS);
            this.server.close().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static final class Recorder implements HelloListener {

        private final CountDownLatch handled = new CountDownLatch(1);

        private final CountDownLatch handledTwice = new CountDownLatch(2);

        private volatile String threadThatHandled;

        private volatile boolean throwWhenHandling;

        private volatile PhaseId enterWhenHandling;

        private volatile PhaseId requestWhenHandling;

        private volatile boolean letTheRefusalOut;

        private volatile Throwable refusal;

        private volatile Connection connection;

        @Override
        public void onHello(final Hello packet) {
            // Counted down in a finally, and after the work rather than before it: a test that
            // reads what this listener recorded has to be woken by a latch this listener has
            // already written everything behind, and the listener that lets a refusal out has to
            // count all the same or nothing would ever wake.
            try {
                this.threadThatHandled = Thread.currentThread().getName();
                final PhaseId requested = this.requestWhenHandling;
                if (requested != null) {
                    this.connection.requestPhase(requested);
                }
                final PhaseId asked = this.enterWhenHandling;
                if (asked != null) {
                    if (this.letTheRefusalOut) {
                        // The realistic mistake: a developer who read that the move is refused and
                        // did not wrap the call. What the connection does about it is the assertion.
                        this.connection.enterPhase(asked);
                    } else {
                        try {
                            this.connection.enterPhase(asked);
                        } catch (final RuntimeException refused) {
                            this.refusal = refused;
                        }
                    }
                }
                if (this.throwWhenHandling) {
                    throw new IllegalStateException("This listener refuses the packet it was handed.");
                }
            } finally {
                this.handled.countDown();
                this.handledTwice.countDown();
            }
        }
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    record Hello() implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    record HelloCodec() implements Codec<Hello> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello();
        }
    }
}
