package com.example.definition;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostic;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

// Deliberately outside de.splatgames.aether.connex: CollectedProblems skips every frame inside the
// framework's own packages, so a test that sat in one could not tell a location that names the
// developer's line from one that names the first framework method above it.
class RegistryDiagnosticLocationTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    // Declared and named as the phase a connection starts in wherever a test needs a definition
    // that is otherwise complete, so that the one mistake under test is the only one reported.
    private static final PhaseId START = PhaseId.of("start");

    @Test
    void aPacketFiledUnderAnUndeclaredPhaseNamesTheRegisterCallRatherThanTheBuildCall() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(START)
                .declareInitialPhase(START);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                Greeting.class, GreetingListener.class, new GreetingCodec());

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.location().getClassName())
                .isEqualTo(RegistryDiagnosticLocationTest.class.getName());
        assertThat(problem.location().getLineNumber())
                .as("the phase is checked where it is referenced, so the line is the registration "
                        + "rather than the build that soleProblemOf runs from another method")
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void aPhaseDeclaredAfterTheRegistrationThatNeededItNamesTheRegisterCall() {
        final PacketRegistry registry = new PacketRegistry().declareInitialPhase(LOGIN);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                Greeting.class, GreetingListener.class, new GreetingCodec());
        registry.declarePhase(LOGIN);

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.code().id())
                .as("declaring the phase late is one mistake at the line that got ahead of it, "
                        + "not a repeated declaration")
                .isEqualTo("AC1000");
        assertThat(problem.location().getLineNumber())
                .as("the whole reason a phase is checked at the registration rather than at the "
                        + "build is that this line is the one that has to move")
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void aDuplicateIdNamesTheSecondRegistrationRatherThanTheFirst() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Greeting.class, GreetingListener.class, new GreetingCodec());

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                Greeting.class, GreetingListener.class, new GreetingCodec());

        assertThat(soleProblemOf(registry).location().getLineNumber())
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void aTransitionNamingAnUndeclaredPhaseNamesTheTransitionRatherThanTheBuildCall() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(START)
                .declareInitialPhase(START);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.declareTransition(START, LOGIN);

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.code().id()).isEqualTo("AC1015");
        assertThat(problem.description()).contains("start", "login");
        assertThat(problem.location().getLineNumber())
                .as("the transition is checked where it is written, so the line is the one that "
                        + "has to be edited rather than the build that soleProblemOf runs")
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void aTransitionThatLowersWhatThePhaseRequiresNamesTheTransitionRatherThanEitherDeclaration() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(START, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.PLAINTEXT))
                .declareInitialPhase(START);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.declareTransition(START, LOGIN);

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.code().id()).isEqualTo("AC1018");
        assertThat(problem.location().getClassName())
                .isEqualTo(RegistryDiagnosticLocationTest.class.getName());
        assertThat(problem.location().getLineNumber())
                .as("both phase declarations are legitimate on their own and only the arrow "
                        + "between them is wrong, so the arrow is the line the report names")
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void theInitialPhaseNotDeclaredReportsAtTheBuildCallForBothTheMissingAndTheTypoBranch() {
        // Direct try/catch rather than soleProblemOf/catchThrowableOfType: AC1016 is reported from
        // inside build() itself, so whatever calls build() is what gets named, and routing that
        // call through AssertJ's own catchThrowableOfType names a line inside AssertJ rather than
        // this test - the earlier tests in this file never hit that, because their code reports
        // before build() ever runs.
        final PacketRegistry missing = new PacketRegistry().declarePhase(START);
        ProtocolDefinitionException failureMissing = null;
        final StackTraceElement hereMissing = new Throwable().getStackTrace()[0];
        try {
            missing.build();
        } catch (final ProtocolDefinitionException caught) {
            failureMissing = caught;
        }
        assertThat(failureMissing).isNotNull();
        assertThat(failureMissing.problems()).hasSize(1);
        final Diagnostic missingProblem = failureMissing.problems().getFirst();
        assertThat(missingProblem.code().id()).isEqualTo("AC1016");
        assertThat(missingProblem.location().getClassName())
                .isEqualTo(RegistryDiagnosticLocationTest.class.getName());
        assertThat(missingProblem.location().getLineNumber())
                .as("naming no initial phase at all is a property of the whole definition with no "
                        + "line of its own, so this reports at the build call")
                .isEqualTo(hereMissing.getLineNumber() + 2);

        // "play" is declared nowhere: the typo branch, where a line naming the mistake does exist -
        // the declareInitialPhase call below - and this reports at the build call anyway.
        final PacketRegistry typo = new PacketRegistry()
                .declarePhase(START)
                .declareInitialPhase(LOGIN);
        ProtocolDefinitionException failureTypo = null;
        final StackTraceElement hereTypo = new Throwable().getStackTrace()[0];
        try {
            typo.build();
        } catch (final ProtocolDefinitionException caught) {
            failureTypo = caught;
        }
        assertThat(failureTypo).isNotNull();
        assertThat(failureTypo.problems()).hasSize(1);
        final Diagnostic typoProblem = failureTypo.problems().getFirst();
        assertThat(typoProblem.code().id()).isEqualTo("AC1016");
        assertThat(typoProblem.location().getLineNumber())
                .as("declareInitialPhase(LOGIN) above is the line that has to be edited, and this "
                        + "still names the build call rather than that line - unlike AC1015, whose "
                        + "own check runs at the line that names the phase")
                .isEqualTo(hereTypo.getLineNumber() + 2);
    }

    @Test
    void thePhaseAConnectionStartsInDeclaredTwiceNamesTheSecondDeclareInitialPhaseCall() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PhaseId.of("play"))
                .declareTransition(LOGIN, PhaseId.of("play"))
                .declareInitialPhase(LOGIN);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.declareInitialPhase(PhaseId.of("play"));

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.code().id()).isEqualTo("AC1017");
        assertThat(problem.location().getLineNumber())
                .as("unlike AC1016, which is a property of the whole definition and reports at the "
                        + "build, AC1017 is reported on the spot: the second declareInitialPhase "
                        + "call is the line that has to be edited")
                .isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void everyMistakeIsReportedAtTheLineThatMadeItRatherThanAtTheBuild() {
        final PacketRegistry registry = new PacketRegistry().declareInitialPhase(LOGIN);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.declarePhase(LOGIN);
        registry.declarePhase(LOGIN);
        registry.register(PhaseId.of("play"), PacketDirection.TO_ACCEPTOR, 0x00,
                Greeting.class, GreetingListener.class, new GreetingCodec());
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                Greeting.class, GreetingListener.class, null);
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                Greeting.class, GreetingListener.class, new GreetingCodec());
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                Greeting.class, GreetingListener.class, new GreetingCodec());

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.problems())
                .extracting(problem -> problem.location().getLineNumber())
                .as("the second declaration, the undeclared phase, the missing codec and the "
                        + "duplicate id each name their own line")
                .containsExactly(here.getLineNumber() + 2,
                        here.getLineNumber() + 3,
                        here.getLineNumber() + 5,
                        here.getLineNumber() + 9);
        assertThat(failure.problems())
                .allSatisfy(problem -> assertThat(problem.location().getMethodName())
                        .isEqualTo("everyMistakeIsReportedAtTheLineThatMadeItRatherThanAtTheBuild"));
    }

    @Test
    void theRenderedMessageLinksToTheDefinitionsOwnFileAndLine() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(START)
                .declareInitialPhase(START);

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                Greeting.class, GreetingListener.class, new GreetingCodec());

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.getMessage())
                .contains("RegistryDiagnosticLocationTest.java:" + (here.getLineNumber() + 1));
    }

    private static Diagnostic soleProblemOf(final PacketRegistry registry) {
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).isNotNull();
        final List<Diagnostic> problems = failure.problems();
        assertThat(problems).hasSize(1);
        return problems.getFirst();
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
    }

    record Greeting(String text) implements Packet<GreetingListener> {

        @Override
        public void write(final PacketBuffer buffer) {
            buffer.writeString(this.text);
        }

        @Override
        public void handle(final GreetingListener listener) {
            listener.onGreeting(this);
        }
    }

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final PacketBuffer buffer, final Greeting value) {
            buffer.writeString(value.text());
        }

        @Override
        public Greeting decode(final PacketBuffer buffer) {
            return new Greeting(buffer.readString(32));
        }
    }
}
