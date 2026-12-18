/**
 * The handle a user is given for one live conversation with a peer, and the state hanging off it.
 *
 * <p>{@link de.splatgames.aether.connex.api.connection.Connection} is what an application holds:
 * send a packet, close, ask which phase the conversation is in, keep something of your own beside
 * it, and be told when it ends. {@link de.splatgames.aether.connex.api.connection.ConnectionAttributes}
 * is that last part - typed keys and the values stored under them, per connection, which the
 * framework never reads.
 *
 * <p>No channel, pipeline, event loop or handler context is reachable from either type. That is the
 * point of the package rather than a property of it: a {@code ChannelHandlerContext} is bound to a
 * position in a pipeline and to the loop that pipeline runs on, and it misbehaves quietly rather
 * than failing when it is used from another thread, so the handle a user holds carries no way to
 * reach one. The pipeline, the channel and the event loop stay on the framework's side of this
 * boundary - a {@code ByteBuf} still crosses it, once, because a packet writes itself into one
 * through {@code Packet.write}, and that single Netty type is not what this sentence is about.
 *
 * <p>This package sits above {@code de.splatgames.aether.connex.api.packet} and
 * {@code de.splatgames.aether.connex.api.protocol}, and names nothing else in the module: a packet
 * is what goes out and a phase identity is what a connection answers with, and neither the buffer
 * nor the codec nor the registry appears in any signature here. It sits beside
 * {@code de.splatgames.aether.connex.api.registry} at the top of the module's order rather than
 * below anything - a packet does not know which connection carried it, and a registration does not
 * know that connections exist - which is what keeps this package's arrival from turning the
 * module's package order into a cycle.
 */
package de.splatgames.aether.connex.api.connection;
