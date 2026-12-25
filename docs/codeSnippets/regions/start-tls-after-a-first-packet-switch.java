void startTls(Connection connection) {
    CryptoInstaller.handOverBeforeEntering(this.channel, connection,
            CONFIRMING, this.stage, this.role);
    connection.enterPhase(CONFIRMING);
}
