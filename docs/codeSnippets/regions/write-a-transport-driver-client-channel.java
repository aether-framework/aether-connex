public final class Ipv4Channel extends NioSocketChannel {

    public Ipv4Channel() {
        super(SelectorProvider.provider(), SocketProtocolFamily.INET);
    }
}
