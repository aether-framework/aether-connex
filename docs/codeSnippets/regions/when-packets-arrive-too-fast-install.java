Connection connection = connex.install(channel,
        (phase, c) -> new Collector(c, login -> true, r -> { }));
channel.pipeline().addLast(new SlowReaderGuard(500));
