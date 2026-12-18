package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import org.jetbrains.annotations.NotNull;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SSLKeyException;
import javax.net.ssl.SSLSession;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * Ties everything a connection exchanged before encryption began to the TLS session that took the
 * channel over, so that a relay which rewrote the plaintext cannot make the two ends agree.
 *
 * <p>A protocol that runs a prologue in the clear and switches later has a window nothing
 * authenticates: TLS authenticates its own handshake and not a byte that traveled before it, so a
 * relay sitting in the middle can rewrite the prologue and let the authenticated handshake pass
 * through end to end. The answer is for each end to derive a value from two things at once - the
 * digest of the prologue it saw, and the TLS session it now holds - and to exchange it over the
 * encrypted channel. Where one session carries both ends, as it does when a relay rewrites the
 * prologue but forwards the same handshake unchanged, the two digests differ and the confirmations
 * do not agree. A value captured from any other session is refused the same way, because it is keyed
 * to a session this connection does not share.
 *
 * <p>What this does not defeat is a relay that terminates TLS separately with each end: it then
 * holds two genuine sessions rather than forwarding one, and it can recompute a fresh, valid
 * confirmation on each side over whatever prologue that side saw, because nothing in the derivation
 * depends on a secret only an honest endpoint holds. Stopping that requires authenticating the
 * handshake itself to the application - a credential this binding does not have and this class does
 * not claim to check.
 *
 * <h2>Where the value comes from</h2>
 *
 * <p>Nothing here computes it. The value is the TLS exporter's own output, obtained from
 * {@code javax.net.ssl.ExtendedSSLSession.exportKeyingMaterialData}, with the prologue digest handed
 * in as the exporter's {@code context} argument. That is what the argument is for: the derivation is
 * the key schedule the audited provider already ran for this session - a chain of HKDF expansions
 * over the session's exporter master secret, with the context hashed into the last of them - and it
 * lives entirely inside the platform. This class chooses the label, the context and the length,
 * compares two results, and does no cryptography of its own. There is deliberately no second keyed
 * operation layered on top of the exporter's output: one would add a construction this project would
 * then own, and the exporter's output is already keyed to the session and bound to the context.
 *
 * <p>Both ends of one handshake derive the same value from the same prologue, which is what makes a
 * received confirmation checkable at all. The value therefore says "we agree on this prologue and we
 * share this session" and not "this came from the peer rather than from me"; nothing in it
 * distinguishes the two directions.
 *
 * <h2>The prologue digest is handed in, never computed here</h2>
 *
 * <p>What counts as "the prologue" - which frames, in which order, with what separating them - is a
 * decision for the layer that reads and writes them, and this class sees only the digest that
 * decision produced. It has to be non-empty: RFC 8446 treats an empty exporter context exactly as it
 * treats an absent one, so a binding built over zero bytes would derive the same value for every
 * prologue and bind nothing. It also has to be at least {@link #MIN_PROLOGUE_DIGEST_LENGTH} bytes -
 * a floor beneath every digest algorithm this framework would plausibly bind with, because a one-byte
 * "digest" is accepted just as readily as an empty one otherwise and distinguishes only 256
 * prologues. And it has to fit the exporter's context, which TLS 1.3 caps at 255 bytes. Every digest
 * a hash function of a sensible size produces satisfies all three.
 *
 * <h2>When a session has keying material</h2>
 *
 * <p>Not when a {@link CryptoStage} is asked for its handler: at that moment the handshake has not
 * run and the engine's session is a placeholder with no secrets in it. A binding is built after the
 * handshake has succeeded, and a session that cannot export is refused here with an
 * {@link IllegalStateException} rather than bound to nothing.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable and safe to share. The one exporter call happens in
 * {@link #over(SSLSession, byte[])}; {@link #confirmation()} and {@link #verify(byte[])} read what
 * it produced and touch neither the session nor the platform again.
 *
 * {@snippet lang=java :
 * // Both ends do this once the handshake has succeeded, over the digest of the prologue each of
 * // them saw. A session under construction has no keying material and is refused here.
 * TranscriptBinding binding = TranscriptBinding.over(session, prologueDigest);
 *
 * // The end that sends writes exactly TranscriptBinding.CONFIRMATION_LENGTH bytes.
 * byte[] confirmation = binding.confirmation();
 *
 * // The end that receives reads exactly that many bytes and hands them straight back. A peer that
 * // rewrote the prologue, or replayed a value from another session, fails here with AC3005.
 * binding.verify(received);
 * }
 *
 * @author Erik Pförtner
 * @see CryptoStage
 * @since 0.1.0
 */
public final class TranscriptBinding {

    /**
     * The number of bytes a confirmation is, and therefore the exact length of the field carrying
     * one on the wire.
     *
     * <p>Fixed rather than negotiated, so that a reader of the confirmation knows how many bytes to
     * take before it has a binding to ask, and so that two ends cannot disagree about it. Thirty-two
     * bytes is what the exporter is asked for and what {@link #confirmation()} always returns.
     *
     * <p>Chosen, not derived: RFC 5869 lets the exporter produce up to {@code 255 * hashLen} bytes for
     * the session's own hash algorithm, far more than a comparison needs. Thirty-two bytes is a
     * collision space no on-path attacker can exhaust, and it is this class's own choice of how much
     * of that output to ask for and compare, unrelated to the digest algorithm the caller used for the
     * prologue.
     */
    public static final int CONFIRMATION_LENGTH = 32;

    /**
     * The exporter label this framework's prologue binding uses, and part of its wire contract.
     *
     * <p>Two ends deriving under different labels derive different values and never agree, so this
     * string is as load-bearing as the length beside it. It begins with {@code EXPERIMENTAL} because
     * RFC 5705 asks that of a label that is not registered with IANA, and it names the framework so
     * that a second use of the same session's exporter cannot collide with this one.
     */
    private static final String EXPORTER_LABEL = "EXPERIMENTAL aether-connex prologue binding";

    /**
     * The longest exporter context TLS 1.3 accepts, which is what bounds the prologue digest.
     *
     * <p>RFC 8446 spells the context as an {@code opaque context<0..255>}, so a longer one has no
     * encoding. Checked here rather than left to the provider, which reports it as a length "outside
     * range" without saying which of the two lengths it read.
     */
    private static final int MAX_PROLOGUE_DIGEST_LENGTH = 255;

    /**
     * The shortest prologue digest this class accepts, chosen to match the smallest hash any TLS 1.3
     * cipher suite uses.
     *
     * <p>The zero-length check beside this one guards the one input that binds every prologue to the
     * same value; it says nothing about a one-byte or four-byte "digest", which binds only 256 or
     * four billion prologues to distinct values and is a real digest in name only. A caller passing
     * something this short is not hashing a prologue, whatever it is passing, so it is refused with
     * both lengths named, exactly as the ceiling below is.
     */
    private static final int MIN_PROLOGUE_DIGEST_LENGTH = 32;

    /**
     * The exporter output for this session and this prologue, held as the platform returned it and
     * copied on the way out.
     */
    private final byte[] confirmation;

    /**
     * Holds the value the exporter produced.
     *
     * @param confirmation the exporter output, already known to be this binding's own array
     */
    private TranscriptBinding(final byte @NotNull [] confirmation) {
        this.confirmation = confirmation;
    }

    /**
     * Returns the binding of the given prologue digest to the given TLS session.
     *
     * <p>The digest is handed to the platform's exporter as its context argument and the exporter's
     * output is the confirmation, so the value depends on every byte of the prologue and on the
     * session at once. It is derived once, here; nothing after this call reaches the session again.
     *
     * <p>The session has to be one that can export keying material, which on this project's Java
     * baseline means one that is a {@code javax.net.ssl.ExtendedSSLSession} and whose handshake has
     * completed. A {@link CryptoStage} is asked for its handler before either is true, so the place
     * to build a binding is after the handshake has succeeded and never where the handler was
     * installed.
     *
     * @param session        the TLS session the connection was handed over to, after its handshake
     *                       has completed
     * @param prologueDigest the digest of everything exchanged before the handover, which is read
     *                       and not retained
     * @return the binding of that prologue to that session
     * @throws NullPointerException     if the session or the digest is {@code null}
     * @throws IllegalArgumentException if the digest is empty, which would bind nothing because
     *                                  TLS 1.3 treats an empty exporter context as an absent one, if
     *                                  it is shorter than {@link #MIN_PROLOGUE_DIGEST_LENGTH} bytes
     *                                  or longer than the 255 bytes an exporter context holds, or if
     *                                  the session is not a {@code javax.net.ssl.ExtendedSSLSession}
     *                                  and so exports no keying material at all
     * @throws IllegalStateException    if the session has no keying material to bind to - which is
     *                                  what a session whose handshake has not completed reports, but
     *                                  also what a completed TLS 1.2 session without extended master
     *                                  secrets reports, or a provider whose own answer does not match
     *                                  {@link #CONFIRMATION_LENGTH}; the message names which one it was
     */
    public static @NotNull TranscriptBinding over(final @NotNull SSLSession session,
                                                  final byte @NotNull [] prologueDigest) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(prologueDigest, "prologueDigest");
        if (prologueDigest.length == 0) {
            throw new IllegalArgumentException("An empty prologue digest binds nothing: TLS 1.3 "
                    + "treats an empty exporter context exactly as it treats an absent one, so every "
                    + "prologue would confirm with the same value. Hand in the digest of the bytes "
                    + "exchanged before the handover.");
        }
        if (prologueDigest.length < MIN_PROLOGUE_DIGEST_LENGTH) {
            throw new IllegalArgumentException("A prologue digest of " + prologueDigest.length
                    + " bytes is shorter than the " + MIN_PROLOGUE_DIGEST_LENGTH + " bytes this "
                    + "binding requires, which is the smallest hash any TLS 1.3 cipher suite uses. A "
                    + "value this short distinguishes too few prologues to bind one to a session.");
        }
        if (prologueDigest.length > MAX_PROLOGUE_DIGEST_LENGTH) {
            throw new IllegalArgumentException("A prologue digest of " + prologueDigest.length
                    + " bytes does not fit a TLS 1.3 exporter context, which holds at most "
                    + MAX_PROLOGUE_DIGEST_LENGTH + " bytes. Bind the digest of the prologue rather "
                    + "than the prologue itself.");
        }
        if (!(session instanceof ExtendedSSLSession exporting)) {
            throw new IllegalArgumentException("The TLS session " + session.getClass().getName()
                    + " is not a javax.net.ssl.ExtendedSSLSession and exports no keying material, so "
                    + "there is nothing to bind a prologue to. That is the session of an SSL "
                    + "provider other than the platform's own; use the provider Java itself ships.");
        }
        return new TranscriptBinding(export(exporting, prologueDigest));
    }

    /**
     * Returns the confirmation value for this binding, as a fresh array on every call.
     *
     * <p>This is what the end that sends writes and the end that receives hands to
     * {@link #verify(byte[])}. It is always {@link #CONFIRMATION_LENGTH} bytes. The copy is not
     * politeness: the array is exported keying material, and a caller that wrote it into a buffer
     * and then cleared its own copy would otherwise have cleared the binding's.
     *
     * @return the confirmation for this session and this prologue
     */
    public byte @NotNull [] confirmation() {
        return this.confirmation.clone();
    }

    /**
     * Accepts a confirmation that matches this binding and refuses one that does not.
     *
     * <p>A value that does not match came from a peer that saw a different prologue, or from a
     * different TLS session altogether - a captured confirmation replayed into this connection - and
     * either way it is the peer misbehaving rather than the protocol being built wrong, so it is a
     * {@link ProtocolViolationException} carrying {@code AC3005} and a connection to close. A value
     * of the wrong length is the same refusal and not a separate one.
     *
     * <p>The comparison is {@code java.security.MessageDigest.isEqual}, which does not stop at the
     * first differing byte. Neither value appears in the message: the expected one is keying
     * material exported from this session, and a log line carrying it would hand the next peer the
     * answer this one failed to produce.
     *
     * @param received the confirmation the peer sent
     * @throws NullPointerException       if the received confirmation is {@code null}
     * @throws ProtocolViolationException if it is not this binding's confirmation ({@code AC3005}),
     *                                    which means the peer saw a different prologue or is
     *                                    replaying a value from another session; there is nothing to
     *                                    salvage from the connection and it is closed
     */
    public void verify(final byte @NotNull [] received) {
        Objects.requireNonNull(received, "received");
        if (!MessageDigest.isEqual(this.confirmation, received)) {
            throw new ProtocolViolationException(Diagnostics.PROLOGUE_BINDING_MISMATCH,
                    "The peer's confirmation of the plaintext prologue is not the one this "
                            + "connection's TLS session and prologue derive, so the two ends did not "
                            + "see the same bytes before encryption began or the value was taken "
                            + "from a different session.");
        }
    }

    /**
     * Asks the session's own exporter for the confirmation, turns every way it can decline into a
     * message that names what actually happened, and validates the exporter's own answer before
     * trusting it.
     *
     * <p>The session was accepted here only because it is an {@code ExtendedSSLSession}, which any
     * session implementation can claim to be regardless of whether it is one the platform built. The
     * three exceptions the call can throw are certain about only one of them: an
     * {@link IllegalStateException} is the platform's own session reporting a handshake that has not
     * captured its keying material yet, and that diagnosis is safe to give. An
     * {@link UnsupportedOperationException} is what {@code ExtendedSSLSession}'s own default methods
     * throw for a provider that never overrode them, but it is also what the JDK's TLS 1.2 exporter
     * throws for keying material a hardware-backed provider cannot encode - a session past its
     * handshake and unable to help either way. A checked {@link SSLKeyException} is the platform's
     * catch-all failure to generate the material, which covers a session before any protocol has been
     * negotiated at all, but is also what a completed TLS 1.2 session throws when the peer did not
     * negotiate extended master secrets under RFC 7627, which is a peer's own choice and not a
     * timing mistake. None of the three is told to "build the binding after the handshake has
     * succeeded" as if that were certain to fix it.
     *
     * @param session        the session, already known to export keying material
     * @param prologueDigest the digest, already known to fit an exporter context
     * @return the exporter output, cloned so this binding's state can never change under a provider
     *     that retains and later mutates the array it returned
     * @throws IllegalStateException if the session has no keying material to export, if the provider
     *                               cannot export it, or if the provider's own answer is not a
     *                               {@link #CONFIRMATION_LENGTH}-byte array
     */
    private static byte @NotNull [] export(final @NotNull ExtendedSSLSession session,
                                           final byte @NotNull [] prologueDigest) {
        final byte[] exported;
        try {
            exported = session.exportKeyingMaterialData(EXPORTER_LABEL, prologueDigest,
                    CONFIRMATION_LENGTH);
        } catch (final IllegalStateException cause) {
            throw new IllegalStateException("This TLS session has no keying material to bind a "
                    + "prologue to. A session has one only once its handshake has completed, and a "
                    + "crypto stage is asked for its handler well before that: build the binding "
                    + "after the handshake has succeeded rather than where the handler was "
                    + "installed.", cause);
        } catch (final UnsupportedOperationException cause) {
            throw new IllegalStateException("This session's exporter reported the operation as "
                    + "unsupported. That is either a session whose ExtendedSSLSession methods were "
                    + "never overridden by the provider that built it, or a completed TLS 1.2 session "
                    + "whose keying material a hardware-backed provider cannot encode into bytes - "
                    + "javax.net.ssl.ExtendedSSLSession.exportKeyingMaterialKey is the JDK's own "
                    + "answer to the second case. Check which of the two this session is before "
                    + "assuming it is a timing mistake.", cause);
        } catch (final SSLKeyException cause) {
            throw new IllegalStateException("This session's exporter could not generate the "
                    + "requested keying material. A session whose handshake has not negotiated a "
                    + "protocol yet reports this, and so does a session that completed a TLS 1.2 "
                    + "handshake without the peer negotiating extended master secrets under RFC 7627, "
                    + "which the exporter refuses to use. Build the binding after the handshake has "
                    + "succeeded, and if the session is TLS 1.2, confirm both ends negotiate extended "
                    + "master secrets or move the pair to TLS 1.3.", cause);
        }
        if (exported == null || exported.length != CONFIRMATION_LENGTH) {
            throw new IllegalStateException("The session's exporter returned "
                    + (exported == null ? "no keying material" : exported.length + " bytes")
                    + " instead of the " + CONFIRMATION_LENGTH + " bytes this binding asked for. That "
                    + "session's provider does not implement the exporter contract this binding "
                    + "relies on.");
        }
        return exported.clone();
    }
}
