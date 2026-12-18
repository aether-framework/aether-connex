/**
 * Test support for protocols built on this framework.
 *
 * <p>Published rather than kept internal, because the properties this framework tests its own codecs
 * against are the properties a user's codecs need too.
 *
 * <p>The codec properties live in
 * {@link de.splatgames.aether.connex.testkit.codec.CodecProperties}, one package down: they need a
 * codec and a source of values and nothing about a connection, and what is here needs a channel.
 *
 * <h2>Three tiers, deliberately</h2>
 *
 * <p>An embedded channel exercises one handler with an inline event loop and no fragmentation. A local
 * channel exercises a whole pipeline in memory. A real socket on an ephemeral port exercises the
 * things only a kernel does. The first is not a substitute for the last.
 */
package de.splatgames.aether.connex.testkit;
