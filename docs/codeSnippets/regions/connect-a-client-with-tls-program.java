public final class SecureStationProgram {

    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("STOREPASS").toCharArray();
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
        try (SecureStation station = new SecureStation(
                TrustedAuthorities.in(Path.of(args[0]), password))) {
            Connection connection = station.connect(
                    "localhost", Integer.parseInt(args[1]),
                    (phase, own) -> new Station(own, ready, stored::complete),
                    line -> System.out.println("Refused: " + line));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            connection.send(new Reading(1, -125));
            System.out.println(stored.get(5, TimeUnit.SECONDS));
            connection.close();
        }
    }
}
