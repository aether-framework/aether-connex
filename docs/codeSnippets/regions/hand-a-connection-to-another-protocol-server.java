public final class LineCollector implements LoginListener {

    private final ConnexChannel connex;
    private final Channel channel;
    private final Connection connection;
    private final ChannelHandler lines;
    private boolean decided;

    public LineCollector(ConnexChannel connex, Channel channel,
                         Connection connection, ChannelHandler lines) {
        this.connex = connex;
        this.channel = channel;
        this.connection = connection;
        this.lines = lines;
    }

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!login.equals(new Login("north-pier", "secret"))) {
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.channel.pipeline().addLast(
                new LineBasedFrameDecoder(256, true, true),
                new StringDecoder(StandardCharsets.UTF_8), this.lines);
        this.connex.uninstall(this.channel);
    }
}
