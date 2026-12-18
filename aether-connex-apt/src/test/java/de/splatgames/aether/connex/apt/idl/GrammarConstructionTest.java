package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrammarConstructionTest {

    private static final String REFERENCE_PACKAGE = "de.splatgames.aether.connex.examples.hello";

    private static final Map<Class<?>, List<String>> BOUNDS_PER_NODE = boundsPerNode();

    private static final List<Class<?>> MODEL = model();

    // MODEL is every type the idl package compiles, because a construction route can live on a
    // sibling class - the parser or the generator handing a built node back - and a walk of Grammar
    // alone would never see one. NODES is the model itself: Grammar and the types nested in it, and
    // nothing else. Two rules below ask what a node of the model is rather than what the package
    // holds, and they take this list, because the parser beside Grammar is not a node of anything.
    // It carries a position record over two ints that bound nothing, and it carries the mutable
    // state every recognizer has; measured against MODEL both read as model defects and neither is
    // one.
    private static final List<Class<?>> NODES = nodes();

    // The locals the generated decode keeps for itself, read out of text CodecRenderer actually
    // rendered rather than out of constants this package used to keep beside it. A copy here would
    // still read "$buffer" after the renderer respelled its parameter, and every assertion below
    // would pass while the two declaration paths disagreed about which names a component may carry.
    private static final String RENDERED = CodecRenderer.render("probe.Hello", "probe", "HelloCodec",
            "probe.Front", CodecRenderer.Regeneration.ON_THE_NEXT_COMPILATION, "login",
            PacketDirection.TO_ACCEPTOR,
            List.of(CodecRenderer.repeatedText("tags", "probe.Hello", 4, 8)));

    private static final String BUFFER_LOCAL = between("final PacketBuffer ", ")");

    private static final String COUNT_SUFFIX = between("final int tags", " =");

    private static final String INDEX_SUFFIX = between("for (int tags", " =");

    @Test
    void aVariableLengthNodeRefusesAMaximumThatIsNotGreaterThanZero() {
        assertThatThrownBy(() -> new Grammar.Component.Text("message", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component message states maxBytes = 0");
        assertThatThrownBy(() -> new Grammar.Component.ByteArray("payload", -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component payload states maxLength = -1");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedScalar("ids", 0,
                Wire.Encoding.VAR_INT, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component ids states maxElements = 0");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedText("tags", 0, 16))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component tags states maxElements = 0");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedText("tags", 8, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component tags states maxBytes = 0");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedByteArray("chunks", 0, 1024))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component chunks states maxElements = 0");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedByteArray("chunks", 4, -8))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Component chunks states maxLength = -8");
    }

    @Test
    void aVariableLengthNodeRefusesAMaximumNoReadCanEverReach() {
        final int beyondReach = Grammar.LARGEST_BOUND + 1;

        assertThatThrownBy(() -> new Grammar.Component.Text("message", beyondReach))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no higher than " + Grammar.LARGEST_BOUND);
        assertThatThrownBy(() -> new Grammar.Component.ByteArray("payload", beyondReach))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no higher than " + Grammar.LARGEST_BOUND);
        assertThatThrownBy(() -> new Grammar.Component.RepeatedScalar("ids", beyondReach,
                Wire.Encoding.VAR_INT, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no higher than " + Grammar.LARGEST_BOUND);
        assertThatThrownBy(() -> new Grammar.Component.RepeatedText("tags", 8, beyondReach))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no higher than " + Grammar.LARGEST_BOUND);
        assertThatThrownBy(() -> new Grammar.Component.RepeatedByteArray("chunks", 4, beyondReach))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no higher than " + Grammar.LARGEST_BOUND);

        assertThat(new Grammar.Component.Text("message", Grammar.LARGEST_BOUND).maxBytes())
                .isEqualTo(Grammar.LARGEST_BOUND);
    }

    @Test
    void theModelOffersNoConstructionPathThatYieldsAVariableLengthNodeWithoutItsMaximum() {
        final List<String> routes = new ArrayList<>();
        final List<String> routesShortOfABound = new ArrayList<>();

        for (final Map.Entry<Class<?>, List<String>> node : BOUNDS_PER_NODE.entrySet()) {
            for (final Executable route : constructionRoutes(node.getKey())) {
                routes.add(describe(route));
                if (intParameters(route) < node.getValue().size()) {
                    routesShortOfABound.add(describe(route));
                }
            }
        }

        assertThat(routes)
                .as("a construction route is a constructor, a static factory, a builder step or a "
                        + "method on any node of the model that hands one back; the canonical "
                        + "constructor is meant to be the only one each bounded node has")
                .hasSize(BOUNDS_PER_NODE.size());
        assertThat(routesShortOfABound)
                .as("every route to a variable-length node states every maximum that node's read "
                        + "checks a length against")
                .isEmpty();
    }

    @Test
    void everyNodeOfTheModelThatCarriesAMaximumIsOneThisTestChecks() {
        final Map<Class<?>, List<String>> found = new LinkedHashMap<>();
        for (final Class<?> type : NODES) {
            if (!type.isRecord()) {
                continue;
            }
            final List<String> bounds = new ArrayList<>();
            for (final RecordComponent component : type.getRecordComponents()) {
                if (component.getType() == int.class) {
                    bounds.add(component.getName());
                }
            }
            if (!bounds.isEmpty()) {
                found.put(type, bounds);
            }
        }

        assertThat(found)
                .as("a node added to the model with a maximum of its own, and not added here, "
                        + "would leave the construction-path check silently blind to it")
                .isEqualTo(BOUNDS_PER_NODE);
    }

    @Test
    void everyMaximumIsAPrimitiveSoNoneOfThemCanArriveAbsent() {
        final List<String> notPrimitive = new ArrayList<>();
        for (final Map.Entry<Class<?>, List<String>> node : BOUNDS_PER_NODE.entrySet()) {
            for (final RecordComponent component : node.getKey().getRecordComponents()) {
                if (node.getValue().contains(component.getName())
                        && !component.getType().isPrimitive()) {
                    notPrimitive.add(describe(node.getKey(), component));
                }
            }
        }

        assertThat(notPrimitive)
                .as("a boxed maximum could be handed in as null, which is an absent maximum "
                        + "wearing a type the compiler accepts")
                .isEmpty();
    }

    @Test
    void everyVariableLengthNodesOnlyConstructorIsItsCanonicalOne() {
        for (final Class<?> node : BOUNDS_PER_NODE.keySet()) {
            final Class<?>[] canonical = Arrays.stream(node.getRecordComponents())
                    .map(RecordComponent::getType)
                    .toArray(Class<?>[]::new);

            assertThat(node.getDeclaredConstructors())
                    .as(node.getSimpleName() + " must declare no constructor beside its canonical "
                            + "one, so there is no shorter way in")
                    .hasSize(1);
            assertThat(node.getDeclaredConstructors()[0].getParameterTypes())
                    .as(node.getSimpleName() + "'s only constructor must take every component the "
                            + "record declares")
                    .containsExactly(canonical);
        }
    }

    @Test
    void theSetOfComponentShapesIsClosedSoNoSeventhShapeCanOmitAMaximum() {
        assertThat(Grammar.Component.class.isSealed())
                .as("an open component interface is a construction path this test cannot see: "
                        + "anyone could implement it with no maximum at all")
                .isTrue();
        assertThat(Grammar.class.isSealed()).isTrue();
        for (final Class<?> permitted : Grammar.Component.class.getPermittedSubclasses()) {
            assertThat(Modifier.isFinal(permitted.getModifiers()))
                    .as(permitted.getSimpleName() + " must be final, or a subclass of it is a node "
                            + "the sealed interface never permitted")
                    .isTrue();
        }
    }

    @Test
    void noNodeOfTheModelCanBeChangedAfterItIsBuilt() {
        final List<String> mutable = new ArrayList<>();
        for (final Class<?> type : NODES) {
            for (final Field field : type.getDeclaredFields()) {
                if (!Modifier.isFinal(field.getModifiers())) {
                    mutable.add(type.getSimpleName() + "#" + field.getName());
                }
            }
        }

        assertThat(mutable)
                .as("a maximum that can be replaced after construction is a maximum that was never "
                        + "required")
                .isEmpty();
    }

    @Test
    void theConstructionScanWalksTheWholeIdlPackageAndTheNodeRulesWalkTheModel() {
        // The whole-package walk is what theModelOffersNoConstructionPathThatYieldsAVariableLength
        // NodeWithoutItsMaximum needs: a factory on a sibling class that hands a built node back is
        // a construction route, and a scan of Grammar alone would never open the file it lives in.
        // Parser is that sibling, so it is what makes the difference between the two walks
        // observable rather than hypothetical.
        assertThat(MODEL).contains(Grammar.class, Grammar.Schema.class, Grammar.Packet.class,
                Grammar.Component.class, Parser.class);
        assertThat(NODES).contains(Grammar.class, Grammar.Schema.class, Grammar.Packet.class,
                Grammar.Component.class);
        assertThat(NODES)
                .as("a rule that asks what a node of the model is must not be answered by whatever "
                        + "else the package happens to compile")
                .doesNotContain(Parser.class);
    }

    @Test
    void yieldsSeesOneLevelOfGenericWrappingAndNotOnlyAnArray() throws NoSuchMethodException {
        // yields is exercised directly against a local fixture rather than through MODEL, because
        // widening it to unwrap one level of type argument is a property of the method itself: a
        // factory returning List<Component.Text>, Optional<Component.Text> or Stream<Component.Text>
        // is as much a construction route as one returning Component.Text[] or Component.Text bare,
        // and a scan that only unwrapped an array would miss every one of the first three.
        final Class<?> node = Grammar.Component.Text.class;

        assertThat(yields(Fixture.class.getDeclaredMethod("bare"), node)).isTrue();
        assertThat(yields(Fixture.class.getDeclaredMethod("array"), node)).isTrue();
        assertThat(yields(Fixture.class.getDeclaredMethod("list"), node)).isTrue();
        assertThat(yields(Fixture.class.getDeclaredMethod("optional"), node)).isTrue();
        assertThat(yields(Fixture.class.getDeclaredMethod("stream"), node)).isTrue();
        assertThat(yields(Fixture.class.getDeclaredMethod("unrelated"), node)).isFalse();
    }

    @Test
    void theBoundAndIdentifierRulesArePublicPredicatesAParserCanAskBeforeConstructing() {
        assertThat(Grammar.isBoundInRange(0)).isFalse();
        assertThat(Grammar.isBoundInRange(1)).isTrue();
        assertThat(Grammar.isBoundInRange(Grammar.LARGEST_BOUND)).isTrue();
        assertThat(Grammar.isBoundInRange(Grammar.LARGEST_BOUND + 1)).isFalse();

        assertThat(Grammar.isIdentifier("username")).isTrue();
        assertThat(Grammar.isIdentifier("class")).isFalse();
        assertThat(Grammar.isIdentifier("")).isFalse();
    }

    @Test
    void aScalarNamingEnumOrdinalCannotBeConstructedWithoutItsEnumType() {
        assertThatThrownBy(() -> new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL,
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ENUM_ORDINAL")
                .hasMessageContaining("day");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedScalar("days", 8,
                Wire.Encoding.ENUM_ORDINAL, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ENUM_ORDINAL");

        assertThat(new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL,
                "java.time.DayOfWeek").enumType())
                .isEqualTo("java.time.DayOfWeek");
        assertThat(new Grammar.Component.RepeatedScalar("days", 8, Wire.Encoding.ENUM_ORDINAL,
                "java.time.DayOfWeek").enumType())
                .isEqualTo("java.time.DayOfWeek");
    }

    @Test
    void aScalarNotNamingEnumOrdinalCannotCarryAnEnumType() {
        assertThatThrownBy(() -> new Grammar.Component.Scalar("count", Wire.Encoding.VAR_INT,
                "java.time.DayOfWeek"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VAR_INT");
        assertThatThrownBy(() -> new Grammar.Component.RepeatedScalar("counts", 8,
                Wire.Encoding.VAR_INT, "java.time.DayOfWeek"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VAR_INT");
    }

    @Test
    void aNameThatIsAJavaKeywordOrLiteralIsRefused() {
        for (final String keyword : List.of("int", "class", "true", "false", "null", "_")) {
            assertThatThrownBy(() -> new Grammar.Component.Text(keyword, 16))
                    .as(keyword)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aNameContainingAnIdentifierIgnorableCodePointIsRefused() {
        assertThatThrownBy(() -> new Grammar.Component.Text("na\u200Bme", 16))
                .as("U+200B is Character.isIdentifierIgnorable, so isJavaIdentifierPart alone would "
                        + "have accepted it")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aComponentNamedExactlyTheGeneratorsReservedBufferLocalIsRefused() {
        assertThatThrownBy(() -> new Grammar.Component.Text(BUFFER_LOCAL, 16))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(BUFFER_LOCAL);
    }

    @Test
    void aPacketNamedARestrictedTypeNameIsRefused() {
        for (final String restricted : List.of("record", "var", "yield", "sealed", "permits")) {
            assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, restricted,
                    PhaseId.of("play"), PacketDirection.TO_ACCEPTOR, List.of()))
                    .as(restricted)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        // The same words are legal identifiers everywhere except at a type declaration, so a
        // component - never rendered as one - may still carry one.
        assertThat(new Grammar.Component.Text("record", 16).name()).isEqualTo("record");
    }

    @Test
    void twoComponentsOfOnePacketNamedAlikeAreRefused() {
        assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, List.of(
                        new Grammar.Component.Text("name", 16),
                        new Grammar.Component.ByteArray("name", 32))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name");
    }

    @Test
    void aComponentCollidingWithARepeatedSiblingsDerivedLocalIsRefused() {
        assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, List.of(
                        new Grammar.Component.RepeatedScalar("ids", 8, Wire.Encoding.VAR_INT, null),
                        new Grammar.Component.Text("ids$count", 16))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ids$count");
    }

    @Test
    void twoPacketsNamedAlikeInOnePackageAreRefused() {
        final Grammar.Packet packet = new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, List.of());

        assertThatThrownBy(() -> new Grammar.Schema(Grammar.Version.V1, List.of(packet, packet)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Hello");
    }

    @Test
    void noValueAGeneratorMayStillChangeIsReachableFromOutsideTheIdlPackage()
            throws IllegalAccessException {
        final List<String> reachable = new ArrayList<>();
        for (final Class<?> type : MODEL) {
            if (!Modifier.isPublic(type.getModifiers())) {
                continue;
            }
            for (final Field field : type.getDeclaredFields()) {
                if (!isReachableFromOutsideThePackage(field)) {
                    continue;
                }
                for (final String value : stringsIn(field.get(null))) {
                    if (namesSomethingAGeneratorChooses(value)) {
                        reachable.add(type.getSimpleName() + "#" + field.getName() + " hands out \""
                                + value + "\"");
                    }
                }
            }
        }

        assertThat(reachable)
                .as("a consumer at 0.x comparing a name against one of these strings pins a "
                        + "rendering decision the generator is still free to change")
                .isEmpty();
    }

    @Test
    void theWordsJavaReservesAtATypeDeclarationArePublishedAndTheGeneratorsOwnNamesAreNot() {
        assertThat(Grammar.restrictedTypeNames())
                .as("these five are a fact about the Java language - each compiles as a field, a "
                        + "local or a package segment and none compiles as the name of a class, an "
                        + "interface or a record - so naming them promises nothing this project could "
                        + "later take back, and a message that lists them tells a developer what to "
                        + "do instead of describing their mistake")
                .containsExactlyInAnyOrder("var", "yield", "record", "sealed", "permits");

        assertThatThrownBy(() -> Grammar.restrictedTypeNames().add("class"))
                .as("published as a fact, not as a place to keep one")
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aPackagePrivateHolderInTheIdlPackageAddsNoConstructionRouteToTheModel() {
        assertThat(Modifier.isPublic(ReservedNames.class.getModifiers()))
                .as("an interface publishes every static field declared on it, so a value the "
                        + "generator may still respell has to live off the model")
                .isFalse();
        assertThat(MODEL).contains(ReservedNames.class);
        assertThat(NODES)
                .as("the holder is a place to keep the names Java reserves at a type declaration, "
                        + "not a node anything is read into")
                .doesNotContain(ReservedNames.class);

        for (final Class<?> node : BOUNDS_PER_NODE.keySet()) {
            assertThat(constructionRoutes(node))
                    .as(node.getSimpleName())
                    .noneMatch(route -> route.getDeclaringClass().equals(ReservedNames.class));
        }
    }

    @Test
    void theQuestionsAParserAsksAboutANameAreAnsweredByPredicatesRatherThanByConstants() {
        assertThat(Grammar.isUsableComponentName(BUFFER_LOCAL)).isFalse();
        assertThat(Grammar.isUsableComponentName("class")).isFalse();
        assertThat(Grammar.isUsableComponentName("")).isFalse();
        assertThat(Grammar.isUsableComponentName("displayName")).isTrue();
        assertThat(Grammar.isUsableComponentName("record"))
                .as("a component is never rendered as a type declaration")
                .isTrue();

        assertThat(Grammar.isUsableTypeName("record")).isFalse();
        assertThat(Grammar.isUsableTypeName("class")).isFalse();
        assertThat(Grammar.isUsableTypeName("Hello")).isTrue();

        assertThat(Grammar.derivesLocal("tags",
                "tags" + COUNT_SUFFIX)).isTrue();
        assertThat(Grammar.derivesLocal("tags",
                "tags" + INDEX_SUFFIX)).isTrue();
        assertThat(Grammar.derivesLocal("tags", "tags")).isFalse();
        assertThat(Grammar.derivesLocal("tag",
                "tags" + COUNT_SUFFIX)).isFalse();
    }

    @Test
    void aComponentNameThePredicateRefusesIsExactlyOneTheModelRefuses() {
        for (final String candidate : List.of("displayName", "record", "class", "",
                BUFFER_LOCAL, "na me", "9lives")) {
            if (Grammar.isUsableComponentName(candidate)) {
                assertThat(new Grammar.Component.Text(candidate, 16).name())
                        .as(candidate)
                        .isEqualTo(candidate);
            } else {
                assertThatThrownBy(() -> new Grammar.Component.Text(candidate, 16))
                        .as(candidate)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test
    void aPacketNameThePredicateRefusesIsExactlyOneTheModelRefuses() {
        for (final String candidate : List.of("Hello", "record", "var", "class", "", "9lives")) {
            if (Grammar.isUsableTypeName(candidate)) {
                assertThat(new Grammar.Packet(REFERENCE_PACKAGE, candidate, PhaseId.of("play"),
                        PacketDirection.TO_ACCEPTOR, List.of()).name())
                        .as(candidate)
                        .isEqualTo(candidate);
            } else {
                assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, candidate,
                        PhaseId.of("play"), PacketDirection.TO_ACCEPTOR, List.of()))
                        .as(candidate)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test
    void aSiblingNameThePredicateCallsADerivedLocalIsExactlyOneAPacketRefuses() {
        for (final String sibling : List.of("tags" + COUNT_SUFFIX,
                "tags" + INDEX_SUFFIX, "tagsCount", "other")) {
            final List<Grammar.Component> components = List.of(
                    new Grammar.Component.RepeatedText("tags", 8, 16),
                    new Grammar.Component.Text(sibling, 16));
            if (Grammar.derivesLocal("tags", sibling)) {
                assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                        PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, components))
                        .as(sibling)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining(sibling);
            } else {
                assertThat(new Grammar.Packet(REFERENCE_PACKAGE, "Hello", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR, components).components())
                        .as(sibling)
                        .hasSize(2);
            }
        }
    }

    private static String between(final String prefix, final String suffix) {
        final int start = RENDERED.indexOf(prefix);
        assertThat(start)
                .as("the rendered reference codec is expected to contain " + prefix
                        + ", which is where the name the generator reserves is read from")
                .isNotNegative();
        final int from = start + prefix.length();
        final int end = RENDERED.indexOf(suffix, from);
        assertThat(end).isNotNegative();
        return RENDERED.substring(from, end);
    }

    private static boolean isReachableFromOutsideThePackage(final Field field) {
        final int modifiers = field.getModifiers();
        return Modifier.isStatic(modifiers)
                && (Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers));
    }

    private static boolean namesSomethingAGeneratorChooses(final String value) {
        return value.contains(BUFFER_LOCAL)
                || value.contains(COUNT_SUFFIX)
                || value.contains(INDEX_SUFFIX)
                || ReservedNames.RESTRICTED_TYPE_NAMES.contains(value);
    }

    private static List<String> stringsIn(final Object value) {
        final List<String> strings = new ArrayList<>();
        if (value instanceof String text) {
            strings.add(text);
            return strings;
        }
        final Iterable<?> elements = value instanceof Collection<?> collection
                ? collection
                : value instanceof Object[] array ? Arrays.asList(array) : List.of();
        for (final Object element : elements) {
            if (element instanceof String text) {
                strings.add(text);
            }
        }
        return strings;
    }

    private static Map<Class<?>, List<String>> boundsPerNode() {
        final Map<Class<?>, List<String>> bounds = new LinkedHashMap<>();
        bounds.put(Grammar.Component.Text.class, List.of("maxBytes"));
        bounds.put(Grammar.Component.ByteArray.class, List.of("maxLength"));
        bounds.put(Grammar.Component.RepeatedScalar.class, List.of("maxElements"));
        bounds.put(Grammar.Component.RepeatedText.class, List.of("maxElements", "maxBytes"));
        bounds.put(Grammar.Component.RepeatedByteArray.class, List.of("maxElements", "maxLength"));
        return bounds;
    }

    // Walks every top-level class the idl package's own main output directory holds, not only
    // Grammar and its nested classes: Parser.java lives in this same package and
    // SchemaCodeGenerator.java beside it, and either is exactly where a
    // construction route this scan cannot see would live if it stayed narrower than the package it
    // claims to check.
    private static List<Class<?>> nodes() {
        final List<Class<?>> types = new ArrayList<>();
        collect(Grammar.class, types);
        return types;
    }

    private static List<Class<?>> model() {
        final List<Class<?>> types = new ArrayList<>();
        for (final Class<?> topLevel : topLevelClassesInPackage(Grammar.class)) {
            collect(topLevel, types);
        }
        return types;
    }

    private static List<Class<?>> topLevelClassesInPackage(final Class<?> anchor) {
        try {
            final File root = new File(
                    anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
            final File packageDirectory = new File(root, anchor.getPackageName().replace('.', '/'));
            final File[] classFiles = packageDirectory.listFiles(
                    (directory, name) -> name.endsWith(".class") && !name.contains("$"));

            final List<Class<?>> found = new ArrayList<>();
            if (classFiles != null) {
                for (final File classFile : classFiles) {
                    final String fileName = classFile.getName();
                    final String simpleName = fileName.substring(0,
                            fileName.length() - ".class".length());
                    found.add(Class.forName(anchor.getPackageName() + "." + simpleName));
                }
            }
            return found;
        } catch (final URISyntaxException | ClassNotFoundException exception) {
            throw new IllegalStateException("Could not scan the idl package for its own model "
                    + "classes.", exception);
        }
    }

    private static void collect(final Class<?> type, final List<Class<?>> into) {
        into.add(type);
        for (final Class<?> nested : type.getDeclaredClasses()) {
            collect(nested, into);
        }
    }

    private static List<Executable> constructionRoutes(final Class<?> node) {
        final List<Executable> routes = new ArrayList<>(Arrays.asList(node.getDeclaredConstructors()));
        for (final Class<?> type : MODEL) {
            for (final Method method : type.getDeclaredMethods()) {
                if (isRecordAccessor(type, method)) {
                    // A record accessor only reads back a component the canonical constructor
                    // already validated; it is not a way to build a new node, so counting it as a
                    // route would flag Packet#components() and Schema#packets() themselves the
                    // moment the generic-unwrapping widening below is added.
                    continue;
                }
                if (yields(method, node)) {
                    routes.add(method);
                }
            }
        }
        return routes;
    }

    private static boolean isRecordAccessor(final Class<?> type, final Method method) {
        if (!type.isRecord()) {
            return false;
        }
        for (final RecordComponent component : type.getRecordComponents()) {
            if (component.getAccessor().equals(method)) {
                return true;
            }
        }
        return false;
    }

    // A method hands back this node if it returns the node itself, an array of it, any node type
    // above it - a factory declared to return Grammar.Component could answer with a Text - or one
    // level of generic wrapping around any of those: a List<Component.Text>, an
    // Optional<Component.Text>, a Stream<Component.Text> or a Map's value are all as much a
    // construction route as the bare node is. One level only, deliberately, the same ceiling this
    // model itself holds the annotation family to.
    private static boolean yields(final Method method, final Class<?> node) {
        if (yieldsType(method.getReturnType(), node)) {
            return true;
        }
        final Type generic = method.getGenericReturnType();
        if (generic instanceof ParameterizedType parameterized) {
            for (final Type argument : parameterized.getActualTypeArguments()) {
                if (argument instanceof Class<?> argumentClass && yieldsType(argumentClass, node)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean yieldsType(final Class<?> returned, final Class<?> node) {
        if (returned.isArray()) {
            return yieldsType(returned.getComponentType(), node);
        }
        return node.isAssignableFrom(returned)
                || (Grammar.class.isAssignableFrom(returned) && returned.isAssignableFrom(node));
    }

    private static int intParameters(final Executable route) {
        int found = 0;
        for (final Class<?> parameter : route.getParameterTypes()) {
            if (parameter == int.class) {
                found++;
            }
        }
        return found;
    }

    private static String describe(final Executable route) {
        return route.getDeclaringClass().getSimpleName() + "#" + route.getName()
                + Arrays.toString(route.getParameterTypes());
    }

    private static String describe(final Class<?> node, final RecordComponent component) {
        return node.getSimpleName() + "#" + component.getName() + " is a "
                + component.getType().getSimpleName();
    }

    // Exists only so yieldsSeesOneLevelOfGenericWrappingAndNotOnlyAnArray has real Method instances
    // to ask yields about; it is not part of the model MODEL walks.
    private interface Fixture {

        Grammar.Component.Text bare();

        Grammar.Component.Text[] array();

        List<Grammar.Component.Text> list();

        Optional<Grammar.Component.Text> optional();

        java.util.stream.Stream<Grammar.Component.Text> stream();

        String unrelated();
    }
}
