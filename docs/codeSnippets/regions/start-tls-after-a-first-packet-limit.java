record TlsSwitch(Channel channel, CryptoStage stage,
                 CryptoHandover.Role role, ScheduledFuture<?> deadline) {

    /** Closes the channel unless {@code loggedIn} is called in time. */
    static TlsSwitch on(Channel channel, CryptoStage stage,
                        CryptoHandover.Role role, Duration limit) {
        ScheduledFuture<?> deadline = channel.eventLoop().schedule(() -> {
            channel.close();
        }, limit.toMillis(), TimeUnit.MILLISECONDS);
        channel.closeFuture().addListener(closed -> deadline.cancel(false));
        return new TlsSwitch(channel, stage, role, deadline);
    }

    void loggedIn() {
        this.deadline.cancel(false);
    }
