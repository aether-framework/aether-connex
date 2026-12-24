static String stationName(Channel channel) throws SSLPeerUnverifiedException {
    SslHandler tls = (SslHandler) channel.pipeline()
            .get(PipelineSlots.ENCRYPTION_HANDOVER);
    X509Certificate certificate = (X509Certificate) tls.engine().getSession()
            .getPeerCertificates()[0];
    return certificate.getSubjectX500Principal().getName();
}
