@Test
void theTableIsTheOneInTheFile() throws IOException {
    assertThat(StationProtocol.create().describe() + "\n")
            .isEqualTo(Output.of("station-table.txt"));
}
