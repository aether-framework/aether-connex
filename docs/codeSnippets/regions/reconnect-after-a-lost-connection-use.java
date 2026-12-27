UnconfirmedReadings readings = new UnconfirmedReadings(
        new ReadingNumbers(folder.resolve("next-number")));
StationLink link = new StationLink(host, port, login, readings);
readings.report(-125);
