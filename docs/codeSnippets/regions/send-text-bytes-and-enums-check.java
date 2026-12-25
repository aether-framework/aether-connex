public Notice {
    if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
        throw new IllegalArgumentException("text: at most 200 bytes");
    }
    if (signature.length > MAX_SIGNATURE_BYTES) {
        throw new IllegalArgumentException("signature: at most 64 bytes");
    }
}
