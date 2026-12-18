package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.ByteBuf;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * A running digest over everything a connection exchanged before encryption began.
 *
 * <h2>What it is for, and what it deliberately is not</h2>
 *
 * <p>A connection that begins in the clear and encrypts partway through has a stretch of its life
 * that the encryption cannot vouch for. Anything a peer sent in that stretch was on the wire, and a
 * later handshake says nothing about it. Binding the two together - proving that both ends saw the
 * same prologue - needs a value that describes it, and this is that value.
 *
 * <p>What this class does <strong>not</strong> do is the binding. It writes no cryptography, holds no
 * key and makes no claim about an adversary: it is a digest and nothing else, handed over as bytes.
 * {@link java.security.MessageDigest} is what this project's rule against writing cryptography
 * permits here where {@code javax.crypto.Mac} is not, and the difference is exactly that one is
 * keyed and the other is not. Whoever consumes these bytes is the one making a security claim, in
 * a module that is allowed to.
 *
 * <h2>Off unless a protocol could ever need it</h2>
 *
 * <p>Hashing every frame of every connection would be a cost paid by every application, including
 * the great majority that never encrypt anything. So a record is created {@linkplain #disabled()
 * disabled} and does nothing at all - no digest is constructed, no frame is read - unless the
 * protocol it was built for declares a phase that requires encryption. A connection whose protocol
 * never asks for it therefore pays one field and one branch per frame.
 *
 * <h2>What it covers</h2>
 *
 * <p>Every frame's payload, in both directions, in the order this end saw them, up to the moment the
 * record is {@linkplain #freeze() frozen} - which is the handover - and nothing after it. The
 * payload rather than the framing: the length prefix is this framework's own bookkeeping and the two
 * ends do not necessarily agree on how a payload was split across reads, but they do agree on the
 * payloads.
 *
 * <p>Ordering is this end's. Two ends of one connection see the same frames but not necessarily in
 * the same interleaving, so two records are not required to be equal and this class does not claim
 * they are. What a binding built on this does about that is the binding's business; it may use one
 * direction, or a canonical order, or a value each end sends. Saying more here would be promising
 * something the record cannot check.
 *
 * <h2>Thread safety</h2>
 *
 * <p>None, deliberately. One record belongs to one connection and every call reaches it on that
 * connection's own event loop - the decoder's frames, the encoder's frames and the freeze alike. A
 * digest is stateful and a shared one would need a lock on the path every frame takes, which is the
 * cost this framework spends its care avoiding.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class PrologueRecord {

    /**
     * The algorithm every record uses.
     *
     * <p>Named here rather than configurable. A digest whose algorithm a caller chooses is a value
     * whose meaning depends on a setting, and two ends comparing them would have to agree on it out
     * of band. SHA-256 is required of every conforming Java platform, so this cannot fail for a
     * reason that is the deployment's.
     */
    private static final String ALGORITHM = "SHA-256";

    private static final PrologueRecord DISABLED = new PrologueRecord(null);

    private final @Nullable MessageDigest digest;

    private byte @Nullable [] frozen;

    private PrologueRecord(final @Nullable MessageDigest digest) {
        this.digest = digest;
    }

    /**
     * Returns a record that records nothing.
     *
     * <p>What a connection gets when its protocol declares no phase requiring encryption. Shared
     * rather than allocated: it holds no state that could differ between connections, and one
     * instance keeps a record from costing anything at all on the connections that will never read
     * one.
     *
     * @return the record that records nothing
     */
    public static @NotNull PrologueRecord disabled() {
        return DISABLED;
    }

    /**
     * Returns a record that will digest what it is given.
     *
     * @return a new, empty record
     * @throws IllegalStateException if this platform has no {@code SHA-256}, which a conforming Java
     *                               platform is required to have
     */
    public static @NotNull PrologueRecord recording() {
        try {
            return new PrologueRecord(MessageDigest.getInstance(ALGORITHM));
        } catch (final NoSuchAlgorithmException absent) {
            throw new IllegalStateException("This platform has no " + ALGORITHM
                    + ", which every conforming Java platform is required to provide.", absent);
        }
    }

    /**
     * Adds one frame's payload to the record.
     *
     * <p>Does nothing on a disabled record and nothing once frozen. The second is what makes "up to
     * the handover and nothing after it" true rather than intended: a frame that arrives after the
     * freeze is a frame of the encrypted conversation, and a caller that forgot to stop feeding the
     * record would otherwise change a value another end has already used.
     *
     * <p>The buffer's reader and writer indexes are left where they were found. What is read is the
     * readable region, through a view rather than a copy, so a frame costs the digest's own work and
     * no allocation of this class's making.
     *
     * @param payload the frame's payload, positioned at what it holds
     * @throws NullPointerException if the payload is {@code null}
     */
    public void add(final @NotNull ByteBuf payload) {
        if (this.digest == null || this.frozen != null) {
            return;
        }
        final int readable = payload.readableBytes();
        if (readable == 0) {
            return;
        }
        // internalNioBuffer over nioBuffer: the first hands back a view the buffer already keeps,
        // the second allocates one per call. A composite is the case neither reaches, and it is
        // answered by asking the buffer for its own components rather than by copying them together.
        if (payload.nioBufferCount() == 1) {
            this.digest.update(payload.internalNioBuffer(payload.readerIndex(), readable));
            return;
        }
        for (final ByteBuffer component : payload.nioBuffers(payload.readerIndex(), readable)) {
            this.digest.update(component);
        }
    }

    /**
     * Closes the record and returns what it holds.
     *
     * <p>Called at the handover, and idempotent: a second call answers with the same bytes rather
     * than a digest of nothing, because the value a binding has already used must not change under
     * it.
     *
     * @return the digest of everything added before this call, or an empty array on a record that
     *         was never recording
     */
    public byte @NotNull [] freeze() {
        if (this.frozen == null) {
            this.frozen = this.digest == null ? new byte[0] : this.digest.digest();
        }
        return this.frozen.clone();
    }

    /**
     * Returns whether this record is recording anything at all.
     *
     * @return {@code false} for {@link #disabled()}, {@code true} otherwise
     */
    public boolean isRecording() {
        return this.digest != null;
    }

    /**
     * Returns whether this record has been closed.
     *
     * @return whether {@link #freeze()} has been called
     */
    public boolean isFrozen() {
        return this.frozen != null;
    }
}
