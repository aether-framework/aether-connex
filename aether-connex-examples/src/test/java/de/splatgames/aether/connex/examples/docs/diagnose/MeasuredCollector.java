package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.function.Predicate;

/** Where the numbers of a collector are taken. */
final class MeasuredCollector {

    private MeasuredCollector() {
    }

    // @start region="measure-factory"
    static ListenerFactory listeners(StationCounters counters,
                                     Predicate<Login> known) {
        return (phase, connection) -> {
            if (phase.equals(StationProtocol.LOGIN)) {
                counters.connected(connection);
            }
            return new Collector(connection, known, counters::received);
        };
    }
    // @end

    // @start region="measure-refusals"
    static final class RefusalCounter extends ChannelInboundHandlerAdapter {

        private final StationCounters counters;

        RefusalCounter(StationCounters counters) {
            this.counters = counters;
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx,
                                    Throwable cause) {
            if (cause instanceof ProtocolViolationException refusal) {
                this.counters.refused(refusal.code());
            }
            ctx.fireExceptionCaught(cause);
        }
    }
    // @end
}
