connex.install(channel, (phase, connection) ->
        new LineCollector(connex, channel, connection,
                new LineHandler(log)));
