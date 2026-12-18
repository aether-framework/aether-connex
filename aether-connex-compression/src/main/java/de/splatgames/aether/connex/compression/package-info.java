/**
 * Compression as a transform.
 *
 * <p>Zstandard, over a whole frame's bytes. Below a configured threshold a packet travels
 * uncompressed and says so, because compressing a forty-byte packet costs more than it saves.
 *
 * <h2>Its own module, because of the native code</h2>
 *
 * <p>Zstd arrives through a library carrying native binaries. That does not belong in core, where
 * every user would drag it along whether or not they ever compress. Netty draws the same line one
 * level down, declaring the zstd binding as an optional dependency of its compression codec.
 *
 * <h2>The limits do not live in the codec</h2>
 *
 * <p>The declared uncompressed length is attacker-controlled input that drives an allocation, so
 * {@link de.splatgames.aether.connex.compression.CompressionStage} enforces four checks in one layer
 * above the codec rather than leaving them to it: a mandatory ceiling on the declared or carried
 * length ({@code AC3000}), a comparison of what a payload actually decompressed to against what it
 * declared ({@code AC3001}), a check that a frame's spelling - compressed or not - matches whether
 * its packet is at or above the negotiated threshold ({@code AC3002}), and a refusal of a payload
 * Zstandard cannot read at all ({@code AC3003}). These sit above the codec on purpose: Netty had a
 * vulnerability in 2026 where a decompressor's own allocation limit was silently ignored for several
 * algorithms, zstd among them, which is evidence enough that per-codec limits are not something to
 * rely on.
 */
package de.splatgames.aether.connex.compression;
