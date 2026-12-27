public static Connex.Server start(InetSocketAddress address,
                                  Consumer<byte[]> finished)
        throws Exception {
    return Connex.server(PhotoProtocol.create(), address,
            PhotoProtocol.MAX_FRAME_LENGTH, (phase, connection) ->
                    new PhotoReceiver(connection, finished));
}
