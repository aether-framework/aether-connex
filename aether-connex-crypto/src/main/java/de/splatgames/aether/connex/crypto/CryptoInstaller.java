package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.util.AttributeKey;
import org.jetbrains.annotations.NotNull;

import java.net.SocketAddress;
import java.util.Objects;

/**
 * Asks a {@link CryptoStage} for the handler a phase boundary is handed over with, and puts it in
 * the pipeline ahead of everything.
 *
 * <p>A stage answers with a handler and something has to install it. That something is this class
 * rather than the engine, because the engine does not name this module at all: an architecture rule
 * forbids anything in {@code de.splatgames.aether.connex} or {@code de.splatgames.aether.connex.core}
 * from depending on a type declared here, which is what makes one stage substitutable for another
 * without the engine noticing. So the bridge stands on this side of the boundary and drives the
 * engine's published API, exactly as an application would if it wrote these six lines by hand.
 *
 * <h2>The order is hand over, then enter</h2>
 *
 * <p>A caller asks for the handover first and moves the connection afterwards, and both entry points
 * on this class are named after the engine call that follows them. That order is not a preference:
 * {@link de.splatgames.aether.connex.ConnexChannel}'s {@code install} checks the initial phase
 * against the pipeline it is handed, before it adds a single handler of its own, and
 * {@link Connection#enterPhase(PhaseId)} checks every later phase before it moves any part of the
 * connection. A phase declaring that it requires an encrypted channel is refused with {@code AC3004}
 * while nothing is encrypting one, so a handover asked for after the move is a handover that never
 * happens - which is what {@link Connection#enterPhase(PhaseId)}'s own documentation means by a
 * listener moving into such a phase after the handover rather than in the callback that asked for
 * one.
 *
 * <p>Nothing here moves a connection, and nothing here reads a packet. A call answers whether the
 * stage handed over at the boundary it was asked about, and the caller makes the engine call that
 * follows.
 *
 * <h2>Ahead of everything, and why not merely ahead of the frame decoder</h2>
 *
 * <p>The handler goes to {@link PipelineSlots#ENCRYPTION_HANDOVER}, at the head of the pipeline. It
 * has to precede {@link PipelineSlots#FRAME_DECODER} or it protects nothing the decoder reads - a
 * length prefix read out of ciphertext is a number the peer never wrote - and it is put at the head
 * rather than immediately before that slot so that a handler the application installed for itself
 * is also on the plaintext side of it. Everything already in the pipeline keeps its position
 * relative to everything else, {@link PipelineSlots#USER_HANDLER} included.
 *
 * <h2>One handover per connection</h2>
 *
 * <p>The stage is asked at every boundary, exactly as its own contract requires, and only a second
 * answer that is not {@code null} is refused: a boundary the stage answers {@code null} for installs
 * nothing and leaves this connection free to be asked again at the next boundary, or at that same
 * one, which is ordinary rather than an omission - {@link CryptoStage#handoverAt(CryptoHandover)}'s
 * own documentation calls {@code null} the outcome for every boundary it does not encrypt at, and a
 * caller that follows that contract by asking at every boundary must not be refused for having asked.
 * A second non-{@code null} answer for one connection is refused with an
 * {@link IllegalStateException}, whether it comes from the same boundary asked for twice or from a
 * later boundary the stage also hands over at: the handler already installed protects the channel for
 * the rest of the connection, and a second one ahead of it would encrypt what the first has encrypted
 * and decrypt what it has decrypted, which nothing on the other end is doing. The refusal is a plain
 * unchecked exception with no diagnostic code, for the same reason installing a protocol twice into
 * one channel is: it is a mistake in the calling application at the moment it asks, not a peer
 * misbehaving and not a definition that is wrong.
 *
 * <p>What decides whether a connection has already been handed over is a {@link Channel} attribute
 * this class declares, set once a handler is actually installed - not whatever the pipeline happens
 * to hold under {@link PipelineSlots#ENCRYPTION_HANDOVER} at the moment of asking. A handler that
 * takes the channel over is free to rename or remove itself later, the way Netty's own SNI-dispatching
 * handler replaces itself once it has read a {@code ClientHello} and an optional-TLS probe removes
 * itself once it has read enough bytes to decide the connection is not using TLS at all; a check that
 * read the pipeline itself would see an empty slot the moment either of those ran and accept a second
 * handover as though none had happened yet, landing it ahead of the handler already protecting the
 * channel and encrypting what that handler has already encrypted. The attribute cannot be renamed or
 * removed by anything installed afterwards, so it answers the same way regardless of what the handler
 * it was set for does to its own position in the pipeline. Two calls racing for one connection cannot
 * both install, because both belong on the channel's event loop and that loop runs them one after
 * another; a call made from anywhere else is refused before it touches the pipeline.
 *
 * <h2>Bytes the peer sent before waiting</h2>
 *
 * <p>Installing the handler is the instant this connection stopped being in the clear, and it is the
 * only instant at which what the frame decoder is holding can be read for what it is: bytes that
 * arrived before anything was protecting the channel. A peer that writes the packet the handover is
 * bound to and keeps writing leaves them there, and one read later they are indistinguishable from
 * traffic that arrived after the switch. So the check is made here, on the switch itself, through
 * {@link de.splatgames.aether.connex.ConnexChannel#refusePlaintextPiggyBackedOnAHandover(Channel)} -
 * the engine's own seam onto its framing layer, which this module may not reach directly. A
 * connection carrying such bytes is closed and the call raises {@code AC3006}; nothing made out of
 * them is decoded or delivered afterwards.
 *
 * <p>There is one handover where those waiting bytes are not plaintext at all, and the seam hands
 * them on rather than refusing them: a stage that answers with a TLS handler. A TLS initiator writes
 * its first record the moment its handler is added rather than waiting to be spoken to, so on the
 * acceptor that record merges with the switch frame into one read whenever the link merges the two
 * writes, and it is the first byte of the protected channel rather than traffic sent on the
 * plaintext one. The seam decides that on the handler this end installed and never on what the
 * bytes contain, so a stage answering with anything else - including a handler of an application's
 * own - keeps the refusal above exactly as it was.
 *
 * <p>Packets that are already whole frames behind the switch packet are a matter of the phase being
 * left. A plaintext phase with a declared transition into a phase declared {@code ENCRYPTED} holds
 * back further frames until the event loop has run what a listener queued: in an offloaded phase
 * every frame that arrives while one of its packets is with its listener, and in a phase on the
 * event loop every frame after a packet whose listener queued a task on the event loop. The phase
 * that decides is the one the connection is in when the listener of a packet has returned: a listener
 * that moves the connection into such a phase out of another has the frames behind its own packet
 * held back too, whether or not it queued a task. Such a frame
 * found at the handover is refused the same way and discarded undelivered, TLS handler or not. That
 * covers a handover made by a listener on the event loop itself, and, in either dispatch mode, one
 * the listener of the switch packet queued before it returned with {@code execute}, {@code submit}
 * or {@code lazyExecute} on the event loop, or in a listener of a future that
 * is notified on the event loop before it returned. The callback of
 * {@code UnexpectedPacketPolicy.custom} counts as a listener on the event loop for this. A handover
 * made later - from a callback after that listener returned, a task queued with {@code schedule}
 * or with {@code SingleThreadEventLoop.executeAfterEventLoopIteration}, another thread, a future
 * listener notified afterwards - is bound to no packet, also when it runs while the connection has
 * paused behind a later packet: what was read in
 * between was handled in the clear before anything said a handover would come. Since 0.1.3 it is
 * refused with {@code AC3006} whether or not the peer sent anything, where 0.1.2 refused it only when
 * the most recent read that produced a frame had produced more than one. A handover made from a task
 * while the connection is paused behind a packet also refuses packets the peer bundled ahead of the
 * switch packet in the same read, as in 0.1.1; only a handover made in the listener of the switch
 * packet itself accepts them, whether that listener runs during the read or, because its packet was
 * held back behind an earlier one, after it. A phase none of whose declared transitions leads into a
 * phase declared {@code ENCRYPTED} holds nothing back, so a handover there is accepted only in a
 * listener on the event loop, during the dispatch of its packet, and refused when it is made from a
 * task. So is a handover made by a task that itself moved the connection out of such a phase into
 * one that holds frames back: the packet it is bound to was handled in the phase that holds nothing
 * back. A handover made before the connection has handled any packet is accepted.
 *
 * <p>It is asked after the handler is installed rather than before, although the cumulated bytes are
 * the same either way - nothing is read between the two lines. A stage that has answered has already
 * built whatever its handler holds, and a handler put into a pipeline is released by the pipeline
 * when the channel closes, where one dropped on the floor is released by nothing. So a handover
 * refused here is a handover that happened, and this class's own bookkeeping records it as one.
 *
 * <h2>What this does not do</h2>
 *
 * <p>It does not decide what a connection carrying piggy-backed plaintext should have done instead.
 * Where the bytes are refused they are given up on rather than parsed, replayed or re-offered once
 * the channel is protected: this end cannot tell which of them the peer meant for the plaintext side
 * of the connection and which for the encrypted one, and a peer that did not wait is not the one to
 * ask. Where they are handed on instead, nothing here reads them either - they go to the handler
 * that took the channel over, and what they mean is that handler's to work out.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances of its own, and the bookkeeping that makes a second handover a
 * refusal is a {@link Channel} attribute this class declares and sets, which belongs to the channel
 * rather than to this class or to the stage - one stage answers many connections at once and could
 * not hold it. Both entry points belong on the channel's own event loop and refuse a call made from
 * any other thread, the same discipline {@code ConnexChannel} keeps for its own two: a pipeline is
 * not safe to edit from two threads, and {@link Connection#phase()} is exact only there, which is
 * where the phase a handover names as the one being left comes from.
 *
 * {@snippet lang=java :
 * // Built once, beside the protocol, and shared by every connection that speaks it.
 * ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 65536);
 * CryptoStage stage = TlsCryptoStage.forAcceptor(privateKey, certificateChain);
 *
 * // On the accepted channel's own event loop, which is where a ChannelInitializer already runs.
 * // The handover comes first: install gates the initial phase against the pipeline it is handed,
 * // so a protocol encrypted from its first byte needs the handler in place before this line.
 * CryptoInstaller.handOverBeforeInstalling(child, protocol, stage, CryptoHandover.Role.ACCEPTOR);
 * Connection connection = connex.install(child, listeners);
 *
 * // A later boundary is the same order, from the listener handling the packet that ends the phase:
 * // hand over, then move the connection. A stage that answered at the boundary above answers null
 * // here, and this call installs nothing.
 * CryptoInstaller.handOverBeforeEntering(child, connection, PhaseId.of("play"), stage,
 *         CryptoHandover.Role.ACCEPTOR);
 * connection.enterPhase(PhaseId.of("play"));
 * }
 *
 * @author Erik Pförtner
 * @see CryptoStage
 * @see CryptoHandover
 * @since 0.1.0
 */
