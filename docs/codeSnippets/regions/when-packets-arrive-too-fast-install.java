Connection connection = connex.install(channel, listeners);
channel.pipeline().addLast(
        new SlowReaderGuard(limitMillis));
