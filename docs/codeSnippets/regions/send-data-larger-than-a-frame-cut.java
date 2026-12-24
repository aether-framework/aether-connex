public static PhotoPart of(byte[] photo, int index) {
    int from = index * MAX_BYTES;
    int to = Math.min(from + MAX_BYTES, photo.length);
    return new PhotoPart(index, to == photo.length,
            Arrays.copyOfRange(photo, from, to));
}
