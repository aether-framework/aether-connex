public static void upload(InetSocketAddress collector, byte[] photo,
                          Duration forOneAnswer, Duration forThePhoto)
        throws Exception {
    long end = System.nanoTime() + forThePhoto.toNanos();
    BlockingQueue<Integer> answers = new ArrayBlockingQueue<>(2);
    Connection connection = Connex.client(PhotoProtocol.create(),
            collector, PhotoProtocol.MAX_FRAME_LENGTH,
            (phase, opened) -> new PhotoSender(opened, answers));
    try {
        PhotoPart part;
        int index = 0;
        do {
            part = PhotoPart.of(photo, index);
            connection.send(part);
            long wait = Math.min(forOneAnswer.toNanos(),
                    end - System.nanoTime());
            check(index, answers.poll(wait, TimeUnit.NANOSECONDS));
            index++;
        } while (!part.last());
    } finally {
        connection.close();
    }
}
