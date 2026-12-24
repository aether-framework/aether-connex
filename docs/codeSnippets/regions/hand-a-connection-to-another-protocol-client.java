public final class LineStation implements LoginAnswerListener {

    private final ConnexChannel connex;
    private final Channel channel;

    public LineStation(ConnexChannel connex, Channel channel) {
        this.connex = connex;
        this.channel = channel;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connex.uninstall(this.channel);
        this.channel.pipeline().addLast(
                new StringEncoder(StandardCharsets.UTF_8));
        this.channel.writeAndFlush("battery low\nfan stopped\n");
    }
}
