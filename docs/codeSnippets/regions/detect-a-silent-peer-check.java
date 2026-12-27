InetSocketAddress address = server.localAddress();
try (Socket silent = new Socket(address.getAddress(),
        address.getPort())) {
    silent.setSoTimeout(5_000);
    byte[] signs = silent.getInputStream().readAllBytes();
    assertThat(signs).startsWith(1, 9);
}
