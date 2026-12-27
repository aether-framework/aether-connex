package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;

import java.net.InetSocketAddress;
import java.util.function.Consumer;

/** The server that receives photos. */
public final class PhotoCollector {

    private PhotoCollector() {
    }

    // @start region="send-data-larger-than-a-frame-collector"
    public static Connex.Server start(InetSocketAddress address,
                                      Consumer<byte[]> finished)
            throws Exception {
        return Connex.server(PhotoProtocol.create(), address,
                PhotoProtocol.MAX_FRAME_LENGTH, (phase, connection) ->
                        new PhotoReceiver(connection, finished));
    }
    // @end
}
