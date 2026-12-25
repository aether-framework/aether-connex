package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.examples.docs.diagnose.FailureLog;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandlerTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void theHandlersStandAroundThoseOfConnexAndSeeWhatTheyShould() throws Exception {
        final LongAdder received = new LongAdder();
        final LongAdder sent = new LongAdder();
        final BlockingQueue<String> log = new LinkedBlockingQueue<>();
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Channel listening = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new HandlerInitializer(connex,
                            (phase, connection) -> new Collector(connection, login -> true, reading -> { }),
                            1_000, received, sent, (line, failure) -> log.add(line)))
                    .bind(ANY_PORT).sync().channel();
            final InetSocketAddress address = (InetSocketAddress) listening.localAddress();
            final Connection station = Connex.client(StationProtocol.create(), address,
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Station(connection, ready, answer -> { }));
            station.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            assertThat(received.sum()).isEqualTo(19);
            assertThat(sent.sum()).isEqualTo(2);
            assertThat(log.poll(5, TimeUnit.SECONDS))
                    .startsWith("Silent Connection[peer=").endsWith(", phase=reporting]");

            try (Socket stranger = new Socket(address.getAddress(), address.getPort())) {
                stranger.getOutputStream().write(new byte[]{1, 5});
                assertThat(log.poll(5, TimeUnit.SECONDS))
                        .contains("AC4010").endsWith(", phase=login]");
                stranger.setSoTimeout(5_000);
                assertThat(stranger.getInputStream().read()).isEqualTo(-1);
            }
        } finally {
            group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
        }
    }

    @Test
    void theHandlersHaveTheirPlacesInThePipeline() {
        final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(new HandlerInitializer(connex,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { }),
                60_000, new LongAdder(), new LongAdder(), (line, failure) -> { }));
        assertThat(channel.pipeline().names()).startsWith("silence", PipelineSlots.FRAME_DECODER,
                PipelineSlots.FRAME_ENCODER, PipelineSlots.USER_HANDLER, PipelineSlots.PACKET_DISPATCHER,
                "failures");
        channel.finishAndReleaseAll();
    }

    @Test
    void aFailureInAHandlerOfTheApplicationEndsTheConnection() {
        final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> stored = new LinkedBlockingQueue<>();
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = connex.install(channel,
                (phase, installing) -> new Collector(installing, login -> true,
                        reading -> stored.add(reading.number())));
        channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER,
                new SimpleChannelInboundHandler<ByteBuf>() {
                    @Override
                    protected void channelRead0(final ChannelHandlerContext context, final ByteBuf frame) {
                        throw new IllegalStateException("a mistake in the handler");
                    }
                });
        channel.pipeline().addLast(new FailureLog(connection, (line, failure) -> failures.add(failure)));
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[]{3, 1, 1, 0}));
        assertThat(failures.poll()).hasMessage("a mistake in the handler");
        assertThat(channel.isOpen()).isFalse();
        assertThat(stored).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void theNamesOfTheFrameworkAreRefused() {
        assertThatThrownBy(() -> PipelineSlots.userSlot(PipelineSlots.FRAME_DECODER))
                .hasMessageContaining("AC1012");
    }
}
