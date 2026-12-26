package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.diagnostic.CollectedProblems;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.Set;

/**
 * The names this framework's own handlers occupy in a connection's pipeline, and the slot it keeps
 * free for a handler of yours.
 *
 * <p>Netty is reachable here rather than hidden. A handler installed next to the framework's own has
 * to be able to say where it goes, and it can only say that if the framework's handlers have names
 * worth addressing. So the names are constants on this class rather than string literals inside the
 * engine, and they are as much a published promise as any method signature: an escape hatch that
 * cannot address a slot is not an escape hatch.
 *
 * <h2>The order the slots sit in</h2>
 *
 * <p>From the head of the pipeline towards the tail: {@link #ENCRYPTION_HANDOVER}, then
 * {@link #FRAME_DECODER}, then {@link #FRAME_ENCODER}, then {@link #USER_HANDLER}, then
 * {@link #PACKET_DISPATCHER}. Of the five, three are occupied on every connection:
 * {@link #FRAME_DECODER}, {@link #FRAME_ENCODER} and {@link #PACKET_DISPATCHER}.
 * {@link #ENCRYPTION_HANDOVER} is filled on one that hands its channel over and stays empty on one
 * that speaks in the clear throughout, and {@link #USER_HANDLER} is filled only where the
 * application installs a handler of its own there - this framework never writes into it. The
 * reserved slot sits downstream of both framing handlers
 * rather than between them, and the two directions
 * Netty moves a pipeline event in are why: an inbound read travels head towards tail, so a handler
 * after {@link #FRAME_DECODER} is handed a whole frame, whose interior nothing has bounded, rather
 * than a run of bytes whose length nobody has even found the end of yet - and it is upstream of
 * {@link #PACKET_DISPATCHER}, so a handler here sees a frame before this framework has read an id
 * out of it or decoded anything from it. An outbound write travels the other way, tail towards head,
 * so a handler that sits tail-ward of {@link #FRAME_ENCODER} would have its writes reach the wire
 * without ever passing through it - unframed, and permanently desynchronising whatever reads the
 * stream on the other end. Putting {@link #USER_HANDLER} behind both framework handlers is what lets
 * one position satisfy both directions at once: whole frames in, and every write framed out.
 *
 * <p>One more slot is the framework's and is not among those five: {@link #CLOSING}, which is
 * filled only while a connection closes, after its last packet has left, and then sits ahead of
 * everything else so that nothing the peer still sends reaches any other handler.
 *
 * <p>{@link #PACKET_DISPATCHER} is last because {@link #USER_HANDLER}'s promise decides where it
 * goes rather than the other way round. The dispatcher is where a frame stops being bytes and
 * becomes a packet, and a slot that is documented to hand a caller a whole undecoded frame has to
 * sit ahead of it on the inbound side. It takes no outbound event at all, so being the tail-most of
 * the framework's three costs a write nothing.
 *
 * <p>{@link #ENCRYPTION_HANDOVER} is head-most for the mirror of the same reason. A handler that
 * decrypts has to be handed a byte before {@link #FRAME_DECODER} is, or the length prefix that
 * decoder reads is a number nobody wrote; outbound, being head-most is what puts it last on a
 * write's way to the wire, so what leaves is the encryption of everything {@link #FRAME_ENCODER}
 * produced. Ahead of the frame decoder would satisfy both of those, and ahead of everything is
 * chosen instead so that a handler an application installed for itself sits on the plaintext side of
 * it too.
 *
 * <p>Everything the framework installs sits at one of its own constants above, never in the reserved
 * slot, and the framework never removes, replaces or renames a handler it did not install. A phase
 * change edits no pipeline at all: it moves the phase this framework's own handlers read, and the
 * three instances installed stay where they were put, under the same names, as the same objects. An
 * encryption handover inserts a handler at {@link #ENCRYPTION_HANDOVER}, ahead of everything, so
 * that what reaches the reserved slot is plaintext rather than ciphertext. Neither touches
 * {@link #USER_HANDLER}, and the first touches nothing at all.
 *
 * <h2>A name of your own</h2>
 *
 * <p>{@link #userSlot(String)} takes a name you chose and hands it back, having refused it if it is
 * one of the framework's. Routing a name through it is what turns a collision into {@code AC1012},
 * reported at the line that asked for the slot and saying which slot to use instead.
 *
 * <p>It is a check a caller runs and not a wall. Nothing stops a call to
 * {@code pipeline.addLast(PipelineSlots.FRAME_DECODER, handler)} written by hand, and Netty answers
 * that with an {@link IllegalArgumentException} about a duplicate handler name, raised against
 * whichever of the two installs arrives second and naming neither the slot nor the alternative.
 * That is the honest limit of a pipeline this framework deliberately leaves open.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances and no mutable state. Every constant is a {@link String} and safe to
 * share; a pipeline is not, and every install belongs on its own connection's event loop.
 *
 * {@snippet lang=java :
 * // A handler that needs a whole frame but nothing this framework has decoded from it goes in the
 * // reserved slot, which sits downstream of both framing handlers and upstream of dispatch.
 * channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER,
 *         new FrameCounter());
 *
 * // A second handler of yours is named by you, and the name is checked before Netty sees it.
 * channel.pipeline().addLast(PipelineSlots.userSlot("audit"), new AuditHandler());
 *
 * // Refused with AC1012: connex-frame-decoder is the framework's own slot, and the refusal names
 * // the line above rather than arriving later as a duplicate-name complaint from Netty.
 * channel.pipeline().addLast(PipelineSlots.userSlot(PipelineSlots.FRAME_DECODER), new AuditHandler());
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy
 * @since 0.1.0
 */
