@Override
public void onNewInterval(NewInterval change) {
    this.useInterval.accept(change.secondsBetweenReadings());
}
