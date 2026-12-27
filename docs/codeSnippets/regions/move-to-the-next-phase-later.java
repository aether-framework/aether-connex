/** Lets a station in, from any thread. */
public static void accept(Connection connection) {
    connection.requestPhase(REPORTING);
    connection.send(new LoginAccepted(60));
}
