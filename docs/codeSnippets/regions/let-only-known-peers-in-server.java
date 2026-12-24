public static Connex.Server start(InetSocketAddress address,
        Map<String, String> tokens, Consumer<String> log,
        ScheduledExecutorService timer, Duration limit)
        throws IOException {
    StationTokens stations = new StationTokens(tokens);
    return Connex.server(StationProtocol.create(), address,
            StationProtocol.MAX_FRAME_LENGTH,
            new LoginDeadline(stations::isKnown, log, timer, limit));
}
