/** Whether the certificate of the peer names the station of the login. */
static boolean belongsTo(Channel channel, Login login) {
    try {
        return stationName(channel).equals("CN=" + login.station());
    } catch (SSLPeerUnverifiedException missing) {
        return false;
    }
}

static String stationName(Channel channel) throws SSLPeerUnverifiedException {
    SslHandler tls = (SslHandler) channel.pipeline()
            .get(PipelineSlots.ENCRYPTION_HANDOVER);
    X509Certificate certificate = (X509Certificate) tls.engine().getSession()
            .getPeerCertificates()[0];
    return certificate.getSubjectX500Principal().getName();
}
