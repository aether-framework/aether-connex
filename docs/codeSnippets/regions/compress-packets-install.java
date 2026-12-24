static Connection install(ConnexChannel connex, Channel channel,
        BiFunction<Connection, CompressionHandler, PacketListener> listeners,
        Consumer<Throwable> failures) {
    CompressionHandler compression = new CompressionHandler();
    Connection connection = connex.install(channel,
            (phase, established) -> listeners.apply(established, compression));
    channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER,
            PipelineSlots.USER_HANDLER, compression);
    channel.pipeline().addLast(new ConnectionFailures(failures));
    return connection;
}
