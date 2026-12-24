public DailySummary {
    readings = List.copyOf(readings);
    batteryPercent = Collections.unmodifiableMap(
            new LinkedHashMap<>(batteryPercent));
}
