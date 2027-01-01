package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Decides what happens to the bytes a framing layer was still holding when encryption was switched
 * on: refused as plaintext the peer piggy-backed on the handover, or handed to the handler that is
 * now protecting the channel.
 *
 * <p>A late handover binds its switch point to a packet, so both ends know which byte is the last
 * plaintext one without agreeing on a moment in time. A peer that sends that packet and keeps
 * sending puts the rest on the wire before anything is protecting the channel, and both arrive in
 * one read: the frame decoder cumulates them all, hands the switch packet on, and whatever followed
 * is still waiting in its cumulation buffer when the handler that takes the channel over is
 * installed.
 *
 * <h2>What is refused</h2>
 *
 * <p>Where nothing is encrypting, those bytes were read in the clear and stay refused. Delivering
 * them afterwards would let the peer choose which packets of the encrypted side of a connection
 * travel unprotected, which is the whole of what binding a handover to a packet exists to prevent,
 * and it is the family of attacks in which a third party appends its own commands ahead of the
 * switch and has them treated as though they had arrived inside the protected channel. The
 * connection is refused with {@code AC3006}, the waiting bytes are discarded, and the frame decoder
 * itself is latched into its refused state so nothing made out of them is decoded afterwards.
 *
 * <h2>What is handed on</h2>
 *
 * <p>Where the handler this handover installed under the handover slot is itself a
 * {@link io.netty.handler.ssl.SslHandler} positioned ahead of the framing layer, the same bytes are
 * handed to it instead. A TLS initiator cannot wait: its {@code ClientHello} is written the moment
 * its handler is added, it is the first byte of the encrypted channel rather than data sent on the
 * plaintext one, and on the acceptor that record merges with the switch frame into one read whenever
 * the link merges the two writes. Refusing it would end a connection whose peer did exactly what the
 * protocol asks of it, intermittently and under load. So the waiting bytes leave this check as a
 * buffer of their own and are fired, as a complete read event of their own, from the head of the
 * pipeline, which is where the handler protecting the channel sits; nothing is decoded out of them
 * here and nothing above the protecting handler ever sees them as plaintext.
 *
 * <p>They are fired as a complete read event - {@link ChannelPipeline#fireChannelRead(Object)}
 * followed by {@link ChannelPipeline#fireChannelReadComplete()} - rather than only the first half of
 * one, because {@link io.netty.handler.ssl.SslHandler} defers flushing whatever it built out of an
 * inbound record to the read-complete half. A hand-on made from inside the framing layer's own
 * {@code channelRead} borrows the socket read's own eventual read-complete and would be flushed
 * either way, but this method is also documented to run from off that read entirely - from a
 * listener reached through {@code channel.eventLoop().execute(...)}, which every
 * {@code ORDERED_OFFLOAD} phase requires - and there the socket read that carried the switch has
 * already completed. Firing only the first half there would build a handshake flight that is never
 * flushed, and both ends would wait for a reply neither is going to send.
 *
 * <p>They are fired from the pipeline rather than passed towards the tail on purpose. An inbound
 * event travels head towards tail, and the handler that took the channel over was installed ahead of
 * the framing layer, so a hand-on aimed at the tail would carry the bytes away from it and into the
 * decoders that must never read a byte the peer sent for the protected channel.
 *
 * <p>What that handler makes of them is its own. Refusing them is the ordinary outcome - a first read
 * that is not a record is exactly what a peer piggy-backing plaintext produces - and it refuses them
 * in its own vocabulary, which this framework leaves alone rather than rewriting into a violation of
 * its own. The reason is written out on
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, and it is not that
 * the failure cannot be reached: it travels the pipeline like any other. What is a violation here is
 * what this check identified for itself, which is the whole packets behind the handover, and that is
 * the {@code AC3006} above.
 *
 * <h2>The decision is about this end, never about the bytes</h2>
 *
 * <p>What separates the two outcomes is what this handover installed, read out of the pipeline, and
 * it is never what the waiting bytes say. A check that recognized a hand-on by finding a TLS record
 * header at the front of the cumulation would be letting the peer decide whether the check applies
 * at all: anyone wanting ordinary piggy-backed plaintext waved through would only have to write those
 * three bytes in front of it. The bytes are not read, not parsed and not looked at.
 *
 * <p>A handler merely occupying the handover slot is not enough either. Every handover installs
 * something there before this check is reached, so "something was installed" exempts every
 * connection, the piggy-backed one included. Nor is any {@link io.netty.handler.ssl.SslHandler}
 * anywhere ahead of the frame decoder enough: a connection that was handed over to TLS once and,
 * later, handed over again to a handler that protects nothing still carries the first
 * {@link io.netty.handler.ssl.SslHandler} somewhere ahead of the frame decoder, and asking only
 * "is one there" would exempt the second handover's leftover bytes on the strength of a handler that
 * has nothing to do with them. What is asked is whether the handler occupying the handover slot
 * <em>this call is about</em> is itself an {@link io.netty.handler.ssl.SslHandler} positioned ahead
 * of the frame decoder - a narrower question than the one {@link EncryptionGate} asks of a phase that
 * requires a protected channel, which is right to ask about any protecting handler because a phase
 * boundary only cares whether the channel is protected now, not which handover protected it.
 *
 * <h2>What bounds the hand-on</h2>
 *
 * <p>Nothing new is allocated on the peer's word and no length is read here. What is handed on is
 * what the framing layer had already cumulated at the instant of the switch, and the frame decoder's
 * own maximum frame length bounds none of it: a frame is undecoded at that instant - that is the
 * whole mechanic this check exists for - so the length prefix the maximum is checked against has not
 * been read yet. What actually bounds it is the same two contributors {@link FrameDecoder}'s
 * cumulation buffer ever holds between two decodes: the one socket read that produced these bytes,
 * plus at most one earlier frame's worth still pending from a read before it, whatever the maximum
 * frame length is set to.
 *
 * <h2>What it asks, and when</h2>
 *
 * <p>It asks the frame decoder how many bytes it is holding, and it is worth nothing asked at any
 * other instant than the handover itself. {@link io.netty.handler.codec.ByteToMessageDecoder} hands
 * each frame through the pipeline before it decodes the next one out of the same read, so bytes for
 * a legitimate next frame are routinely sitting in the cumulation buffer at every phase boundary a
 * connection takes. What makes a non-empty cumulation a violation is not that it is non-empty but
 * that this is the instant encryption began: before it, waiting bytes are ordinary; after it, they
 * are decrypted and equally ordinary. Only the module that performed the handover knows that instant,
 * which is why this check is reached from there rather than run at every transition into a phase that
 * requires a protected channel - a check placed there would close ordinary connections whose next
 * frame happened to arrive in the same read as an unrelated later move.
 *
 * <p>It closes nothing and reads no channel. What it does do, on a violation and before it throws,
 * is discard what the frame decoder was holding and latch the decoder itself into its own refused
 * state through {@link FrameDecoder#discardCumulationAndRefuse()} - answering the question and
 * throwing on the wrong answer is not enough by itself, because {@link FrameDecoder} keeps running
 * after this method returns: {@link io.netty.handler.codec.ByteToMessageDecoder} re-runs decode over
 * a readable cumulation from its own {@code channelInputClosed} once the close this method's caller
 * is about to make completes, and fires a whole cumulation downstream as one raw read from
 * {@code handlerRemoved} if the decoder is removed instead. Stopping the connection itself still
 * belongs to the caller, which is the only one holding the channel.
 *
 * <h2>Buffers</h2>
 *
 * <p>On both outcomes the cumulation buffer stays where it is, owned and released by
 * {@link io.netty.handler.codec.ByteToMessageDecoder} as it always is. The refusal empties it in
 * place. The hand-on takes its readable bytes as a retained slice, which carries a reference of its
 * own and is released by whichever handler it was fired to, exactly as a decoded frame is; the
 * decoder is left with nothing readable either way.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No state of its own, so it is safe to call from anywhere. The cumulation buffer is not: this
 * belongs on the channel's own event loop, which is where a handover already runs.
 *
 * {@snippet lang=java :
 * // On the connection's own event loop, immediately after the handler that protects the channel
 * // has been put in the pipeline, under PipelineSlots.ENCRYPTION_HANDOVER, and before anything
 * // else is read.
 * CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
 *         PipelineSlots.ENCRYPTION_HANDOVER);
 *
 * // Refused with AC3006 when the peer sent more in the clear than the packet the switch was bound
 * // to. What was waiting is discarded rather than decoded, and the caller closes the connection.
 * // Frames the packet dispatcher held back after the switch packet refuse it too, undelivered
 * // (the four-argument form). A call made after the read that carried the switch packet is
 * // refused when the most recent read that produced a frame produced more than one.
 *
 * // Handed to the SslHandler instead, and nothing is thrown, when that handler is what this
 * // handover installed at PipelineSlots.ENCRYPTION_HANDOVER: the waiting bytes are the peer's
 * // first TLS record, not plaintext. What that handler makes of them afterwards is its own
 * // affair - this call has already returned.
 * }
 *
 * @author Erik Pförtner
 * @see FrameDecoder
 * @since 0.1.0
 */
public final class CumulationCheck {

    /**
     * Prevents instantiation.
     *
     * <p>The check is one question asked of a pipeline; an instance would hold nothing, and per
     * connection there is nothing to remember - the answer is only ever wanted once.
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(CumulationCheck.class);

    /**
     * The phases a handover out of an undeclared clear phase has already been reported for, by name
     * and per protocol, so that each is reported once per protocol and virtual machine rather than
     * once per connection. Keyed weakly by the protocol, so a protocol that is no longer used takes its
     * entries with it; two protocols that are equal count as one.
     */
    private static final Map<Protocol, Set<String>> REPORTED_PHASES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private CumulationCheck() {
    }

    /**
     * Refuses the connection behind the given pipeline if the frame decoder installed under the
     * given slot is holding bytes and the handler this handover installed under the handover slot is
     * not protecting the channel, and hands those bytes to that handler instead where it is.
     *
     * <p>The frame decoder is found under the named slot rather than by type, so a pipeline that
     * happens to carry a second decoder somewhere else - a user handler added under its own name,
     * which nothing before an install refuses - cannot stand in for the one this framework's own
     * install put in place: only the handler actually installed at {@code frameDecoderSlot}, which
     * for every real call site is {@code PipelineSlots.FRAME_DECODER}, is ever asked. Whatever is
     * found there is matched against {@link FrameDecoder} with {@code instanceof} rather than cast,
     * so a stand-in a test wires under that name is read as "nothing this framework installed"
     * instead of throwing {@link ClassCastException} - one of the exceptions a decoder path must
     * never surface. A pipeline holding no handler under that slot at all has cumulated nothing this
     * framework read, and returns from here without an answer being invented for it, which is the
     * case for a handover made before a protocol is installed and there is no framing layer yet.
     *
     * <p>Where the handler installed under {@code encryptionHandoverSlot} - the handler this
     * particular handover installed, and no other handler anywhere else in the pipeline - is itself
     * an {@link io.netty.handler.ssl.SslHandler} positioned ahead of the frame decoder, the waiting
     * bytes are the beginning of the protected channel rather than plaintext, and they are fired as a
     * complete read event from the head of the pipeline so that they reach it. Nothing is thrown and
     * nothing is decoded here, and this call does not end the connection on this branch - what
     * happens to the bytes afterwards is between the peer and the handler that now owns them; bytes
     * that are not a record it accepts end the connection through whatever failure that handler
     * itself raises, not this one. The choice between the two branches is made on that one handler
     * alone and never on what the waiting bytes contain.
     *
     * <p>Otherwise the bytes are discarded and the decoder itself is latched into its refused state
     * through {@link FrameDecoder#discardCumulationAndRefuse()} before this method throws - see that
     * method's own documentation for why leaving them in place would not be enough. Nothing is
     * decoded and nothing reaches whatever this framework would otherwise have handed it to.
     *
     * <p>A call made after the read that carried the switch packet has ended - from a task on the
     * event loop rather than from inside the dispatch of that packet - first asks how many frames
     * the most recent read that produced a frame produced, and refuses the connection the same way
     * if it produced more than one, whatever is still waiting and whatever handler took the channel
     * over. That is the read that carried the switch packet only if nothing produced a frame since;
     * after a later read with a single frame the count is one and protects nothing. By then the frames
     * behind the switch packet have already been passed on, so the cumulation cannot show them, and
     * bytes still waiting there do not prove that the switch packet was the last frame of its read.
     * A call made during that read does not ask this: frames ahead of the switch packet in the same
     * read are ordinary, and what came behind it is still waiting. Neither does a call made by the
     * listener of a packet the dispatcher had held back and passes on after the read: what came behind
     * that packet is still held back or still waiting, and the four-argument method refuses the
     * first.
     *
     * @param pipeline              the pipeline of the channel encryption has just been switched on for
     * @param frameDecoderSlot      the name of the pipeline slot the frame decoder is installed under,
     *                              which is {@code PipelineSlots.FRAME_DECODER} at every real call
     *                              site; this package may not name that constant, so the caller names
     *                              the slot instead
     * @param encryptionHandoverSlot the name of the pipeline slot this handover installed its handler
     *                              under, which is {@code PipelineSlots.ENCRYPTION_HANDOVER} at every
     *                              real call site; this package may not name that constant either, so
     *                              the caller names this slot too
     * @throws NullPointerException       if any argument is {@code null}
     * @throws ProtocolViolationException {@code AC3006}, if the frame decoder under that slot is
     *                                    holding bytes that arrived before the handover and the
     *                                    handler installed under {@code encryptionHandoverSlot} is not
     *                                    protecting the channel, or if this call is made after the
     *                                    read that carried the switch packet and the most recent read
     *                                    that produced a frame produced more than one - the bytes are discarded and the
     *                                    decoder refused before this throws, because this end cannot
     *                                    tell which of them the peer meant for the plaintext side
     */
    public static void requireAnEmptyCumulation(final @NotNull ChannelPipeline pipeline,
                                                final @NotNull String frameDecoderSlot,
                                                final @NotNull String encryptionHandoverSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        Objects.requireNonNull(encryptionHandoverSlot, "encryptionHandoverSlot");
        check(pipeline, frameDecoderSlot, encryptionHandoverSlot, null);
    }

    /**
     * Makes the same check as {@link #requireAnEmptyCumulation(ChannelPipeline, String, String)}, and
     * first asks the packet dispatcher installed under the given slot for frames it held back.
     *
     * <p>Where the phase the connection is leaving holds frames back until a listener's queued tasks
     * have run - a plaintext phase with a declared transition into an encrypted one, see
     * {@code ReadPause} - every frame the peer sent after the packet the handover is bound to is
     * still with the dispatcher, undelivered, when the handover runs during the read or from a task
     * the listener queued before it returned. A handover made later finds them passed on already.
     * Any such frame refuses the connection
     * with {@code AC3006}, and the frames are discarded without reaching a listener. A call made
     * after the read is then asked for the count of frames in the read as well, exactly as by the
     * three-argument method: holding back cannot tell a handover queued by the switch packet's own
     * listener from a later one, so frames bundled ahead of the switch packet are accepted only from
     * a call made in the listener of the switch packet itself - during the read, or, where the
     * dispatcher had held the switch packet back, while it passes that packet on. In the second case
     * frames still held back refuse the connection whatever phase it is in.
     *
     * <p>Last, a call made from a task is asked whether anything binds it to a packet. It is bound
     * while the connection is paused behind the packet whose listener was called last - the pause of
     * a phase that holds frames back, which lasts until the event loop has run what that listener
     * queued, or the pause of a move into such a phase that another thread asked for - and before the
     * connection has handled any packet. A call made from a task outside that, in a phase read in the
     * clear, is refused with {@code AC3006} whatever the peer sent: reading went on behind the packet
     * it was meant for, or was never stopped for it, so what the peer sent behind that packet was
     * handled in the clear, or would have been. That is every handover made from a task in a phase
     * that holds nothing back, and every handover made after the pause of its packet has ended.
     *
     * <p>Where no dispatcher is installed under the slot, this is exactly the check of the
     * three-argument method.
     *
     * @param pipeline               the pipeline of the channel encryption has just been switched on for
     * @param frameDecoderSlot       the name of the pipeline slot the frame decoder is installed under
     * @param encryptionHandoverSlot the name of the pipeline slot this handover installed its handler under
     * @param packetDispatcherSlot   the name of the pipeline slot the packet dispatcher is installed
     *                               under, which is {@code PipelineSlots.PACKET_DISPATCHER} at every real
     *                               call site
     * @throws NullPointerException       if any argument is {@code null}
     * @throws ProtocolViolationException {@code AC3006}, if the dispatcher held back a frame, if the
     *                                    call is made from a task that nothing binds to a packet, or
     *                                    for any reason the three-argument method gives
     * @since 0.1.2
     */
    public static void requireAnEmptyCumulation(final @NotNull ChannelPipeline pipeline,
                                                final @NotNull String frameDecoderSlot,
                                                final @NotNull String encryptionHandoverSlot,
                                                final @NotNull String packetDispatcherSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        Objects.requireNonNull(encryptionHandoverSlot, "encryptionHandoverSlot");
        Objects.requireNonNull(packetDispatcherSlot, "packetDispatcherSlot");
        check(pipeline, frameDecoderSlot, encryptionHandoverSlot,
                pipeline.get(packetDispatcherSlot) instanceof final PacketDispatcher dispatcher ? dispatcher : null);
    }

    /**
     * Refuses, at an uninstall, what the framing layer still holds when a handler reading TLS records
     * was put ahead of the frame decoder after the install and without a handover's check: the frames
     * the dispatcher holds back and the bytes the frame decoder has not framed yet. Both arrived in the
     * clear before that handler existed, and passed on to the handlers behind the framework's own they
     * would read as though they had come through TLS. They are discarded, both handlers are latched
     * into their refused state, and the violation is returned for the caller to report and close on.
     *
     * @param pipeline            the connection's pipeline, with the framework's handlers still in it
     * @param frameDecoderSlot    the slot the frame decoder is installed under
     * @param packetDispatcherSlot the slot the packet dispatcher is installed under
     * @return the violation to report, or {@code null} if nothing is held or no such handler is in place
     * @throws NullPointerException if an argument is {@code null}
     * @since 0.1.2
     */
    public static @Nullable ProtocolViolationException refuseWhatArrivedBeforeALaterTlsHandler(
            final @NotNull ChannelPipeline pipeline, final @NotNull String frameDecoderSlot,
            final @NotNull String packetDispatcherSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        Objects.requireNonNull(packetDispatcherSlot, "packetDispatcherSlot");
        if (!(pipeline.get(packetDispatcherSlot) instanceof final PacketDispatcher dispatcher)
                || !dispatcher.hasAnUntrustedTlsHandlerAheadOfFraming(pipeline, frameDecoderSlot)) {
            return null;
        }
        final FrameDecoder decoder = pipeline.get(frameDecoderSlot) instanceof final FrameDecoder found
                ? found : null;
        final int held = dispatcher.heldFrames();
        final int waiting = decoder == null ? 0 : decoder.cumulatedBytes();
        if (held == 0 && waiting == 0) {
            return null;
        }
        dispatcher.refuseHeldFrames();
        if (decoder != null) {
            decoder.discardCumulationAndRefuse();
        }
        return new ProtocolViolationException(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER,
                "The connection was uninstalled behind a TLS handler added in front of the framing layer, "
                        + "while it still held " + held + " packet(s) and " + waiting + " byte(s) that arrived "
                        + "in the clear before that handler. They are discarded rather than passed on as "
                        + "though they had come through TLS. To start TLS, hand over with CryptoInstaller, "
                        + "or have the peer wait for this end's answer before it starts the handshake.");
    }

    /**
     * Warns, once per protocol, phase name and virtual machine, that an encryption handover was made out of a
     * plaintext phase none of whose declared transitions leads into an encrypted phase.
     *
     * <p>Such a handover is allowed: the framework cannot tell from the protocol alone whether the
     * phase that follows is meant to be protected. But only a declared transition into an encrypted
     * phase makes the dispatcher hold back the frames behind the packet a handover is bound to, so
     * here a frame the peer sent too early still reaches the listener before this check refuses the
     * connection. The warning names the phase so that the declaration can be added.
     *
     * @param dispatcher the dispatcher of the connection being handed over
     */
    private static void reportAnUndeclaredHandoverOnce(final @NotNull PacketDispatcher dispatcher) {
        final String phase = dispatcher.phase().toString();
        final boolean first;
        synchronized (REPORTED_PHASES) {
            first = REPORTED_PHASES.computeIfAbsent(dispatcher.protocol(), unused -> new HashSet<>()).add(phase);
        }
        if (first) {
            LOGGER.warn("[{}] An encryption handover was made in the plaintext phase '{}', but none of "
                    + "that phase's declared transitions leads into a phase declared ENCRYPTED. Nothing is "
                    + "held back in such a phase, so a handover made there after the listener of a packet "
                    + "has returned is refused; only one made in a listener on the event loop goes ahead. "
                    + "Declare the phase that follows with SecurityLevel.ENCRYPTED and the transition into "
                    + "it, so that a handover the listener queues is accepted and what the peer sends "
                    + "behind its packet is held back. Reported once per protocol and phase.",
                    Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id(), phase);
        }
    }

    /**
     * Warns, once per protocol, pair of phase names and virtual machine, that an encryption handover
     * was made in a plaintext phase that holds frames back, but which the connection entered outside
     * the listener of a packet, out of a plaintext phase none of whose declared transitions leads into
     * an encrypted phase, and in which no packet has been handled since.
     *
     * <p>The packet such a handover is bound to was handled in the earlier phase, where nothing is
     * held back: the listener of that packet queued a task, and the task entered the phase and handed
     * over. The frames the peer sent behind that packet were delivered while the task waited. In
     * substance this is the handover out of an undeclared phase that
     * {@link #reportAnUndeclaredHandoverOnce(PacketDispatcher)} reports, with the phase change moved
     * into the task, and it is judged the same way: allowed, refused only by the count of frames in
     * the most recent read, and reported. A listener that enters the phase itself before it returns
     * is not reported: the dispatcher holds the frames behind its packet back from that moment.
     *
     * @param dispatcher the dispatcher of the connection being handed over
     * @param left       the phase the connection was in before it entered the one it is handed over in
     */
    private static void reportAHandoverInAPhaseEnteredByATaskOnce(final @NotNull PacketDispatcher dispatcher,
                                                                  final @NotNull PhaseId left) {
        final String phase = dispatcher.phase().name();
        final boolean first;
        synchronized (REPORTED_PHASES) {
            first = REPORTED_PHASES.computeIfAbsent(dispatcher.protocol(), unused -> new HashSet<>())
                    .add(left.name() + " -> " + phase);
        }
        if (first) {
            LOGGER.warn("[{}] An encryption handover was made in the plaintext phase '{}' before any packet "
                    + "was handled in it. The connection was moved there out of the phase '{}' outside the "
                    + "listener of a packet, and none of the declared transitions of '{}' leads into a phase "
                    + "declared ENCRYPTED. The packet the handover is bound to was therefore handled in '{}', "
                    + "where nothing is held back, and the handover is refused. Enter '{}' in the listener of "
                    + "that packet, before it returns, or declare a transition from '{}' into the phase "
                    + "declared ENCRYPTED, so that what the peer sends behind that packet is held back. "
                    + "Reported once per protocol and pair of phases.",
                    Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id(), phase, left.name(), left.name(),
                    left.name(), phase, left.name());
        }
    }

    /**
     * Answers whether a handover asked about now is made where nothing binds it to a packet: in a
     * phase read in the clear, after packets were handled, from a task rather than from the listener
     * of a packet, and not while the connection is paused behind the packet whose listener was called
     * last.
     *
     * @param decoder    the frame decoder of the connection
     * @param dispatcher the dispatcher of the connection
     * @return {@code true} if such a handover must be refused
     */
    private static boolean isMadeOutsideTheWindowOfAPacket(final @NotNull FrameDecoder decoder,
                                                           final @NotNull PacketDispatcher dispatcher) {
        return dispatcher.readsInTheClear() && !decoder.isDeliveringARead()
                && !dispatcher.isDeliveringAHeldFrame() && !dispatcher.hasDispatchedNothing()
                && !dispatcher.isInsideTheWindowOfAPacket();
    }

    // Every refusal discards what the dispatcher holds back or took back from the offload thread, so
    // that nothing of it is passed on once the pause ends, whether or not the channel is still open
    // by then and whatever the phase declared about delivery after close.
    private static void discardWhatIsHeldBack(final @Nullable PacketDispatcher dispatcher) {
        if (dispatcher != null) {
            dispatcher.refuseHeldFrames();
        }
    }

    private static void check(final @NotNull ChannelPipeline pipeline,
                              final @NotNull String frameDecoderSlot,
                              final @NotNull String encryptionHandoverSlot,
                              final @Nullable PacketDispatcher dispatcher) {
        final ChannelHandler handler = pipeline.get(frameDecoderSlot);
        if (!(handler instanceof final FrameDecoder decoder)) {
            return;
        }
        final int waiting = decoder.cumulatedBytes();
        final boolean holdsBack = dispatcher != null && dispatcher.holdsFramesBackForAHandover();
        if (dispatcher != null && dispatcher.isAClearPhaseWithoutAnEncryptedNextPhase()) {
            reportAnUndeclaredHandoverOnce(dispatcher);
        } else if (dispatcher != null && !decoder.isDeliveringARead() && !dispatcher.isDeliveringAHeldFrame()) {
            // Made from a task, in a phase that holds frames back. If a task also entered that phase,
            // and no packet was handled in it since, the packet this handover is bound to was handled
            // in the phase before it, where nothing was held back.
            final PhaseId left = dispatcher.unheldPhaseThisPhaseWasEnteredFrom();
            if (left != null) {
                reportAHandoverInAPhaseEnteredByATaskOnce(dispatcher, left);
            }
        }
        // Whether this call is made by the listener of a packet that was held back and is being passed
        // on now, from a task, after the read that carried it. It is then made in the listener of the
        // packet the handover is bound to, exactly as a call during the read is, and judged the same
        // way: every frame the peer sent behind that packet is still held back - the dispatcher holds
        // every frame that arrives while one is held - or still waiting in the cumulation.
        final boolean inTheListenerOfAHeldPacket = dispatcher != null && dispatcher.isDeliveringAHeldFrame();
        if (dispatcher != null && (holdsBack || inTheListenerOfAHeldPacket) && dispatcher.heldFrames() > 0) {
            final int heldBack = dispatcher.heldFrames();
            dispatcher.refuseHeldFrames();
            decoder.discardCumulationAndRefuse();
            throw new ProtocolViolationException(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER,
                    "The peer sent " + heldBack + " further packet(s) after the packet this connection's "
                            + "encryption handover was bound to, before the channel was taken over. They "
                            + "were held back and are discarded without being delivered. Send the packet "
                            + "the handover is bound to, then wait for this end to answer over the "
                            + "protected channel before sending anything else.");
        }
        if (!decoder.isDeliveringARead() && !inTheListenerOfAHeldPacket) {
            // Asked of every handover made after the read, also in a phase that holds frames back.
            // Holding back keeps what came behind the switch packet from a listener - the check
            // above refuses it undelivered - but it cannot tell a handover queued by the switch
            // packet's own listener from a late one that happens to run while the pause of a later
            // packet is open: the state of the dispatcher is the same. So frames the peer bundled
            // ahead of the switch packet are accepted only during the read, from the listener itself.
            //
            // A handover deferred to the event loop, which this method's own documentation endorses
            // and which a listener of an offloaded phase has no alternative to, runs after the read
            // that carried its own packet has ended, and by then the framing layer's loop has handed
            // on every further frame the coalesced bytes formed. What is still waiting no longer
            // shows them: it is empty, or it holds the first bytes of a record that do not make a
            // frame yet - and those could be the start of a genuine ClientHello that followed further
            // plaintext frames in the same read, which the branch for a TLS handler below would
            // otherwise hand on without a word about the frames already passed on.
            //
            // What tells them apart is how many frames came out of that read, and it is asked first,
            // whatever is waiting. One is a peer that sent the packet the handover is bound to and
            // nothing more. More than one is a peer that coalesced, and those extra frames have
            // already gone to the application in the clear, so this is reported with the same code
            // and for the same reason as bytes caught still waiting - the difference is only how late
            // the handover asked.
            //
            // During the read the count is not asked: it counts every frame handed on so far, and a
            // switch packet that came behind other frames of the same read is ordinary. What followed
            // the switch packet is then still in the cumulation, and the checks below see it.
            //
            // Nor is it asked of a call made by the listener of a packet that was held back. That
            // packet is passed on from a task, after its read, because the listener of a packet ahead
            // of it queued a task or another thread used the event loop meanwhile - which the peer
            // neither causes nor sees. The count would refuse a peer that sent a packet and the switch
            // packet together and then waited, depending on the load of the event loop. What followed
            // the switch packet is still held back or still in the cumulation: the check above has
            // refused the first, and the checks below see the second. Only the synchronous dispatch of
            // the held frame counts; a handover its listener queues is a task and is asked the count.
            final int frames = decoder.framesInTheRead();
            if (frames > 1) {
                decoder.discardCumulationAndRefuse();
                discardWhatIsHeldBack(dispatcher);
                throw new ProtocolViolationException(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER,
                        "The peer sent " + (frames - 1) + " further packet(s) in the same read as the "
                                + "packet this connection's encryption handover was bound to, and "
                                + "this handover was made after that read had been delivered, so "
                                + "they were framed and passed on in the clear before the channel "
                                + "was taken over. Send the packet the handover is bound to, then "
                                + "wait for this end to answer over the protected channel before "
                                + "sending anything else.");
            }
        }
        if (dispatcher != null && isMadeOutsideTheWindowOfAPacket(decoder, dispatcher)) {
            // Made from a task, after packets were handled, and not while the connection is paused
            // behind the packet whose listener ran last. Reading has gone on since that packet, or
            // was never stopped for it: whatever the peer sent behind it has been handled in the
            // clear, or would have been had it sent anything. Nothing here can tell which packet this
            // handover was meant for, so it is refused whether or not the peer sent more - the same
            // bytes from the peer are then judged the same way in every run.
            decoder.discardCumulationAndRefuse();
            dispatcher.refuseHeldFrames();
            throw new ProtocolViolationException(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER,
                    "This connection's encryption handover was made in the phase '" + dispatcher.phase().name()
                            + "' after packets had been handled, outside the listener of a packet and not "
                            + "while reading was paused behind one. Packets the peer sends behind the packet "
                            + "the handover is meant for are then handled in the clear before the channel is "
                            + "taken over, so the handover is refused. Make the handover in the listener of "
                            + "that packet, or queue it on the event loop before that listener returns, in a "
                            + "plaintext phase with a declared transition into a phase declared ENCRYPTED.");
        }
        if (waiting == 0) {
            return;
        }
        if (EncryptionGate.handlerAtHandoverSlotProtects(pipeline, encryptionHandoverSlot, frameDecoderSlot)) {
            final ByteBuf handedOn = decoder.takeCumulation();
            pipeline.fireChannelRead(handedOn);
            pipeline.fireChannelReadComplete();
            return;
        }
        decoder.discardCumulationAndRefuse();
        discardWhatIsHeldBack(dispatcher);
        throw new ProtocolViolationException(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER,
                "The peer sent " + waiting + " byte(s) after the packet this connection's encryption "
                        + "handover was bound to, and they were already waiting in the frame decoder "
                        + "when the channel was taken over, so they traveled in the clear. Send the "
                        + "packet the handover is bound to, then wait for this end to answer over the "
                        + "protected channel before sending anything else.");
    }
}
