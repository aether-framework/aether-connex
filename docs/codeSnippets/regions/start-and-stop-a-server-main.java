public static void main(String[] args) throws IOException {
    CollectorServer collector = new CollectorServer(
            new InetSocketAddress(4100),
            login -> login.equals(new Login("north-pier", "secret")),
            reading -> System.out.println("Stored " + reading));
    Runtime.getRuntime().addShutdownHook(new Thread(collector::close));
    System.out.println("Listening on " + collector.address());
}
