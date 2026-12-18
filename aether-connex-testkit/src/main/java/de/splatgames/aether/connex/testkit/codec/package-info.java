/**
 * The four properties a codec is held to, checked over generated input rather than over examples.
 *
 * <p>Separate from the channel support beside it because the two answer different questions and
 * change for different reasons. What is here needs a
 * {@link de.splatgames.aether.connex.api.codec.Codec} and a source of values, and nothing about a
 * connection: no channel, no event loop, no pipeline. A codec is checked in isolation long before
 * anything is wired up, and a change to how a connection is exercised has no business touching it.
 *
 * <h2>The four properties worth asserting about a codec</h2>
 *
 * <ul>
 *   <li>Round trip: decoding an encoded value returns that value, and consumes exactly the bytes the
 *       encode wrote.</li>
 *   <li>Canonicity: re-encoding a decoded byte sequence reproduces those bytes exactly. Without this
 *       a value has more than one valid encoding, which quietly invalidates transcript hashes,
 *       deduplication and signatures alike. It is the property most often missing and the one whose
 *       absence is hardest to notice, which is why it is seeded from bytes rather than from a
 *       value.</li>
 *   <li>Split invariance: an encoding delivered in fragments decodes as it does in one piece.</li>
 *   <li>Progress: a decode either consumes bytes or refuses the frame, never neither. The second half
 *       of the streaming formulation - "or asks for more" - has nothing to refer to here, because a
 *       codec is handed a frame that has already arrived in full, and the refusal stands in its
 *       place.</li>
 * </ul>
 *
 * <p>{@link de.splatgames.aether.connex.testkit.codec.CodecProperties} checks each of the four on its
 * own, so a failure names which one broke and the input that broke it, and checks all four in one
 * call for the common case.
 */
package de.splatgames.aether.connex.testkit.codec;
