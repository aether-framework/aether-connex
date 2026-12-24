server.install(channel, (phase, connection) ->
        new LineCollector(server, channel, connection,
                new LineHandler(lines::add)));
