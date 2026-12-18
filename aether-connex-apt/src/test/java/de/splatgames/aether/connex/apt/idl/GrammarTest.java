package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrammarTest {

    // aether-connex-examples is not on this module's classpath, so HelloProtocol's own numbers are
    // repeated here: LARGEST_NAME is 64, LARGEST_GREETING is 128, and its one phase is "login". This
    // test proves the model can hold those numbers and round-trips them faithfully; it does not read
    // them from HelloProtocol itself, so a change to HelloProtocol's own constants would not be
    // noticed here. Pinning that would need the same technique
    // RepositoryConventionTest already uses to read another module's source by path, which is a
    // change to that file rather than this one.
    private static final String REFERENCE_PHASE = "login";

    private static final String REFERENCE_PACKAGE = "de.splatgames.aether.connex.examples.hello";

    private static final int LARGEST_NAME = 64;

    private static final int LARGEST_GREETING = 128;

    @Test
    void everyEncodingTheAnnotationFamilyNamesIsAFormAComponentCanTake() {
        final List<Wire.Encoding> asOneValue = new ArrayList<>();
        final List<Wire.Encoding> asARepetition = new ArrayList<>();
        for (final Wire.Encoding encoding : Wire.Encoding.values()) {
            final String enumType = encoding == Wire.Encoding.ENUM_ORDINAL
                    ? "java.time.DayOfWeek"
                    : null;
            asOneValue.add(new Grammar.Component.Scalar("field", encoding, enumType).encoding());
            asARepetition.add(new Grammar.Component.RepeatedScalar("fields", 8, encoding, enumType)
                    .encoding());
        }

        assertThat(asOneValue)
                .as("a form the annotations can name and this model cannot is a packet the schema "
                        + "cannot declare")
                .isNotEmpty()
                .containsExactly(Wire.Encoding.values());
        assertThat(asARepetition).containsExactly(Wire.Encoding.values());
    }

    @Test
    void theModelHasOneComponentShapeForEveryShapeTheAnnotationFamilyReaches() {
        final List<Grammar.Component> oneOfEachShape = List.of(
                new Grammar.Component.Scalar("protocolVersion", Wire.Encoding.VAR_INT, null),
                new Grammar.Component.Text("username", 16),
                new Grammar.Component.ByteArray("clientToken", 512),
                new Grammar.Component.RepeatedScalar("entityIds", 64, Wire.Encoding.VAR_INT, null),
                new Grammar.Component.RepeatedText("names", 8, 16),
                new Grammar.Component.RepeatedByteArray("signatures", 4, 1024));

        // The floor is what the annotation family itself declares - @Wire plus its two length-bearing
        // siblings, @Element plus its two - read off Wire.class and Element.class directly, rather
        // than a second list of the same six names that would stay green if a seventh annotation type
        // were ever added to the family and this model were never widened to match it.
        final long wireForms = 1 + Arrays.stream(Wire.class.getDeclaredClasses())
                .filter(Class::isAnnotation)
                .count();
        final long elementForms = 1 + Arrays.stream(Element.class.getDeclaredClasses())
                .filter(Class::isAnnotation)
                .count();

        assertThat(Grammar.Component.class.getPermittedSubclasses())
                .as("one node per shape @Wire/@Wire.Text/@Wire.Bytes and @Element/@Element.Texts/"
                        + "@Element.ByteArrays reach, read off the annotation family's own classes "
                        + "rather than off a literal count that cannot see a shape added there")
                .hasSize((int) (wireForms + elementForms));
        assertThat(oneOfEachShape)
                .extracting(Object::getClass)
                .as("one node built per shape, and no shape left without one")
                .doesNotHaveDuplicates()
                .hasSize(Grammar.Component.class.getPermittedSubclasses().length);
    }

    @Test
    void theReferenceProtocolsOwnTwoPacketsAreExpressedByTheModel() {
        final PhaseId login = PhaseId.of(REFERENCE_PHASE);

        final Grammar.Schema schema = new Grammar.Schema(Grammar.Version.V1, List.of(
                new Grammar.Packet(REFERENCE_PACKAGE, "AcceptorBoundHelloPacket", login,
                        PacketDirection.TO_ACCEPTOR,
                        List.of(new Grammar.Component.Text("name", LARGEST_NAME))),
                new Grammar.Packet(REFERENCE_PACKAGE, "InitiatorBoundGreetingPacket", login,
                        PacketDirection.TO_INITIATOR,
                        List.of(new Grammar.Component.Text("greeting", LARGEST_GREETING)))));

        assertThat(schema.packets()).extracting(Grammar.Packet::direction)
                .containsExactly(PacketDirection.TO_ACCEPTOR, PacketDirection.TO_INITIATOR);
        assertThat(schema.packets()).extracting(packet -> packet.phase().name())
                .containsExactly(REFERENCE_PHASE, REFERENCE_PHASE);
        assertThat(schema.packets())
                .flatExtracting(Grammar.Packet::components)
                .containsExactly(new Grammar.Component.Text("name", LARGEST_NAME),
                        new Grammar.Component.Text("greeting", LARGEST_GREETING));
    }

    @Test
    void theTypeAParserReturnsIsTheSchemaAndEveryOtherNodeIsReachableFromIt() {
        final Grammar.Schema schema = new Grammar.Schema(Grammar.Version.V1, List.of(
                new Grammar.Packet("de.splatgames.aether.connex.examples.play", "Everything",
                        PhaseId.of("play"), PacketDirection.TO_ACCEPTOR,
                        List.of(new Grammar.Component.Scalar("id", Wire.Encoding.VAR_INT, null),
                                new Grammar.Component.Text("message", 256),
                                new Grammar.Component.ByteArray("payload", 1024),
                                new Grammar.Component.RepeatedScalar("ids", 64,
                                        Wire.Encoding.VAR_INT, null),
                                new Grammar.Component.RepeatedText("tags", 8, 16),
                                new Grammar.Component.RepeatedByteArray("chunks", 4, 1024)))));

        final List<Class<?>> reached = new ArrayList<>();
        reached.add(schema.getClass());
        for (final Grammar.Packet packet : schema.packets()) {
            reached.add(packet.getClass());
            for (final Grammar.Component component : packet.components()) {
                reached.add(component.getClass());
            }
        }

        assertThat(schema).isInstanceOf(Grammar.class);
        assertThat(reached)
                .as("the model is what a parser produces rather than a description of it, so every "
                        + "node type has an instance and all of them hang off the returned schema")
                .containsExactlyInAnyOrder(Grammar.Schema.class, Grammar.Packet.class,
                        Grammar.Component.Scalar.class, Grammar.Component.Text.class,
                        Grammar.Component.ByteArray.class, Grammar.Component.RepeatedScalar.class,
                        Grammar.Component.RepeatedText.class,
                        Grammar.Component.RepeatedByteArray.class);
    }

    @Test
    void aSchemaFileIsReadAsUtf8AndNothingElse() {
        assertThat(Grammar.ENCODING).isEqualTo(StandardCharsets.UTF_8);
    }

    @Test
    void aFirstLineThatIsNotAMarkerThisReleaseKnowsNamesNoVersionAtAll() {
        assertThat(Grammar.Version.forMarker("")).isNull();
        assertThat(Grammar.Version.forMarker("packet Hello")).isNull();
        assertThat(Grammar.Version.forMarker("connex schema")).isNull();
        assertThat(Grammar.Version.forMarker(" connex schema 1")).isNull();
    }

    @Test
    void aMarkerNamingAVersionNobodyHasWrittenAReaderForNamesNoVersion() {
        assertThat(Grammar.Version.forMarker("connex schema 2"))
                .as("there is no default version and no forward guess: an unknown marker is a file "
                        + "this release refuses rather than one it reads under the version it "
                        + "happens to have")
                .isNull();
    }

    @Test
    void aByteOrderMarkAheadOfTheMarkerLineNamesNoVersion() {
        assertThat(Grammar.Version.forMarker("\uFEFFconnex schema 1"))
                .as("a byte order mark is not part of this format, so a file carrying one does not "
                        + "start with a marker")
                .isNull();
    }

    @Test
    void theMarkerIsRecognizedWhicheverLineEndingTheFileWasWrittenWith() {
        assertThat(Grammar.Version.forMarker("connex schema 1")).isEqualTo(Grammar.Version.V1);
        assertThat(Grammar.Version.forMarker("connex schema 1\r"))
                .as("a checkout that rewrote line endings must not make a schema unreadable")
                .isEqualTo(Grammar.Version.V1);
    }

    @Test
    void aVersionCarriesTheExactMarkerLineThatNamesIt() {
        assertThat(Grammar.Version.V1.marker()).isEqualTo("connex schema 1");
        assertThat(Grammar.Version.values()).hasSize(1);
    }

    @Test
    void isMarkerLineTellsAnAbsentMarkerApartFromAnUnknownVersion() {
        assertThat(Grammar.Version.isMarkerLine("connex schema 1"))
                .as("a known version's own marker line is, of course, a marker line")
                .isTrue();
        assertThat(Grammar.Version.forMarker("connex schema 2")).isNull();
        assertThat(Grammar.Version.isMarkerLine("connex schema 2"))
                .as("a version this release cannot read is still this format's marker, which a "
                        + "parser must report differently from a file that never attempted one")
                .isTrue();
        assertThat(Grammar.Version.forMarker("packet Hello")).isNull();
        assertThat(Grammar.Version.isMarkerLine("packet Hello"))
                .as("a line that never attempted this format's marker at all")
                .isFalse();
        assertThat(Grammar.Version.isMarkerLine("connex schema 1\r"))
                .as("a trailing carriage return is ignored here exactly as forMarker ignores it")
                .isTrue();
    }

    @Test
    void aSchemaAndAPacketRefuseNull() {
        assertThatThrownBy(() -> new Grammar.Schema(null, List.of()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("version");
        assertThatThrownBy(() -> Grammar.Version.forMarker(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("line");
        assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                PhaseId.of("login"), null, List.of()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("direction");
    }

    @Test
    void aNameNoGeneratorCouldWriteAsAJavaDeclarationIsRefused() {
        assertThatThrownBy(() -> new Grammar.Component.Text("user name", 16))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("component name")
                .hasMessageContaining("index 4");
        assertThatThrownBy(() -> new Grammar.Component.Scalar("", Wire.Encoding.INT, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");
        assertThatThrownBy(() -> new Grammar.Packet(REFERENCE_PACKAGE, "2Fast",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("packet name")
                .hasMessageContaining("index 0");
    }

    @Test
    void aNodeDoesNotShareTheListItWasBuiltFrom() {
        final List<Grammar.Component> components = new ArrayList<>();
        components.add(new Grammar.Component.Text("name", LARGEST_NAME));
        final Grammar.Packet packet = new Grammar.Packet(REFERENCE_PACKAGE, "Hello",
                PhaseId.of(REFERENCE_PHASE), PacketDirection.TO_ACCEPTOR, components);

        components.add(new Grammar.Component.Text("smuggled", LARGEST_GREETING));

        assertThat(packet.components()).hasSize(1);
        assertThatThrownBy(() -> packet.components().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
