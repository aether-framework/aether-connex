package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/** A connection that exists only to be counted, from an address that a test cannot connect from. */
final class CountedConnection implements Connection {

    private final ConnectionAttributes attributes = new ConnectionAttributes();
    private final SocketAddress peer;

    CountedConnection(final String address) {
        this.peer = new InetSocketAddress(InetAddress.ofLiteral(address), 50_000);
    }

    @Override
    public void send(final Packet<?> packet) {
        throw new UnsupportedOperationException();
    }

    @Override
    public PhaseId phase() {
        return StationProtocol.LOGIN;
    }

    @Override
    public void enterPhase(final PhaseId phase) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ConnectionAttributes attributes() {
        return this.attributes;
    }

    @Override
    public SocketAddress remoteAddress() {
        return this.peer;
    }

    @Override
    public void close() {
        // Nothing is open.
    }

    @Override
    public void onClose(final CloseListener listener) {
        // The test ends it with release.
    }
}
