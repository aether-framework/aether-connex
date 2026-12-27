package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A listener on the event loop that closes its connection hears nothing more from it.
 *
 * <p>The packets here all arrive in one read, so the framing layer has every one of them in hand
 * when the listener closes over the first: what reaches the listener afterwards is decided by the
 * dispatcher alone, not by whether the peer's bytes were still on their way.
 */
class NoPacketAfterCloseTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int LOGIN_ID = 0x00;

    private static final int REPLY_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LOGINS_IN_ONE_READ = 6;

    @Test
    void noPacketOfTheSameReadReachesTheListenerAfterItClosedTheConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ClosingOnTheFirst listener = new ClosingOnTheFirst(1, false);
        connex().install(channel, (phase, connection) -> listener.on(connection));

        channel.writeInbound(loginsInOneRead(LOGINS_IN_ONE_READ));

        assertThat(listener.heard).as("the first login, and none after the close it caused")
                .containsExactly("user0");
        channel.finishAndReleaseAll();
    }

    @Test
    void noPacketReachesTheListenerWhileTheCloseWaitsForAnAnswerToLeave() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ClosingOnTheFirst listener = new ClosingOnTheFirst(1, true);
        connex().install(channel, (phase, connection) -> listener.on(connection));
        channel.pipeline().addFirst("holding-writes", new HoldingWrites());
        channel.freezeTime();

        channel.writeInbound(loginsInOneRead(LOGINS_IN_ONE_READ));

        assertThat(channel.isOpen()).as("the close waits for the answer, which has not left").isTrue();
        channel.writeInbound(loginsInOneRead(LOGINS_IN_ONE_READ));
        assertThat(listener.heard).as("the first login only, from this read and from the next one")
                .containsExactly("user0");

        channel.advanceTimeBy(2, TimeUnit.SECONDS);
        channel.runScheduledPendingTasks();
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    /**
     * For every position of the login the listener closes on, with and without an answer still on its
     * way, the listener hears exactly the logins up to and including that one.
     */
    @Test
    void theListenerHearsExactlyThePacketsUpToTheOneItClosedOn() {
        for (final boolean answering : new boolean[]{false, true}) {
            for (int closingOn = 1; closingOn <= LOGINS_IN_ONE_READ; closingOn++) {
                final EmbeddedChannel channel = new EmbeddedChannel();
                final ClosingOnTheFirst listener = new ClosingOnTheFirst(closingOn, answering);
                connex().install(channel, (phase, connection) -> listener.on(connection));
                if (answering) {
                    channel.pipeline().addFirst("holding-writes", new HoldingWrites());
                }

                channel.writeInbound(loginsInOneRead(LOGINS_IN_ONE_READ));

                final List<String> expected = new ArrayList<>();
                for (int login = 0; login < closingOn; login++) {
                    expected.add("user" + login);
                }
                assertThat(listener.heard)
                        .as("closing on login %d, %s", closingOn, answering ? "with an answer on its way" : "at once")
                        .isEqualTo(expected);
                channel.finishAndReleaseAll();
            }
        }
    }

    private static ConnexChannel connex() {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LOGIN_ID,
                        Login.class, LoginListener.class, new LoginCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, REPLY_ID,
                        Reply.class, ReplyListener.class, new ReplyCodec())
                .build();
    }

    // Direct rather than heap: Netty's leak detector never sees an unpooled heap buffer.
    private static ByteBuf loginsInOneRead(final int count) {
        final ByteBuf read = Unpooled.directBuffer();
        for (int login = 0; login < count; login++) {
            final ByteBuf payload = Unpooled.directBuffer();
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(LOGIN_ID);
            body.writeString("user" + login);
            PacketBuffer.wrapping(read).writeVarInt(payload.readableBytes());
            read.writeBytes(payload);
            payload.release();
        }
        return read;
    }

    interface LoginListener extends PacketListener {

        void onLogin(Login packet);
    }

    interface ReplyListener extends PacketListener {

        void onReply(Reply packet);
    }

    record Login(String user) implements Packet<LoginListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.user);
        }

        @Override
        public void handle(final @NotNull LoginListener listener) {
            listener.onLogin(this);
        }
    }

    record Reply(String text) implements Packet<ReplyListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.text);
        }

        @Override
        public void handle(final @NotNull ReplyListener listener) {
            listener.onReply(this);
        }
    }

    record LoginCodec() implements Codec<Login> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Login value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Login decode(final @NotNull PacketBuffer buffer) {
            return new Login(buffer.readString(64));
        }
    }

    record ReplyCodec() implements Codec<Reply> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Reply value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Reply decode(final @NotNull PacketBuffer buffer) {
            return new Reply(buffer.readString(64));
        }
    }

    /**
     * Closes the connection on the login with the given number, after answering it when asked to.
     */
    private static final class ClosingOnTheFirst implements LoginListener, ReplyListener {

        private final List<String> heard = new ArrayList<>();

        private final int closingOn;

        private final boolean answering;

        private Connection connection;

        private ClosingOnTheFirst(final int closingOn, final boolean answering) {
            this.closingOn = closingOn;
            this.answering = answering;
        }

        private ClosingOnTheFirst on(final @NotNull Connection established) {
            this.connection = established;
            return this;
        }

        @Override
        public void onLogin(final Login packet) {
            this.heard.add(packet.user());
            if (this.heard.size() == this.closingOn) {
                if (this.answering) {
                    this.connection.send(new Reply("not accepted"));
                }
                this.connection.close();
            }
        }

        @Override
        public void onReply(final Reply packet) {
            // This end only answers.
        }
    }

    /**
     * Takes every write and never completes it, so that a close waiting for the last write to leave
     * keeps waiting.
     */
    private static final class HoldingWrites extends ChannelOutboundHandlerAdapter {

        private final List<Object> held = new ArrayList<>();

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
            this.held.add(message);
        }

        @Override
        public void handlerRemoved(final ChannelHandlerContext ctx) {
            for (final Object message : this.held) {
                io.netty.util.ReferenceCountUtil.release(message);
            }
            this.held.clear();
        }
    }
}
