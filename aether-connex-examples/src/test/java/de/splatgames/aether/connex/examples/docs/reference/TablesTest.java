package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;
import de.splatgames.aether.connex.compression.CompressionStage;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import de.splatgames.aether.connex.transport.Transports;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Compares the tables of the reference pages with the library, so that a new method or a changed number is noticed. */
class TablesTest {

    private static final String FOLDER = "docs/topics/reference";

    @Test
    void theBufferPageHasEveryMethod() throws IOException {
        String page = page("buffer-reads-and-writes");
        assertThat(names(page, "(?:read|write)[A-Z]\\w*|wrapping|readableBytes"))
                .containsExactlyInAnyOrderElementsOf(publicMembers(PacketBuffer.class.getDeclaredMethods()));
    }

    @Test
    void theCodecPageHasEveryConstantAndMethod() throws IOException {
        String page = page("built-in-codecs");
        Set<String> single = publicMembers(Codecs.class.getDeclaredFields());
        single.addAll(publicMembers(Codecs.class.getDeclaredMethods()));
        assertThat(firstColumn(page, "single-values")).containsExactlyInAnyOrderElementsOf(single);
        assertThat(firstColumn(page, "combinators"))
                .containsExactlyInAnyOrderElementsOf(publicMembers(CodecCombinators.class.getDeclaredMethods()));
    }

    @Test
    void theAnnotationPageHasEveryAnnotationAndEncoding() throws IOException {
        String page = page("annotations");
        assertThat(firstColumn(page, "encodings")).containsExactlyInAnyOrderElementsOf(
                Arrays.stream(Wire.Encoding.values()).map(Enum::name).collect(Collectors.toSet()));
        for (Class<?> type : new Class<?>[] {Wire.Text.class, Wire.Bytes.class, Element.class, Element.Texts.class,
                Element.ByteArrays.class, PacketType.class}) {
            String name = type.getName().substring(type.getPackageName().length() + 1).replace('$', '.');
            String row = row(page, "<code>@" + name + "</code>");
            assertThat(row).contains(publicMembers(type.getDeclaredMethods()).stream()
                    .map(attribute -> "<code>" + attribute + "</code>").toList());
        }
    }

    @Test
    void theLimitsPageHasTheNumbersOfTheLibrary() throws IOException {
        String page = page("limits-and-defaults");
        assertThat(row(page, "RESERVED_PACKET_ID")).contains(number(PacketRegistry.RESERVED_PACKET_ID));
        assertThat(row(page, "Highest packet id")).contains(number(PacketRegistry.RESERVED_PACKET_ID - 1));
        assertThat(row(page, "MAX_COMPOSED_ELEMENTS")).contains(number(CodecCombinators.MAX_COMPOSED_ELEMENTS));
        assertThat(row(page, "MAX_DECODE_DEPTH")).contains(number(CodecCombinators.MAX_DECODE_DEPTH));
        assertThat(row(page, "MAX_TREE_DEPTH")).contains(number(PacketTree.MAX_TREE_DEPTH));
        assertThat(row(page, "<code>CompressionStage</code>")).contains("<td>the threshold to "
                + String.format(Locale.ROOT, "%,d</td>", CompressionStage.LARGEST_UNCOMPRESSED_LENGTH));
        assertThat(row(page, "<code>map</code>")).contains("<td>1 to "
                + String.format(Locale.ROOT, "%,d</td>", CodecCombinators.MAX_COMPOSED_ELEMENTS / 2));
        assertThat(row(page, "DEFAULT_TRIALS")).contains(number(CodecProperties.DEFAULT_TRIALS));
        assertThat(row(page, "MAX_TRIALS")).contains(number(CodecProperties.MAX_TRIALS));

        assertThat(PhaseAttributes.defaults()).isEqualTo(PhaseAttributes.defaults()
                .withPolicy(UnexpectedPacketPolicy.close())
                .withDispatchMode(DispatchMode.EVENT_LOOP)
                .withSecurityLevel(SecurityLevel.PLAINTEXT));
    }

    @Test
    void theSchemaPageHasTheLimitsOfTheParser() throws IOException {
        String page = page("schema-file-format");
        assertThat(row(page, "maxLines")).contains(number(Parser.LARGEST_MAX_LINES));
        assertThat(row(page, "maxLineCharacters")).contains(number(Parser.LARGEST_MAX_LINE_CHARACTERS));
        assertThat(page).contains("After " + (Parser.MAX_PROBLEMS_COLLECTED - 1) + " mistakes");
    }

    @Test
    void thePropertyPageHasTheNamesOfTheProperties() throws IOException {
        String page = page("system-properties-and-loggers");
        assertThat(firstColumn(page, "system-properties")).containsExactlyInAnyOrder(
                Transports.PIN_PROPERTY, CodecProperties.SEED_PROPERTY, CodecProperties.TRIALS_PROPERTY);
        assertThat(row(page, CodecProperties.SEED_PROPERTY)).contains("" + CodecProperties.DEFAULT_SEED);
        for (String logger : firstColumn(page, "loggers")) {
            String file = "/de/splatgames/aether/connex/core/internal/" + logger + ".class";
            assertThat(Transports.class.getResource(file)).as(logger).isNotNull();
            assertThat(page).contains("de.splatgames.aether.connex.core.internal." + logger);
        }
    }

    private static Set<String> publicMembers(Member[] members) {
        return Arrays.stream(members)
                .filter(member -> Modifier.isPublic(member.getModifiers()) && !member.isSynthetic())
                .filter(member -> !(member instanceof Method method) || !isFromObject(method))
                .filter(member -> !member.getName().matches("MAX_.*|VAR_INT_INCOMPLETE"))
                .map(Member::getName).collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean isFromObject(Method method) {
        return Stream.of(Object.class.getMethods()).anyMatch(known -> known.getName().equals(method.getName()));
    }

    private static Set<String> names(String page, String name) {
        return Pattern.compile("<code>(" + name + ")(?:\\([^<]*)?</code>").matcher(page).results()
                .map(found -> found.group(1)).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> firstColumn(String page, String chapter) {
        int start = page.indexOf("id=\"" + chapter + "\"");
        String text = page.substring(start, page.indexOf("</table>", start));
        return Pattern.compile("<tr><td><code>([\\w.]+)").matcher(text).results()
                .map(found -> found.group(1)).collect(Collectors.toCollection(TreeSet::new));
    }

    private static String row(String page, String text) {
        return Arrays.stream(page.split("<tr>")).filter(row -> row.contains(text) && row.contains("</tr>"))
                .findFirst().orElseThrow(() -> new AssertionError("no row with " + text));
    }

    private static String number(int value) {
        return "<td>" + String.format(Locale.ROOT, "%,d", value) + "</td>";
    }

    private static String page(String name) throws IOException {
        Path folder = Path.of("").toAbsolutePath();
        while (folder != null && !Files.isDirectory(folder.resolve(FOLDER))) {
            folder = folder.getParent();
        }
        assertThat(folder).as("folder that contains " + FOLDER).isNotNull();
        return Files.readString(folder.resolve(FOLDER).resolve(name + ".topic"));
    }
}