public final class PipelineSlots {

    /**
     * The slot the handler an encryption handover installed occupies:
     * {@code connex-encryption-handover}.
     *
     * <p>Head-most of every slot on this class, because a handler that protects the channel has to
     * be handed a byte before {@link #FRAME_DECODER} is and has to be the last thing an outbound
     * write passes on its way to the wire. What sits here is whatever an encryption stage answered
     * a phase boundary with - this framework installs it and reads nothing out of it.
     *
     * <p>Empty on a connection nothing has handed over, which is an ordinary state rather than a
     * missing step: a protocol may run entirely in the clear, and one that is encrypted from its
     * first byte fills this slot before the protocol is installed at all. A connection is handed
     * over once, so a second handler here is refused rather than layered ahead of the first.
     */
    public static final String ENCRYPTION_HANDOVER = "connex-encryption-handover";

    /**
     * The slot the framework's inbound framing handler occupies: {@code connex-frame-decoder}.
     *
     * <p>It reads a length prefix and passes one frame's payload on, so it is the first thing on the
     * inbound side that is this framework's rather than the transport's.
     */
    public static final String FRAME_DECODER = "connex-frame-decoder";

    /**
     * The slot the framework's outbound framing handler occupies: {@code connex-frame-encoder}.
     *
     * <p>It sits behind {@link #FRAME_DECODER} and ahead of {@link #USER_HANDLER} in the pipeline
     * order. An outbound write travels tail towards head, so a write that originates at or behind
     * {@link #USER_HANDLER} reaches this handler on its way further up, and what this handler emits
     * is what goes on the wire - except when an encryption handover has installed a handler at
     * {@link #ENCRYPTION_HANDOVER}, ahead of everything, in which case what goes on the wire is that
     * handler's output, built from what this encoder wrote.
     */
    public static final String FRAME_ENCODER = "connex-frame-encoder";

    /**
     * The slot reserved for a handler of yours: {@code connex-user-handler}.
     *
     * <p>It sits downstream of both {@link #FRAME_DECODER} and {@link #FRAME_ENCODER} - behind both
     * of them in the pipeline order - and the framework never writes into it. That single position
     * satisfies both directions at once: inbound, a handler here is upstream of anything the
     * framework decodes from a frame, so it is handed a whole frame rather than a partial one;
     * outbound, a write it originates still has to pass {@link #FRAME_ENCODER} on its way from tail
     * towards head, so it reaches the wire framed rather than raw. A name of your own works just as
     * well; this one exists so that a handler which needs a whole frame but nothing decoded from it
     * has one agreed place to be, and so that a phase change or an encryption handover has one name
     * it is known never to touch.
     */
    public static final String USER_HANDLER = "connex-user-handler";

    /**
     * The slot the framework's packet dispatch occupies: {@code connex-packet-dispatcher}.
     *
     * <p>The tail-most of the framework's three handlers, and the one that turns a frame into a
     * packet and calls a listener with it. It sits behind {@link #USER_HANDLER} because that slot
     * promises a whole frame nothing has decoded from, and an inbound read reaches whatever is
     * nearer the head first; a caller who wants that promise addresses this constant to get it, with
     * {@code addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, handler)}.
     *
     * <p>Nothing outbound passes through it. A write travels tail towards head, and this handler is
     * inbound only, so a payload written from anywhere reaches {@link #FRAME_ENCODER} without this
     * slot being on its way.
     */
    public static final String PACKET_DISPATCHER = "connex-packet-dispatcher";

    /**
     * The slot a closing connection discards what its peer still sends in: {@code connex-closing}.
     *
     * <p>Empty for the whole life of a connection but its end. Once {@code Connection.close()} has
     * written the last packet and shut the output of a socket down, it waits for the peer to close
     * its side, and what the peer sends meanwhile is released by a handler here, at the head of the
     * pipeline, ahead of {@link #ENCRYPTION_HANDOVER} and everything behind it. Reading those bytes
     * rather than leaving them unread is what keeps the operating system from answering the close
     * with a reset, which could make the peer's system drop the last packets this end sent.
     *
     * @since 0.1.1
     */
    public static final String CLOSING = "connex-closing";

