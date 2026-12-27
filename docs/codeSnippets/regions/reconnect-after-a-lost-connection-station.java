public final class NumberedStation
        implements LoginAnswerListener, NumberedAnswerListener {

    private final Connection connection;
    private final CompletableFuture<LoginAccepted> ready;
    private final Consumer<NumberedAnswer> answered;

    public NumberedStation(Connection connection,
                           CompletableFuture<LoginAccepted> ready,
                           Consumer<NumberedAnswer> answered) {
        this.connection = connection;
        this.ready = ready;
        this.answered = answered;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.ready.complete(answer);
    }

    @Override
    public void onNumberedAnswer(NumberedAnswer answer) {
        this.answered.accept(answer);
    }
}