public final class CryptoInstaller {

    /**
     * Marks a channel as having been handed over once, so that a second handover is refused even
     * once the handler the first one installed has renamed or removed itself from
     * {@link PipelineSlots#ENCRYPTION_HANDOVER}, as Netty's own SNI-dispatching handler and its
     * optional-TLS probe both legitimately do.
     */
    private static final AttributeKey<Boolean> HANDED_OVER =
            AttributeKey.valueOf(CryptoInstaller.class, "handedOver");

    /**
     * Prevents instantiation.
     *
     * <p>The class is two calls over a channel somebody else owns; an instance would hold nothing,
     * and a field on one would be a place to keep per-connection state that belongs on the channel.
     */
    private CryptoInstaller() {
    }

    /**
     * Hands the channel over for the boundary at which a connection enters its initial phase, before
     * the protocol is installed into it.
     *
     * <p>This is the boundary {@link CryptoHandover#leaving()} answers {@code null} for, and the one
     * a connection encrypted from its first byte hands over at. It is asked for before
     * {@link de.splatgames.aether.connex.ConnexChannel}'s {@code install} rather than after, because
     * that call is what enters the initial phase and it checks the pipeline it is handed before it
     * adds anything to it - there is no moment between the check and the connection existing at
     * which a handover could be squeezed in.
     *
     * <p>The phase the handover names as the one being entered is
     * {@link Protocol#initialPhase()}, read from the same definition the install will be made with.
     *
     * @param channel  the connected channel the protocol is about to be installed into
     * @param protocol the definition that channel is about to speak, which is where the phase a
     *                 connection starts in is declared
     * @param stage    what decides whether this boundary is the one encryption begins at, and
     *                 answers with the handler if it is
     * @param role     which end of the connection this is, which the stage needs to know before it
     *                 can decide whether the peer's certificate is this end's to check
     * @return whether the stage answered with a handler, which is now installed - {@code false}
     * means this boundary is not one this stage hands over at and the pipeline was left untouched
     * @throws NullPointerException  if any argument is {@code null}
     * @throws IllegalStateException if the channel is not registered with an event loop, if this call
     *                               was not made from that event loop, if the channel has no peer
     *                               address because it is not connected yet, or if the stage answers
     *                               with a handler and this channel has already been handed over once
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException {@code AC3006} if
     *                               this channel already carries an installation and its frame
     *                               decoder was holding bytes when the handler arrived - not
     *                               reachable in the order this class documents, where nothing has
     *                               been installed yet and there is no framing layer to have read
     *                               anything early
     * @throws RuntimeException      if the stage refuses the boundary by throwing rather than
     *                               answering, propagated exactly as it was thrown and leaving the
     *                               pipeline untouched
     */
    public static boolean handOverBeforeInstalling(final @NotNull Channel channel,
                                                   final @NotNull Protocol protocol,
                                                   final @NotNull CryptoStage stage,
                                                   final @NotNull CryptoHandover.Role role) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(role, "role");
        requireOwnEventLoop(channel);
        final SocketAddress peer = channel.remoteAddress();
        if (peer == null) {
            throw new IllegalStateException("A handover is answered for the peer at the other end, and "
                    + channel + " has no address for one yet. Hand over once the channel is connected - "
                    + "from a ChannelInitializer on an accepted channel, or from a listener on the connect "
                    + "future.");
        }
        return handOver(channel, stage, new CryptoHandover(null, protocol.initialPhase(), peer, role));
    }

    /**
     * Hands the channel over for a boundary a live connection is about to take, before it is moved.
     *
     * <p>The phase the connection is leaving is the one it is in when this is called, which is exact
     * because this call belongs on the connection's own event loop. The phase it is entering is the
     * one given here, and this call does not check that the definition declares that transition:
     * {@link Connection#enterPhase(PhaseId)} does, immediately afterwards, and a handover for a move
     * that is then refused leaves a protected channel rather than a corrupted one.
     *
     * @param channel    the channel the connection referred to by {@code connection} was installed
     *                   on, and the one this call edits the pipeline of - the two must report the
     *                   same peer address, checked before either is touched
     * @param connection the connection about to be moved, which is where the phase being left and
     *                   the peer's address are read from
     * @param entering   the phase the connection is about to be moved into
     * @param stage      what decides whether this boundary is the one encryption begins at, and
     *                   answers with the handler if it is
     * @param role       which end of the connection this is, which the stage needs to know before it
     *                   can decide whether the peer's certificate is this end's to check
     * @return whether the stage answered with a handler, which is now installed - {@code false}
     * means this boundary is not one this stage hands over at and the pipeline was left untouched
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code channel} and {@code connection} report different
     *                                  peer addresses, meaning {@code channel} is not the one
     *                                  {@code connection} was installed on
     * @throws IllegalStateException    if the channel is not registered with an event loop, if this
     *                                  call was not made from that event loop, or if the stage
     *                                  answers with a handler and this channel has already been
     *                                  handed over once
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException {@code AC3006} if
     *                                  the frame decoder was still holding bytes when a handler that
     *                                  is not protecting the channel arrived, or if frames the peer
     *                                  sent after the switch packet were held back or, in a phase that
     *                                  holds nothing back, already delivered, meaning the peer sent
     *                                  more in the clear than the packet this handover was bound to -
     *                                  the channel has already been closed, and the move this call
     *                                  was made ahead of must not be attempted
     * @throws RuntimeException         if the stage refuses the boundary by throwing rather than
     *                                  answering, propagated exactly as it was thrown and leaving the
     *                                  pipeline untouched
     */
    public static boolean handOverBeforeEntering(final @NotNull Channel channel,
                                                 final @NotNull Connection connection,
                                                 final @NotNull PhaseId entering,
                                                 final @NotNull CryptoStage stage,
                                                 final @NotNull CryptoHandover.Role role) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(entering, "entering");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(role, "role");
        requireOwnEventLoop(channel);
        requireSameConnection(channel, connection);
        return handOver(channel, stage,
                new CryptoHandover(connection.phase(), entering, connection.remoteAddress(), role));
    }

    /**
     * Asks the stage about the boundary and installs whatever it answers with at the head of the
     * pipeline, refusing a second installation on this channel.
     *
     * <p>The stage is asked first, unconditionally: a {@code null} answer is ordinary at every
     * boundary, including every boundary after the one a connection was actually handed over at, and
     * has to be accepted rather than refused before it is even seen. Only a non-{@code null} answer
     * is checked against this channel's bookkeeping, so that a stage followed exactly as its own
     * contract requires is never refused for having been asked.
     *
     * <p>The check for plaintext the peer piggy-backed on the handover is made last, once the
     * channel is genuinely taken over, and is the reason this method rather than the engine is where
     * that check is reached from: this is the one line in the whole framework after which "encryption
     * was just switched on for this connection" is true.
     *
     * @param channel  the channel whose pipeline the handler is installed into
     * @param stage    the stage being asked
     * @param handover the boundary being taken
     * @return whether a handler was installed
     * @throws IllegalStateException if the stage answers with a handler and this channel has already
     *                                been handed over once
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException {@code AC3006} if
     *                                the frame decoder was still holding bytes when a handler that is
     *                                not protecting the channel arrived, in which case the channel
     *                                has been closed
     */
    private static boolean handOver(final @NotNull Channel channel,
                                    final @NotNull CryptoStage stage,
                                    final @NotNull CryptoHandover handover) {
        final ChannelHandler protector = stage.handoverAt(handover);
        if (protector == null) {
            return false;
        }
        requireNothingHandedOver(channel);
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, protector);
        channel.attr(HANDED_OVER).set(Boolean.TRUE);
        ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
        return true;
    }

    /**
     * Refuses a call made anywhere but on the channel's own event loop.
     *
     * @param channel the channel being handed over
     * @throws IllegalStateException if the channel is not registered with an event loop, or if the
     *                               calling thread is not that event loop
     */
    private static void requireOwnEventLoop(final @NotNull Channel channel) {
        if (!channel.isRegistered()) {
            throw new IllegalStateException("A channel is handed over on the event loop it is registered "
                    + "with, and " + channel + " is registered with none. A channel has one from the moment "
                    + "it is registered until it has closed and been deregistered again.");
        }
        if (!channel.eventLoop().inEventLoop()) {
            throw new IllegalStateException("A channel is handed over on its own event loop, and this call "
                    + "was made from " + Thread.currentThread().getName() + ". Wrap it in "
                    + "channel.eventLoop().execute(...), or make it from a ChannelInitializer, which already "
                    + "runs there.");
        }
    }

    /**
     * Refuses a channel that has already been handed over, once the stage has answered with a second
     * handler that would otherwise be installed ahead of the one already protecting it.
     *
     * <p>Read from this class's own {@link #HANDED_OVER} channel attribute rather than from whatever
     * the pipeline holds under {@link PipelineSlots#ENCRYPTION_HANDOVER} - a handler installed there
     * is free to rename or remove itself later, and a check that read the pipeline would then see an
     * empty slot and accept a second handover as though none had happened yet. The attribute records
     * only that a handover happened and says nothing about whether the handler it installed is still
     * there under that name, which is the whole of what is actually known once installed.
     *
     * @param channel the channel about to be handed over
     * @throws IllegalStateException if this channel has already been handed over once
     */
    private static void requireNothingHandedOver(final @NotNull Channel channel) {
        if (!Boolean.TRUE.equals(channel.attr(HANDED_OVER).get())) {
            return;
        }
        throw new IllegalStateException("The channel " + channel + " has already been handed over once, "
                + "installing a handler at " + PipelineSlots.ENCRYPTION_HANDOVER + " - whatever the pipeline "
                + "holds under that name now, including nothing at all, if the handler renamed or removed "
                + "itself since. A connection is handed over once, and the handler that install put there "
                + "protects it for the rest of its life; a second one ahead of it would encrypt what the "
                + "first has already encrypted and decrypt what it has already decrypted, which nothing at "
                + "the other end is doing. Answer null from the stage at every boundary after the one it "
                + "hands over at.");
    }

    /**
     * Refuses a channel and a connection that do not speak to the same peer.
     *
     * <p>A handover edits the pipeline of the channel it is given, and the phase and peer address a
     * handover names come from the connection it is given; nothing before this checked that the two
     * were ever the same conversation. Passing a channel other than the one a connection was
     * installed on inserts a handler into the wrong channel's pipeline while the right one is refused
     * a handover it needed, which is the mistake this catches before either happens.
     *
     * @param channel    the channel about to be edited
     * @param connection the connection the boundary is being taken for
     * @throws IllegalArgumentException if the two report different peer addresses
     */
    private static void requireSameConnection(final @NotNull Channel channel,
                                              final @NotNull Connection connection) {
        final SocketAddress viaChannel = channel.remoteAddress();
        final SocketAddress viaConnection = connection.remoteAddress();
        if (Objects.equals(viaChannel, viaConnection)) {
            return;
        }
        throw new IllegalArgumentException("The channel and the connection handed over do not speak to the "
                + "same peer: " + viaChannel + " for the channel, " + viaConnection + " for the connection. "
                + "A handover edits the pipeline of the channel a connection actually speaks over - pass the "
                + "channel this connection was installed on.");
    }
}
