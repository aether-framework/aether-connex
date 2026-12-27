public static final int THRESHOLD = 256;
public static final int MAX_PACKET_LENGTH = 64 * 1024;
public static final int MAX_FRAME_LENGTH =
        3 + (int) Zstd.compressBound(MAX_PACKET_LENGTH);
