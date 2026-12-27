public static CryptoStage collector(ServerKey own, TrustManager stations)
        throws SSLException {
    SslContext context = SslContextBuilder.forServer(own.key(), own.chain())
            .trustManager(stations)
            .clientAuth(ClientAuth.REQUIRE)
            .protocols("TLSv1.3")
            .build();
    return handover -> handover.leaving() == null
            ? context.newHandler(ByteBufAllocator.DEFAULT) : null;
}
