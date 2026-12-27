private static void check(int sent, Integer answer)
        throws TimeoutException {
    if (answer == null) {
        throw new TimeoutException("no answer to part " + sent);
    }
    if (answer == PhotoSender.CLOSED) {
        throw new IllegalStateException("closed at part " + sent);
    }
    if (answer != sent) {
        throw new IllegalStateException(
                "part " + sent + " was answered with " + answer);
    }
}
