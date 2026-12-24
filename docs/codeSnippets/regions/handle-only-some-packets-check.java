connection.send(new Reading(1, -125));
connection.send(new StationStatus(1, 0, false, Power.SOLAR, "calm"));
connection.send(new StationStatus(2, 0, true, Power.SOLAR, "storm"));

assertThat(alarms.poll(5, TimeUnit.SECONDS).remark())
        .isEqualTo("storm");
