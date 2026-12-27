/** Lets a station in, from any thread, in one step. */
public static void acceptInOneStep(Connection connection) {
    connection.sendAndRequestPhase(new LoginAccepted(60), REPORTING);
}
