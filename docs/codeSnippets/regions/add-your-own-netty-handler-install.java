@Override
protected void initChannel(Channel channel) {
    ChannelPipeline pipeline = channel.pipeline();
    pipeline.addLast(PipelineSlots.userSlot("silence"),
            new ReadTimeoutHandler(this.silenceMillis,
                    TimeUnit.MILLISECONDS));
    Connection connection = this.connex.install(channel, this.listeners);
    pipeline.addBefore(PipelineSlots.PACKET_DISPATCHER,
            PipelineSlots.USER_HANDLER,
            new FrameCounter(this.received, this.sent));
    pipeline.addLast(PipelineSlots.userSlot("failures"),
            new FailureLog(connection, this.log));
}
