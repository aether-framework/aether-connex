package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ProtocolTransitionQueryCostTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final List<String> BOXING_TYPES = List.of(
            "java/lang/Boolean",
            "java/lang/Byte",
            "java/lang/Character",
            "java/lang/Short",
            "java/lang/Integer",
            "java/lang/Long",
            "java/lang/Float",
            "java/lang/Double");

    private static final String STRING_CONCAT_FACTORY = "java/lang/invoke/StringConcatFactory";

    private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";

    private static final String PROTOCOL_INTERNAL_NAME =
            "de/splatgames/aether/connex/api/registry/Protocol";

    private static final String TRANSITION_QUERY = "allowsTransition";

    @Test
    void askingWhetherOnePhaseMayFollowAnotherAllocatesNothing() {
        assertThat(allocationsIn(Protocol.class, List.of(TRANSITION_QUERY, "initialPhase")))
                .as("a phase change asks this question once and a wrong answer decodes every "
                        + "following packet against the wrong table, so the answer is looked up "
                        + "rather than computed and the lookup builds nothing to look in")
                .isEmpty();
    }

    @Test
    void theAllocationScanSeesAnAllocationWrittenStraightIntoTheMethod() {
        assertThat(allocationsIn(AllocatesDirectly.class, List.of(TRANSITION_QUERY)))
                .as("a scan that reported this fixture clean would report anything clean")
                .isNotEmpty();
    }

    @Test
    void theAllocationScanFollowsAnAllocationHiddenInsideALambdaBody() {
        // The allocation lives in the synthetic method the lambda compiles to, so a scan reading
        // only this method's own instructions sees an invokedynamic and nothing else.
        assertThat(allocationsIn(AllocatesInsideALambda.class, List.of(TRANSITION_QUERY)))
                .as("a scan that cannot follow invokedynamic into the body it names would report "
                        + "this fixture clean, which is the blind spot this fixture exists for")
                .isNotEmpty();
    }

    @Test
    void theAllocationScanSeesTheStringATransitionQueryHasNoBusinessBuilding() {
        assertThat(allocationsIn(BuildsAString.class, List.of(TRANSITION_QUERY)))
                .as("string concatenation compiles to an invokedynamic rather than to a new, and a "
                        + "scan that only looked for new would call this method allocation-free")
                .isNotEmpty();
    }

    @Test
    void theAllocationScanSeesACapturingLambdaAsAnAllocationAtTheCallSite() {
        // A capturing lambda allocates at the call site whether or not its synthetic body holds
        // anything this scan would otherwise flag - the object it allocates carries the capture,
        // and neither NewObjectInstruction nor a Map/boxing call inside the body has to appear for
        // that cost to be real. A scan that treats every invokedynamic as a doorway and never as a
        // hit on its own would call this fixture clean, which is the blind spot this test is for.
        assertThat(allocationsIn(AllocatesACapturingLambda.class, List.of(TRANSITION_QUERY)))
                .as("a capturing lambda allocates a holder for what it captured, at the call site, "
                        + "and a scan that only ever opened the synthetic body would report this "
                        + "fixture clean because that body has nothing of its own to flag")
                .isNotEmpty();
    }

    @Test
    void noProductionClassInThisModuleAsksWhetherOnePhaseMayFollowAnother() {
        // What this module can check about itself: nothing it compiles consults the transition
        // question at all, so it is on no path here, per-packet or otherwise. The engine's own
        // per-packet path lives in aether-connex-core and is that module's to scan.
        assertThat(classesCallingTheTransitionQuery(productionClassFiles()))
                .as("a phase change is where this question belongs; anything else asking it is "
                        + "asking it more often than a phase changes")
                .isEmpty();
    }

    @Test
    void theScanThatFindsNoCallerFindsOneThatIsThere() {
        assertThat(classesCallingTheTransitionQuery(List.of(classFileOf(AsksTheQuestion.class))))
                .as("the claim above is that no production class calls it, and a scan that could "
                        + "not see a call at all would make that claim about nothing")
                .containsExactly(AsksTheQuestion.class.getName());
    }

    private static List<String> classesCallingTheTransitionQuery(final @NotNull List<byte[]> classFiles) {
        final List<String> callers = new ArrayList<>();
        for (final byte[] bytes : classFiles) {
            final ClassModel model = ClassFile.of().parse(bytes);
            final boolean calls = model.methods().stream()
                    .flatMap(method -> method.code().stream())
                    .flatMap(code -> code.elementStream())
                    .anyMatch(element -> element instanceof final InvokeInstruction invoke
                            && invoke.owner().asInternalName().equals(PROTOCOL_INTERNAL_NAME)
                            && invoke.name().stringValue().equals(TRANSITION_QUERY));
            if (calls) {
                callers.add(model.thisClass().asInternalName().replace('/', '.'));
            }
        }
        return callers;
    }

    private static List<byte[]> productionClassFiles() {
        final CodeSource codeSource = Protocol.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("the protocol must have been loaded from a location on disk")
                .isNotNull();
        try {
            final Path classes = Path.of(codeSource.getLocation().toURI());
            try (Stream<Path> files = Files.walk(classes)) {
                final List<byte[]> classFiles = files
                        .filter(file -> file.getFileName().toString().endsWith(".class"))
                        .map(ProtocolTransitionQueryCostTest::readAllBytes)
                        .toList();
                assertThat(classFiles)
                        .as("this module's compiled classes must be where the reactor puts them, "
                                + "or this scan reads nothing and reports nothing")
                        .isNotEmpty();
                return classFiles;
            }
        } catch (final URISyntaxException | IOException e) {
            throw new IllegalStateException("Failed to read this module's compiled classes.", e);
        }
    }

    private static byte[] readAllBytes(final @NotNull Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Follows a call out of a named method into a lambda body compiled in the same class, the way
    // the encoder's own map scan does one module out: javac puts the body in a synthetic method the
    // bootstrap arguments name, so an allocation written inside a lambda is invisible to a scan that
    // stops at the invokedynamic. A call leaving the class file being scanned is not followed, there
    // being no source to read once the owner is a type this scan was not pointed at.
    private static List<String> allocationsIn(final @NotNull Class<?> type,
                                              final @NotNull List<String> methodNames) {
        final ClassModel model = ClassFile.of().parse(classFileOf(type));
        final List<String> hits = new ArrayList<>();
        final Set<String> seenNames = new LinkedHashSet<>();
        final Set<String> visitedMethods = new HashSet<>();
        for (final MethodModel method : model.methods()) {
            final String name = method.methodName().stringValue();
            if (!methodNames.contains(name)) {
                continue;
            }
            seenNames.add(name);
            scanMethod(model, method, hits, visitedMethods);
        }
        assertThat(seenNames)
                .as("every method this scan was pointed at has to exist on " + type.getName()
                        + ", or a rename would silently turn the scan into a scan of nothing")
                .containsExactlyInAnyOrderElementsOf(new LinkedHashSet<>(methodNames));
        return hits;
    }

    private static void scanMethod(final @NotNull ClassModel model,
                                   final @NotNull MethodModel method,
                                   final @NotNull List<String> hits,
                                   final @NotNull Set<String> visitedMethods) {
        // Name and descriptor together, because a bridge method shares a name with the method it
        // bridges to and matching on the name alone would call the second one already scanned.
        final String identity = method.methodName().stringValue() + method.methodType().stringValue();
        if (!visitedMethods.add(identity)) {
            return;
        }
        final String where = method.methodName().stringValue();
        method.code().ifPresent(code -> {
            for (final CodeElement element : code) {
                switch (element) {
                    case final NewObjectInstruction created ->
                            hits.add(where + " creates " + created.className().asInternalName());
                    case final NewReferenceArrayInstruction created ->
                            hits.add(where + " creates an array of "
                                    + created.componentType().asInternalName());
                    case final NewPrimitiveArrayInstruction created ->
                            hits.add(where + " creates a " + created.typeKind() + " array");
                    case final NewMultiArrayInstruction created ->
                            hits.add(where + " creates a multi-dimensional "
                                    + created.arrayType().asInternalName());
                    case final InvokeInstruction invoke -> {
                        if (isBoxing(invoke)) {
                            hits.add(where + " boxes through " + invoke.owner().asInternalName());
                        }
                    }
                    case final InvokeDynamicInstruction indy -> {
                        if (isStringConcatenation(indy)) {
                            hits.add(where + " concatenates a string");
                        } else {
                            if (isCapturingLambda(indy)) {
                                hits.add(where + " allocates a capturing lambda");
                            }
                            followInvokeDynamic(model, indy, hits, visitedMethods);
                        }
                    }
                    default -> {
                        // Every other instruction leaves nothing on the heap for a collector.
                    }
                }
            }
        });
    }

    private static void followInvokeDynamic(final @NotNull ClassModel model,
                                            final @NotNull InvokeDynamicInstruction indy,
                                            final @NotNull List<String> hits,
                                            final @NotNull Set<String> visitedMethods) {
        for (final ConstantDesc argument : indy.bootstrapArgs()) {
            if (!(argument instanceof final DirectMethodHandleDesc handle)
                    || !model.thisClass().matches(handle.owner())) {
                continue;
            }
            findMethod(model, handle.methodName(), handle.lookupDescriptor())
                    .ifPresent(target -> scanMethod(model, target, hits, visitedMethods));
        }
    }

    private static Optional<MethodModel> findMethod(final @NotNull ClassModel model,
                                                    final @NotNull String name,
                                                    final @NotNull String descriptor) {
        return model.methods().stream()
                .filter(candidate -> candidate.methodName().stringValue().equals(name)
                        && candidate.methodType().stringValue().equals(descriptor))
                .findFirst();
    }

    private static boolean isBoxing(final @NotNull InvokeInstruction invoke) {
        return invoke.name().stringValue().equals("valueOf")
                && BOXING_TYPES.contains(invoke.owner().asInternalName());
    }

    private static boolean isStringConcatenation(final @NotNull InvokeDynamicInstruction indy) {
        return indy.bootstrapMethod().owner().descriptorString()
                .equals("L" + STRING_CONCAT_FACTORY + ";");
    }

    // A capturing lambda allocates the object LambdaMetafactory hands back at the call site, to
    // hold what it captured - that cost is real whether or not the synthetic body it names does
    // anything this scan would otherwise flag, so it is a hit here rather than only a doorway
    // followInvokeDynamic opens. What tells a capturing lambda from a non-capturing one is the
    // invokedynamic call site's own descriptor: its parameters are exactly the captured values, and
    // a non-capturing lambda's call site takes none.
    private static boolean isCapturingLambda(final @NotNull InvokeDynamicInstruction indy) {
        return indy.bootstrapMethod().owner().descriptorString().equals("L" + LAMBDA_METAFACTORY + ";")
                && !indy.typeSymbol().parameterList().isEmpty();
    }

    private static byte[] classFileOf(final @NotNull Class<?> type) {
        final String resource = type.getName().replace('.', '/') + ".class";
        try (InputStream bytes = type.getClassLoader().getResourceAsStream(resource)) {
            assertThat(bytes).as("the class file of " + type.getName() + " must be readable")
                    .isNotNull();
            return bytes.readAllBytes();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static final class AllocatesDirectly {

        boolean allowsTransition(final PhaseId from, final PhaseId to) {
            return new ArrayList<>(List.of(from)).contains(to);
        }
    }

    static final class AllocatesInsideALambda {

        boolean allowsTransition(final PhaseId from, final PhaseId to) {
            final Supplier<List<PhaseId>> reachable = () -> new ArrayList<>(List.of(from));
            return reachable.get().contains(to);
        }
    }

    static final class BuildsAString {

        boolean allowsTransition(final PhaseId from, final PhaseId to) {
            return (from.name() + "->" + to.name()).isEmpty();
        }
    }

    static final class AllocatesACapturingLambda {

        boolean allowsTransition(final PhaseId from, final PhaseId to) {
            final Supplier<PhaseId> captured = () -> to;
            return captured.get().equals(from);
        }
    }

    static final class AsksTheQuestion {

        boolean mayLeaveLogin(final Protocol protocol) {
            return protocol.allowsTransition(LOGIN, PLAY);
        }
    }
}
