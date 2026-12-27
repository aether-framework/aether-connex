public static CryptoStage collector(ServerKey own) throws SSLException {
    SslContext context = SslContextBuilder.forServer(own.key(), own.chain())
            .protocols("TLSv1.3")
            .build();
    return handover -> handover.entering().equals(CONFIRMING)
            ? context.newHandler(ByteBufAllocator.DEFAULT) : null;
}

public static CryptoStage station(TrustManager collectors)
        throws SSLException {
    SslContext context = SslContextBuilder.forClient()
            .trustManager(collectors)
            .endpointIdentificationAlgorithm("HTTPS")
            .protocols("TLSv1.3")
            .build();
    return handover -> {
        if (!handover.entering().equals(CONFIRMING)) {
            return null;
        }
        var peer = (InetSocketAddress) handover.remoteAddress();
        return context.newHandler(ByteBufAllocator.DEFAULT,
                peer.getHostString(), peer.getPort());
    };
}
