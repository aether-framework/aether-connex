public static CryptoStage station(ServerKey own, TrustManager collectors)
        throws SSLException {
    SslContext context = SslContextBuilder.forClient()
            .keyManager(own.key(), own.chain())
            .trustManager(collectors)
            .endpointIdentificationAlgorithm("HTTPS")
            .protocols("TLSv1.3")
            .build();
    return handover -> {
        if (handover.leaving() != null) {
            return null;
        }
        var peer = (InetSocketAddress) handover.remoteAddress();
        return context.newHandler(ByteBufAllocator.DEFAULT,
                peer.getHostString(), peer.getPort());
    };
}
