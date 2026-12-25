return new ChannelInitializer<>() {
    @Override
    protected void initChannel(Channel channel) {
        connex.install(channel, MeasuredCollector.listeners(
                counters, login -> login.token().equals("secret")));
        channel.pipeline().addLast(
                PipelineSlots.userSlot("refusal-counter"),
                new MeasuredCollector.RefusalCounter(counters));
    }
};
