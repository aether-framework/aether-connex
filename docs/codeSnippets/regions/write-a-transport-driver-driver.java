public final class Ipv4TransportDriver implements TransportDriver {

    @Override
    public String name() {
        return "nio-ipv4";
    }

    @Override
    public int preference() {
        return PREFERENCE_PORTABLE - 1;
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public Throwable unavailabilityCause() {
        return null;
    }

    @Override
    public IoHandlerFactory ioHandlerFactory() {
        return NioIoHandler.newFactory();
    }

    @Override
    public Class<? extends ServerChannel> serverChannelType() {
        return Ipv4ServerChannel.class;
    }

    @Override
    public Class<? extends Channel> clientChannelType() {
        return Ipv4Channel.class;
    }
}
