SslHandler tls() {
    return (SslHandler) this.channel.pipeline()
            .get(PipelineSlots.ENCRYPTION_HANDOVER);
}

TranscriptBinding binding(Connection connection) {
    return TranscriptBinding.over(tls().engine().getSession(),
            ConnexChannel.prologueDigest(connection));
}
