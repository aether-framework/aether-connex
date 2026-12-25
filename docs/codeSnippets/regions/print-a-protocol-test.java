@Test
void theTableIsTheOneInTheFile() throws IOException {
    try (InputStream file =
            getClass().getResourceAsStream("station-table.txt")) {
        assertThat(file)
                .hasContent(StationProtocol.create().describe());
    }
}
