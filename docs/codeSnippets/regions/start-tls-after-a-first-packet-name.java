/** Whether the certificate of the peer names the station of the login. */
static boolean belongsTo(Channel channel, Login login) {
    try {
        return commonNames(channel).equals(List.of(login.station()));
    } catch (SSLPeerUnverifiedException | InvalidNameException missing) {
        return false;
    }
}

/** The certificate of a station has exactly one common name (CN). */
static List<Object> commonNames(Channel channel)
        throws SSLPeerUnverifiedException, InvalidNameException {
    SslHandler tls = (SslHandler) channel.pipeline()
            .get(PipelineSlots.ENCRYPTION_HANDOVER);
    X509Certificate certificate = (X509Certificate) tls.engine().getSession()
            .getPeerCertificates()[0];
    LdapName owner = new LdapName(
            certificate.getSubjectX500Principal().getName());
    return owner.getRdns().stream()
            .filter(part -> part.getType().equalsIgnoreCase("CN"))
            .map(Rdn::getValue)
            .toList();
}
