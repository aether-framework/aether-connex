/** Closes a channel that has no protocol when the time is up. */
public void watch(Channel accepted) {
    ScheduledFuture<?> deadline = this.timer.schedule(() -> {
        if (accepted.pipeline()
                .get(PipelineSlots.PACKET_DISPATCHER) == null) {
            accepted.close();
        }
    }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
    accepted.closeFuture().addListener(closed -> deadline.cancel(false));
}
