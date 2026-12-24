public DailySummary {
    readings = List.copyOf(readings);
    batteryPercent = Collections.unmodifiableMap(
            new LinkedHashMap<>(batteryPercent));
    Objects.requireNonNull(remark);
}
