package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.ssl.OptionalSslHandler;
import io.netty.handler.ssl.SslClientHelloHandler;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Refuses to move a connection into a phase that requires an encrypted channel while nothing is
 * encrypting it.
 *
 * <p>A phase declares what it requires of the channel underneath it with a
 * {@link SecurityLevel}, and a definition is already checked for one thing that requirement settles:
 * a transition into a phase requiring less than the phase it is left from is refused when the
 * protocol is built, as {@code AC1018}. That check is about a graph. This one is about a connection,
 * and the two are independent - a definition whose every transition steps upward or sideways can
 * still be driven into an encrypted phase before anything has encrypted the channel, because when a
 * handover happens is a property of the connection and of nothing the definition wrote down.
 *
 * <h2>What it asks, and who it asks</h2>
 *
 * <p>It asks the pipeline. A channel is protected when a handler that protects it is installed
 * ahead of the framing layer, so the question is answered by looking for one there rather than by
 * consulting whatever configured the connection: a stage that was asked for a handler and never
 * returned one, a handover that was scheduled and has not run, and a listener that moved the
 * connection on one packet early all leave the same pipeline behind, and it is the pipeline the next
 * packet actually travels through.
 *
 * <p>What it recognizes is Netty's own {@link SslHandler}, which is the handler this framework's
 * documented path for encryption installs: this framework decides where in a connection's life
 * encryption begins and an audited implementation decides how it works. It does not name anything
 * from the module where that decision is configured, and it does not learn which stage produced the
 * handler or what the handler does - a handler that has taken the channel over is what a phase's
 * requirement is about, and the type of it is the whole of what is read today. Recognizing this one
 * concrete type is an interim shape rather than a settled one - a stage is free to answer with
 * something that only installs an {@link SslHandler} later, such as Netty's own SNI-dispatching
 * handler, and this gate cannot yet tell that shape from one that never will; narrowing what a
 * handover may answer with, or giving the engine a mark that does not name a type at all, is the
 * next unit's to build.
 *
 * <p>Presence alone is not enough: an {@link SslHandler} sitting behind the frame decoder decrypts
 * nothing the decoder reads, because bytes reach the decoder before they reach a handler installed
 * after it. So the question is not only whether one is in the pipeline but whether it precedes the
 * frame decoder - the caller names that slot, since this package may not name the constant the slot
 * is published under (see {@link #requireAProtectedChannel(ChannelPipeline, Protocol, PhaseId, String)}).
 *
 * <p>It reads presence rather than handshake state. An {@link SslHandler} in the pipeline is what
 * decides that plaintext no longer reaches the wire: it queues a write made before its handshake has
 * finished and sends it encrypted afterwards, and it hands nothing inbound onward until it has
 * decrypted it. A gate that also demanded a completed handshake would refuse the connection during
 * the window in which the handler is already doing its job.
 *
 * <h2>There is no way to switch it off</h2>
 *
 * <p>No configuration key, no system property, no environment variable and no constructor argument.
 * The level it enforces is read from the {@link Protocol} the connection was installed with rather
 * than passed in beside it, so there is no argument a caller could weaken. A gate with an off switch
 * is a gate that is off in whichever deployment set the switch, and this one is meant to hold for
 * the deployment nobody reviewed.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No state of its own, so it is safe to call from anywhere. A pipeline is not: this belongs on
 * the channel's own event loop, which is where the phase switch that calls it already runs.
 *
 * {@snippet lang=java :
 * // On the connection's own event loop, before any of the copies of the phase is moved. A phase
 * // requiring SecurityLevel.PLAINTEXT returns from this without looking at the pipeline at all.
 * EncryptionGate.requireAProtectedChannel(
 *         channel.pipeline(), protocol, PhaseId.of("play"), PipelineSlots.FRAME_DECODER);
 *
 * // Refused with AC3004 when nothing ahead of that slot in the pipeline is protecting the channel,
 * // and the message names the phase, what it requires and what to do instead.
 * }
 *
 * @author Erik Pförtner
 * @see SecurityLevel
 * @since 0.1.0
 */
public final class EncryptionGate {

    /**
     * Prevents instantiation.
     *
     * <p>The gate is one question asked of a pipeline; an instance would hold nothing, and a field
     * on one would be somewhere to put the switch this class does not have.
     */
    private EncryptionGate() {
    }

    /**
     * Refuses the given phase unless the channel behind the pipeline is encrypted, and does nothing
     * when the phase requires nothing.
     *
     * <p>Called before a connection is moved rather than after, so a refusal leaves the connection
     * exactly where it was and no packet of the phase being entered is ever read or written in the
     * clear.
     *
     * <p>The refusal is a {@link PhaseBoundaryRefusedException} rather than either of this
     * framework's two error families, which is what the phase switch beside it already raises,
     * uncoded, for a transition the definition never declared: the peer has done nothing wrong and
     * the definition may be perfectly good, and what is wrong is that this connection is not in a
     * position to take the move it was asked for. It names {@code AC3004}, so the reason a
     * connection closed is one searchable token rather than prose.
     *
     * @param pipeline        the pipeline of the channel the connection speaks over
     * @param protocol        the definition the connection speaks, which is where the level a phase
     *                        requires lives
     * @param entering        the phase the connection is being moved into
     * @param frameDecoderSlot the name of the pipeline slot the frame decoder is installed under,
     *                        which is {@code PipelineSlots.FRAME_DECODER} at every real call site;
     *                        this package may not name that constant, so the caller names the slot
     *                        instead - a protecting handler ahead of it opens the gate, one behind it
     *                        or absent from the pipeline entirely does not
     * @throws NullPointerException     if any argument is {@code null}
     * @throws PhaseBoundaryRefusedException {@code AC3004}, if the phase requires an encrypted
     *                                  channel and no handler ahead of {@code frameDecoderSlot} in
     *                                  the pipeline is protecting it - complete the handover before
     *                                  moving the connection on, or declare the phase with the level
     *                                  the channel actually has
     * @throws IllegalArgumentException if the protocol declares no such phase
     */
    public static void requireAProtectedChannel(final @NotNull ChannelPipeline pipeline,
                                                final @NotNull Protocol protocol,
                                                final @NotNull PhaseId entering,
                                                final @NotNull String frameDecoderSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(entering, "entering");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        final SecurityLevel required = protocol.securityLevel(entering);
        if (!required.isAtLeast(SecurityLevel.ENCRYPTED) || protectsAheadOfFraming(pipeline, frameDecoderSlot)) {
            return;
        }
        throw new PhaseBoundaryRefusedException(Diagnostics.PHASE_REQUIRES_A_PROTECTED_CHANNEL,
                Diagnostics.PHASE_REQUIRES_A_PROTECTED_CHANNEL.id()
                + ": phase \"" + entering.name() + "\" requires a channel that is " + required
                + " and nothing ahead of the frame decoder in this connection's pipeline is "
                + "protecting it, so entering that phase would read and write its packets in the "
                + "clear. Complete the encryption handover before moving the connection into \""
                + entering.name() + "\" - the packet that ends the phase before it is sent, the "
                + "handover follows it, and only then does the connection enter this one - or "
                + "declare \"" + entering.name() + "\" with the level this channel actually has.");
    }

    /**
     * Returns whether an {@link SslHandler} is installed ahead of the named frame decoder slot.
     *
     * <p>Absent from the pipeline entirely, or present only behind that slot, both answer
     * {@code false}: bytes reach the frame decoder before they reach a handler installed after it,
     * so a handler back there decrypts nothing the decoder itself reads. A pipeline that carries no
     * handler under {@code frameDecoderSlot} at all - true of every direct call this class's own
     * tests make against a bare pipeline - answers {@code true} on presence alone, because there is
     * no framing layer in that pipeline for a position to be relative to.
     *
     * <p>Package-private rather than private because {@link CumulationCheck} asks the same question
     * of the same pipeline at the instant of a handover, and one definition of "protecting ahead of
     * framing" is what keeps a phase boundary and a handover from disagreeing about whether a
     * channel is protected.
     *
     * @param pipeline        the pipeline being asked about
     * @param frameDecoderSlot the slot the frame decoder is installed under, if it is installed at all
     * @return whether a handler protecting the channel is positioned where it can protect the frames
     *         the frame decoder reads
     */
    static boolean protectsAheadOfFraming(final @NotNull ChannelPipeline pipeline,
                                          final @NotNull String frameDecoderSlot) {
        final ChannelHandlerContext ssl = pipeline.context(SslHandler.class);
        if (ssl == null) {
            return false;
        }
        final ChannelHandlerContext frameDecoder = pipeline.context(frameDecoderSlot);
        if (frameDecoder == null) {
            return true;
        }
        final List<String> names = pipeline.names();
        return names.indexOf(ssl.name()) < names.indexOf(frameDecoder.name());
    }

    /**
     * Returns whether the pipeline, before a protocol is installed into it, already holds a handler
     * that refuses anything which is not a TLS record - an {@link SslHandler}, or the
     * {@code SslClientHelloHandler} a {@code SniHandler} is built on.
     *
     * <p>Asked by the install, which adds the framing layer behind everything the pipeline already
     * holds, so any such handler is ahead of it and every frame the connection will ever exchange
     * travels protected. That is a connection encrypted from its first byte, and it has no
     * plaintext prologue to record. {@code OptionalSslHandler} does not count, for the reason given
     * under {@link #handlerAtHandoverSlotProtects}: it lets a peer that starts no TLS go on in the
     * clear.
     *
     * @param pipeline the pipeline of a channel no protocol has been installed into yet
     * @return whether a handler in it refuses anything that is not a TLS record
     * @throws NullPointerException if the pipeline is {@code null}
     */
    public static boolean protectedBeforeInstall(final @NotNull ChannelPipeline pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        for (final Map.Entry<String, ChannelHandler> entry : pipeline) {
            if (refusesAnythingThatIsNotATlsRecord(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether a handler that refuses anything which is not a TLS record - an
     * {@link SslHandler}, or an {@code SslClientHelloHandler} such as {@code SniHandler} - is ahead of
     * the frame decoder right now.
     *
     * <p>Asked by the frame decoder when the first bytes reach it. Bytes that reach it behind such a
     * handler came out of that handler, so they came through TLS. {@code OptionalSslHandler} does not
     * count, for the reason given under {@link #handlerAtHandoverSlotProtects}; by the time bytes
     * reach the frame decoder it has left the pipeline anyway, replaced by an {@link SslHandler} for
     * a peer that started TLS and by nothing for a peer that did not.
     *
     * @param pipeline         the pipeline being asked about
     * @param frameDecoderSlot the slot the frame decoder is installed under
     * @return whether a handler ahead of that slot refuses anything that is not a TLS record
     * @throws NullPointerException if an argument is {@code null}
     * @since 0.1.3
     */
    static boolean refusesPlaintextAheadOf(final @NotNull ChannelPipeline pipeline,
                                           final @NotNull String frameDecoderSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        for (final Map.Entry<String, ChannelHandler> entry : pipeline) {
            if (entry.getKey().equals(frameDecoderSlot)) {
                return false;
            }
            if (refusesAnythingThatIsNotATlsRecord(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the handlers ahead of the frame decoder that read TLS records - an {@link SslHandler},
     * an {@code SslClientHelloHandler} such as {@code SniHandler}, or an {@code OptionalSslHandler} -
     * in pipeline order.
     *
     * <p>Wider than {@link #protectedBeforeInstall(ChannelPipeline)} on purpose: it answers which
     * handlers would make bytes passed on behind them look as though they had come through TLS, and
     * {@code OptionalSslHandler} is one of those as soon as the peer starts a handshake.
     *
     * @param pipeline         the pipeline being asked about
     * @param frameDecoderSlot the slot the frame decoder is installed under; with no frame decoder
     *                         installed, every such handler in the pipeline counts
     * @return the handlers that read TLS records ahead of the frame decoder, possibly none
     * @throws NullPointerException if an argument is {@code null}
     * @since 0.1.2
     */
    public static @NotNull List<ChannelHandler> tlsHandlersAheadOf(final @NotNull ChannelPipeline pipeline,
                                                                  final @NotNull String frameDecoderSlot) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(frameDecoderSlot, "frameDecoderSlot");
        final List<ChannelHandler> found = new ArrayList<>();
        for (final Map.Entry<String, ChannelHandler> entry : pipeline) {
            if (entry.getKey().equals(frameDecoderSlot)) {
                break;
            }
            final ChannelHandler handler = entry.getValue();
            if (refusesAnythingThatIsNotATlsRecord(handler) || handler instanceof OptionalSslHandler) {
                found.add(handler);
            }
        }
        return found;
    }

    /**
     * Returns whether the handler occupying the named handover slot - the one a specific handover
     * installed, never any other handler that happens to sit in the pipeline - is an
     * {@link SslHandler} positioned ahead of the frame decoder.
     *
     * <p>What counts as protecting is a handler that refuses anything which is not a TLS record,
     * not a handler that might install TLS later. {@link SslHandler} is one.
     * {@code SslClientHelloHandler} is the other, and it is what {@code SniHandler} is built on: it
     * reads the client's first record to choose a context, and refuses a first record that is not
     * one. Handing a coalesced {@code ClientHello} to either is safe, because neither can be talked
     * into treating those bytes as anything but the beginning of a handshake.
     *
     * <p>{@code OptionalSslHandler} is deliberately not one of them, although it is the third
     * handler Netty ships for this job and it does install an {@link SslHandler} when the peer
     * starts TLS. Its whole purpose is to continue in the clear when the peer does not - measured
     * against netty-handler 4.2.17, it carries {@code handleNonSsl} and names no
     * {@code NotSslRecordException} at all, where {@code SslClientHelloHandler} names one twelve
     * times. Exempting it would put the decision about a security check back in the peer's hands
     * through one more step: the bytes would be handed on, the handler would find no record in
     * them, and it would let them through as plaintext to be framed. A protocol that wants optional
     * TLS has to say so at a boundary rather than leave it to the first bytes of a handover.
     *
     * <p>This is a narrower question than {@link #protectsAheadOfFraming(ChannelPipeline, String)},
     * which answers {@code true} for any {@link SslHandler} anywhere ahead of the frame decoder,
     * wherever it came from. That is the right question for a phase boundary, which only cares
     * whether the channel is protected right now. It is the wrong question for
     * {@link CumulationCheck}, which decides what a specific handover's own leftover bytes were:
     * a connection that was handed over to TLS once and, at a later boundary, handed over again to a
     * handler that protects nothing - a compression stage, say - still carries the first
     * {@link SslHandler} somewhere ahead of the frame decoder, and
     * {@link #protectsAheadOfFraming(ChannelPipeline, String)} would still answer {@code true} for
     * it. That would exempt the second handover's own piggy-backed bytes on the strength of a
     * handler that has nothing to do with them. This method asks only about the handler the current
     * handover put in the named slot.
     *
     * @param pipeline        the pipeline being asked about
     * @param handoverSlot    the slot the current handover installed its handler under, if it
     *                        installed one at all
     * @param frameDecoderSlot the slot the frame decoder is installed under, if it is installed at all
     * @return whether the handler at {@code handoverSlot} refuses anything that is not a TLS record
     *         and is positioned ahead of the frame decoder
     */
    private static boolean refusesAnythingThatIsNotATlsRecord(final @NotNull ChannelHandler handler) {
        return handler instanceof SslHandler || handler instanceof SslClientHelloHandler;
    }

    static boolean handlerAtHandoverSlotProtects(final @NotNull ChannelPipeline pipeline,
                                                  final @NotNull String handoverSlot,
                                                  final @NotNull String frameDecoderSlot) {
        final ChannelHandlerContext handover = pipeline.context(handoverSlot);
        if (handover == null || !refusesAnythingThatIsNotATlsRecord(handover.handler())) {
            return false;
        }
        final ChannelHandlerContext frameDecoder = pipeline.context(frameDecoderSlot);
        if (frameDecoder == null) {
            return true;
        }
        final List<String> names = pipeline.names();
        return names.indexOf(handover.name()) < names.indexOf(frameDecoder.name());
    }
}
