return new ChannelInitializer<>() {
    @Override
    protected void initChannel(Channel channel) {
        Connection connection = connex.install(channel, listeners);
        channel.pipeline().addLast(
                PipelineSlots.userSlot("failure-log"),
                new FailureLog(connection, log));
    }
};
