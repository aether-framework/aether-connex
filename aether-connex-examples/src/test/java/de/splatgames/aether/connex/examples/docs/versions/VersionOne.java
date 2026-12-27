package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_ACCEPTOR;
import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_INITIATOR;

/** Both ends as they were built when version 1 was the only one. */
final class VersionOne {

    private static final PhaseId REPORTING = PhaseId.of("reporting");

    private VersionOne() {
    }

    static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(VersionedProtocol.HELLO)
                .declarePhase(VersionedProtocol.LOGIN)
                .declarePhase(REPORTING)
                .declareInitialPhase(VersionedProtocol.HELLO)
                .declareTransition(VersionedProtocol.HELLO, VersionedProtocol.LOGIN)
                .declareTransition(VersionedProtocol.LOGIN, REPORTING)
                .register(VersionedProtocol.HELLO, TO_ACCEPTOR, 0, Hello.class, HelloListener.class, Hello.CODEC)
                .register(VersionedProtocol.HELLO, TO_INITIATOR, 0,
                        Welcome.class, WelcomeListener.class, Welcome.CODEC)
                .register(VersionedProtocol.LOGIN, TO_ACCEPTOR, 0, Login.class, LoginListener.class, Login.CODEC)
                .register(VersionedProtocol.LOGIN, TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(REPORTING, TO_ACCEPTOR, 1, Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING, TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, ReadingStored.CODEC)
                .build();
    }

    /** The collector of version 1. */
    record Collector(Connection connection, Consumer<Reading> store)
            implements HelloListener, LoginListener, ReadingListener {

        @Override
        public void onHello(Hello hello) {
            this.connection.send(new Welcome(Math.min(hello.version(), 1)));
            this.connection.enterPhase(VersionedProtocol.LOGIN);
        }

        @Override
        public void onLogin(Login login) {
            this.connection.send(new LoginAccepted(60));
            this.connection.enterPhase(REPORTING);
        }

        @Override
        public void onReading(Reading reading) {
            this.store.accept(reading);
            this.connection.send(new ReadingStored(reading.number()));
        }
    }

    /** The station of version 1. */
    record Station(Connection connection, Login login, CompletableFuture<Integer> ready,
                   Consumer<ReadingStored> stored)
            implements WelcomeListener, LoginAnswerListener, ReadingAnswerListener {

        @Override
        public void onWelcome(Welcome welcome) {
            this.connection.enterPhase(VersionedProtocol.LOGIN);
            this.connection.send(this.login);
        }

        @Override
        public void onLoginAccepted(LoginAccepted answer) {
            this.connection.enterPhase(REPORTING);
            this.ready.complete(1);
        }

        @Override
        public void onReadingStored(ReadingStored answer) {
            this.stored.accept(answer);
        }
    }
}
