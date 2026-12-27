public final class Ipv4ServerChannel extends NioServerSocketChannel {

    public Ipv4ServerChannel() {
        super(SelectorProvider.provider(), SocketProtocolFamily.INET);
    }
}
