public static void main(String[] args) throws IOException {
    Path output = Path.of(args[0]);
    boolean refused = false;
    for (String file : Arrays.copyOfRange(args, 1, args.length)) {
        Parser.Result result;
        try (InputStream in = Files.newInputStream(Path.of(file))) {
            result = Parser.parse(in, 10_000, 500);
        }
        for (Parser.Problem problem : result.problems()) {
            refused = true;
            System.err.println(file + ":" + problem.position().line()
                    + ":" + problem.position().column()
                    + ": " + problem.code()
                    + "\n  " + problem.description()
                    + "\n  Fix: " + problem.action());
        }
        if (result.problems().isEmpty()) {
            write(result.schema(), output);
        }
    }
    if (refused) {
        System.exit(1);
    }
}
