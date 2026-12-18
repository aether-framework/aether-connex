/**
 * Where a protocol is written down and where a developer's mistakes in writing it surface.
 *
 * <p>{@link de.splatgames.aether.connex.api.registry.PacketRegistry} accumulates a definition -
 * which phases exist, what each does about a packet it did not expect, and which packet class
 * carries which id in each phase and direction - and freezes it into a
 * {@link de.splatgames.aether.connex.api.registry.Protocol}. Nothing a registry is told is refused
 * on the spot: every mistake is recorded against the line that made it and the definition is read to
 * the end, so that six mistakes cost one build rather than six.
 *
 * <p>A {@code Protocol} is a value with no method that changes it and no accessor that hands out a
 * collection anything can be added to. It is what the engine reads to build the table it consults
 * per packet, and what two independently written copies of one definition compare equal as.
 *
 * <h2>Where this package sits</h2>
 *
 * <p>This is one of the two packages at the top of the module's package order -
 * {@code de.splatgames.aether.connex.api.connection} sits beside it rather than below it - and the
 * first package in that order to reach more than one layer: a registration names a
 * {@link de.splatgames.aether.connex.api.packet.Packet} and the
 * {@link de.splatgames.aether.connex.api.packet.PacketListener} it dispatches to, the
 * {@link de.splatgames.aether.connex.api.codec.Codec} that reads it back, the
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId} and
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} it is filed under with the
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} its phase answers with,
 * and the {@link de.splatgames.aether.connex.api.diagnostic.CollectedProblems} every mistake in it is
 * reported to. That is four of the module's six other packages, and it is why this one sits above
 * all four rather than beside any of them: a packet does not know how it is decoded and a codec does
 * not know which packet it ended up in, so the registration that pairs them can be named by
 * neither.
 *
 * <p>It reaches {@code de.splatgames.aether.connex.api.buffer} not at all. A registration says which
 * codec reads a packet; reading is what the codec does, and no signature here has a buffer in it.
 * No package in the module takes a compiled dependency on this one, which is part of what keeps the
 * module's seven packages acyclic.
 *
 * <p>Documentation is a separate matter, and deliberately so.
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} names
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry} to say which class reports the
 * {@code AC1000} band, exactly as {@code api.protocol} names {@code api.diagnostic} and
 * {@code api.packet} names {@code api.codec} - each of them upward, each of them fully qualified,
 * none of them an import. A fully qualified link adds no import and no edge to a class file: it is a
 * cross-reference between two documents, and a catalog that cannot name the code that reports into
 * it is a catalog a reader has to search for. The rule this package keeps is about dependencies,
 * and a link is not one.
 */
package de.splatgames.aether.connex.api.registry;