    /**
     * The slots the framework installs its own handlers into, which is what {@link #userSlot(String)}
     * refuses. {@link #USER_HANDLER} is deliberately absent: it is a name a caller is meant to pass.
     *
     * <p>{@link #ENCRYPTION_HANDOVER} is present even though nothing occupies it on a connection
     * that never hands its channel over. What decides membership is who installs there rather than
     * whether anything is there today, and a handler of a caller's own under that name would collide
     * with the handover the moment one happened - reported by Netty as a duplicate name, against the
     * install that arrived second, naming neither the slot nor the alternative.
     */
    private static final Set<String> FRAMEWORK_SLOTS =
            Set.of(ENCRYPTION_HANDOVER, FRAME_DECODER, FRAME_ENCODER, PACKET_DISPATCHER, CLOSING);

    /**
     * Prevents instantiation.
     *
     * <p>The class is a set of names and a check over them; an instance would hold nothing.
     */
    private PipelineSlots() {
    }

    /**
     * Returns the given name, having refused it if it is a slot the framework installs into.
     *
     * <p>The name is returned rather than merely checked so that the check cannot be written and then
     * forgotten one line later: {@code pipeline.addLast(PipelineSlots.userSlot("audit"), handler)}
     * has no form in which the install happens and the check did not.
     *
     * <p>{@link #USER_HANDLER} is accepted, because it is a slot for exactly this. Any other name is
     * accepted too - the framework claims the names on this class and nothing else.
     *
     * @param name the name the handler is to be installed under
     * @return the same name, unchanged
     * @throws NullPointerException     if the name is {@code null}
     * @throws IllegalArgumentException if the name is blank - meaning every one of its code points is
     *                                  whitespace, space, control or format, such as {@code U+00A0}
     *                                  (no-break space), {@code U+2007} (figure space) or
     *                                  {@code U+200B} (zero-width space) - because a blank name
     *                                  addresses nothing a caller could later find, remove or
     *                                  replace; also if the name contains an unpaired UTF-16
     *                                  surrogate, which two different names could otherwise share
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException {@code AC1012},
     *                                  if the name is one of the framework's own slots; install the
     *                                  handler in {@link #USER_HANDLER} or under a name of your own
     */
    public static @NotNull String userSlot(final @NotNull String name) {
        Objects.requireNonNull(name, "name");
        validate(name);
        if (FRAMEWORK_SLOTS.contains(name)) {
            final CollectedProblems problems = new CollectedProblems();
            problems.report(Diagnostics.PIPELINE_SLOT_RESERVED,
                    "The pipeline slot " + name + " is the one this framework installs its own handler into, so a "
                            + "handler of yours cannot be installed under that name.",
                    "Install the handler in the reserved slot " + USER_HANDLER + ", which the framework never writes "
                            + "into, or under a name of your own that is not one of the framework's.");
            problems.throwIfAny();
        }
        return name;
    }

    /**
     * Rejects a name that could not later address the handler it is given to: one that is empty,
     * one that contains an unpaired UTF-16 surrogate, and one made up entirely of whitespace, space,
     * control and format code points.
     *
     * <p>{@link String#isBlank()} is not enough here, because it is built on
     * {@link Character#isWhitespace(int)}, which by design excludes several code points that print
     * as invisible padding anyway: {@code U+00A0} (no-break space), {@code U+2007} (figure space) and
     * {@code U+202F} (narrow no-break space) all fail {@code isWhitespace} while passing
     * {@link Character#isSpaceChar(int)}. A format character - {@code U+200B} (zero-width space),
     * {@code U+FEFF} (byte order mark) or {@code U+202E} (right-to-left override, which reverses the
     * rest of any line it is printed into, including {@code AC1012}'s own) - renders as nothing or
     * worse and is covered by neither.
     *
     * <p>This check only rejects a name where every code point falls into one of those four
     * categories; a name that mixes one in with something that renders, such as an interior space
     * ({@code "audit trail"}) or a zero-width space next to a letter, is accepted. That is deliberate
     * rather than an oversight: a Netty handler name is the caller's to choose, Netty itself accepts
     * a space in one, and a name is only useless here if nothing in it could ever be read back. This
     * is laxer than {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(String)}, which
     * rejects any one of those code points appearing anywhere in a phase name rather than only a name
     * made up entirely of them - a phase name is compared and displayed as a whole in places a slot
     * name is not, so {@code PhaseId} draws its line earlier than this method draws its own.
     *
     * @param name the name to validate, already known to be non-{@code null}
     * @throws IllegalArgumentException if the name is empty, contains an unpaired surrogate, or is
     *                                  made up entirely of whitespace, space, control and format
     *                                  code points
     */
    private static void validate(final @NotNull String name) {
        boolean rendersSomething = false;
        for (int index = 0; index < name.length(); ) {
            final int codePoint = name.codePointAt(index);
            if (codePoint <= Character.MAX_VALUE && Character.isSurrogate((char) codePoint)) {
                throw new IllegalArgumentException("A pipeline slot name must not contain an unpaired "
                        + "surrogate, but \"" + name + "\" has one at index " + index + ".");
            }
            final boolean invisible = Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
                    || Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.FORMAT;
            rendersSomething |= !invisible;
            index += Character.charCount(codePoint);
        }
        if (!rendersSomething) {
            throw new IllegalArgumentException("A pipeline slot name is what a handler is addressed by and must "
                    + "not be blank.");
        }
    }
}
