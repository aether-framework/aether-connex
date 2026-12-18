package de.splatgames.aether.connex.api.annotation;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class AnnotationSurfaceTest {

    private static final Map<Wire.Encoding, String> READS_NEEDING_NO_MAXIMUM = readsNeedingNoMaximum();

    private static final List<BoundedShape> READS_TAKING_A_MAXIMUM = List.of(
            new BoundedShape("readString", Wire.Text.class, "maxBytes"),
            new BoundedShape("readByteArray", Wire.Bytes.class, "maxLength"),
            new BoundedShape("readString", Element.Texts.class, "maxBytes"),
            new BoundedShape("readByteArray", Element.ByteArrays.class, "maxLength"));

    private static final Map<String, String> READS_THAT_ARE_NOT_A_FIELD_SHAPE = Map.of(
            "readableBytes", "reports how much is left in the frame rather than reading a value",
            "readVarIntIfComplete", "is the frame decoder's own probe and reads no field");

    private record BoundedShape(String bufferMethod, Class<? extends Annotation> annotation, String limitElement) {
    }

    private static Map<Wire.Encoding, String> readsNeedingNoMaximum() {
        final Map<Wire.Encoding, String> reads = new LinkedHashMap<>();
        reads.put(Wire.Encoding.BOOLEAN, "readBoolean");
        reads.put(Wire.Encoding.BYTE, "readByte");
        reads.put(Wire.Encoding.SHORT, "readShort");
        reads.put(Wire.Encoding.INT, "readInt");
        reads.put(Wire.Encoding.LONG, "readLong");
        reads.put(Wire.Encoding.FLOAT, "readFloat");
        reads.put(Wire.Encoding.DOUBLE, "readDouble");
        reads.put(Wire.Encoding.VAR_INT, "readVarInt");
        reads.put(Wire.Encoding.VAR_INT_ZIG_ZAG, "readVarIntZigZag");
        reads.put(Wire.Encoding.VAR_LONG, "readVarLong");
        reads.put(Wire.Encoding.VAR_LONG_ZIG_ZAG, "readVarLongZigZag");
        reads.put(Wire.Encoding.ENUM_ORDINAL, "readEnum");
        return Map.copyOf(reads);
    }

    @Test
    void everyPublicReadOnThePacketBufferIsAccountedForByThisWalk() {
        final Set<String> reads = Arrays.stream(PacketBuffer.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .map(Method::getName)
                .filter(name -> name.startsWith("read"))
                .collect(Collectors.toSet());

        final Set<String> accountedFor = Stream.of(
                        READS_NEEDING_NO_MAXIMUM.values().stream(),
                        READS_TAKING_A_MAXIMUM.stream().map(BoundedShape::bufferMethod),
                        READS_THAT_ARE_NOT_A_FIELD_SHAPE.keySet().stream())
                .flatMap(stream -> stream)
                .collect(Collectors.toSet());

        assertThat(reads)
                .as("a read added to PacketBuffer that this walk does not classify is a field shape "
                        + "the annotations may already be unable to bound; classify it here first")
                .isEqualTo(accountedFor);
    }

    @Test
    void everyWireEncodingNamesAReadThatTakesNoMaximum() {
        assertThat(READS_NEEDING_NO_MAXIMUM.keySet())
                .as("every encoding must be classified by this walk and every classified encoding "
                        + "must exist")
                .containsExactlyInAnyOrder(Wire.Encoding.values());

        READS_NEEDING_NO_MAXIMUM.forEach((encoding, read) -> {
            final List<Method> named = Arrays.stream(PacketBuffer.class.getDeclaredMethods())
                    .filter(method -> Modifier.isPublic(method.getModifiers()))
                    .filter(method -> method.getName().equals(read))
                    .toList();

            assertThat(named)
                    .as(encoding + " must name exactly one read on PacketBuffer, and names " + read)
                    .hasSize(1);
            assertThat(named.get(0).getParameterTypes())
                    .as(encoding + " names " + read + ", which must take no int and therefore no "
                            + "maximum: an encoding constant carries no limit, so a read that "
                            + "needed one could not state it")
                    .doesNotContain(int.class);
        });
    }

    @Test
    void everyReadThatTakesAMaximumIsNamedOnlyThroughAnElementThatHasNoDefault() throws NoSuchMethodException {
        for (final BoundedShape shape : READS_TAKING_A_MAXIMUM) {
            final List<Method> named = Arrays.stream(PacketBuffer.class.getDeclaredMethods())
                    .filter(method -> Modifier.isPublic(method.getModifiers()))
                    .filter(method -> method.getName().equals(shape.bufferMethod()))
                    .toList();

            assertThat(named)
                    .as(shape.bufferMethod() + " must be exactly one read on PacketBuffer")
                    .hasSize(1);
            assertThat(named.get(0).getParameterTypes())
                    .as(shape.bufferMethod() + " must take its maximum as its one parameter; an "
                            + "overload without one is what this whole surface exists to not offer")
                    .containsExactly(int.class);

            final Method limit = shape.annotation().getDeclaredMethod(shape.limitElement());

            assertThat(limit.getReturnType())
                    .as(shape.annotation().getSimpleName() + "." + shape.limitElement()
                            + " must be the int " + shape.bufferMethod() + " takes")
                    .isEqualTo(int.class);
            assertThat(limit.getDefaultValue())
                    .as(shape.annotation().getSimpleName() + "." + shape.limitElement()
                            + " must have no default: a default is the unlimited read this "
                            + "framework does not offer, wearing a compile-time disguise")
                    .isNull();
        }
    }

    @Test
    void noElementOfAnyAnnotationInThePackageHasADefaultValue() {
        final List<String> withDefaults = new ArrayList<>();
        for (final Class<?> annotation : annotationTypesInThePackage()) {
            for (final Method element : annotation.getDeclaredMethods()) {
                if (element.getDefaultValue() != null) {
                    withDefaults.add(annotation.getName() + "." + element.getName());
                }
            }
        }

        assertThat(withDefaults)
                .as("an element with a default can be omitted, and an omitted bound is an unbounded "
                        + "read; the compile error this package relies on exists only while every "
                        + "element is mandatory")
                .isEmpty();
    }

    @Test
    void theWholeElementListOfThePackageIsNamedHere() {
        final List<String> elements = new ArrayList<>();
        for (final Class<?> annotation : annotationTypesInThePackage()) {
            for (final Method element : annotation.getDeclaredMethods()) {
                elements.add(annotation.getSimpleName() + "." + element.getName() + " : "
                        + element.getReturnType().getSimpleName());
            }
        }

        assertThat(elements)
                .as("every element of this surface names a form or bounds a level, and an element "
                        + "added to it can express a read; the addition belongs in this list "
                        + "before it belongs in a declaration")
                .containsExactlyInAnyOrder(
                        "PacketType.phase : String",
                        "PacketType.direction : PacketDirection",
                        "Wire.value : Encoding",
                        "Text.maxBytes : int",
                        "Bytes.maxLength : int",
                        "Element.maxElements : int",
                        "Element.of : Encoding",
                        "Texts.maxElements : int",
                        "Texts.maxBytes : int",
                        "ByteArrays.maxElements : int",
                        "ByteArrays.maxLength : int");
    }

    @Test
    void everyAnnotationInThePackageIsRetainedInSourceOnly() {
        for (final Class<?> annotation : annotationTypesInThePackage()) {
            final Retention retention = annotation.getAnnotation(Retention.class);

            assertThat(retention)
                    .as(annotation.getName() + " must declare a retention rather than inherit the "
                            + "CLASS default by omission")
                    .isNotNull();
            assertThat(retention.value())
                    .as(annotation.getName() + " is read off the source during a compilation round "
                            + "and needed nowhere afterwards; CLASS would leave it in every "
                            + "compiled packet and RUNTIME would leave it reflectively reachable "
                            + "for the life of the process")
                    .isEqualTo(RetentionPolicy.SOURCE);
        }
    }

    @Test
    void everyAnnotationInThePackageTargetsOnlyTheDeclarationItDocuments() {
        final Map<String, Set<ElementType>> expected = Map.of(
                PacketType.class.getName(), Set.of(ElementType.TYPE),
                // TYPE is wider than "a listener interface", and it is the narrowest target Java
                // offers: there is no INTERFACE element type. What closes the gap is the processor,
                // which refuses the annotation on anything else with AC5026 rather than generating
                // nothing and saying nothing.
                ListenerAdapter.class.getName(), Set.of(ElementType.TYPE),
                Wire.class.getName(), Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT),
                Wire.Text.class.getName(), Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT),
                Wire.Bytes.class.getName(), Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT),
                Element.class.getName(), Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT),
                Element.Texts.class.getName(), Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT),
                Element.ByteArrays.class.getName(),
                Set.of(ElementType.FIELD, ElementType.RECORD_COMPONENT));

        for (final Class<?> annotation : annotationTypesInThePackage()) {
            final Target target = annotation.getAnnotation(Target.class);

            assertThat(target)
                    .as(annotation.getName() + " must declare a target rather than be writable on "
                            + "every declaration a Java program has")
                    .isNotNull();
            assertThat(Set.of(target.value()))
                    .as(annotation.getName() + " must target only what its documentation claims; "
                            + "a widened target is a place the processor was never written to look")
                    .isEqualTo(expected.get(annotation.getName()));
        }
    }

    @Test
    void thePackageHoldsExactlyTheAnnotationTypesThisWalkChecks() {
        assertThat(annotationTypesInThePackage())
                .as("every other test here walks whatever this discovery finds, so a type added to "
                        + "the package is checked automatically; it is named here so that adding "
                        + "one is still a decision")
                .containsExactlyInAnyOrder(
                        ListenerAdapter.class,
                        PacketType.class,
                        Wire.class,
                        Wire.Text.class,
                        Wire.Bytes.class,
                        Element.class,
                        Element.Texts.class,
                        Element.ByteArrays.class);
    }

    @Test
    void theDiscoveryFindsTheTypesThatAreThereRatherThanReportingAnEmptyPackage() {
        assertThat(annotationTypesInThePackage())
                .as("the walk reads compiled class files off the code source; a directory it "
                        + "resolved wrongly would report an empty package and pass every check "
                        + "above by scanning nothing")
                .isNotEmpty();
    }

    private static List<Class<?>> annotationTypesInThePackage() {
        final Path classes;
        try {
            classes = Path.of(Wire.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .resolve("de/splatgames/aether/connex/api/annotation");
        } catch (final URISyntaxException notAPath) {
            throw new IllegalStateException("Cannot locate the compiled annotation package.", notAPath);
        }

        final List<Class<?>> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(classes)) {
            files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".class"))
                    .filter(name -> !"package-info.class".equals(name))
                    .map(name -> "de.splatgames.aether.connex.api.annotation."
                            + name.substring(0, name.length() - ".class".length()))
                    .forEach(binaryName -> {
                        try {
                            final Class<?> type = Class.forName(binaryName, false,
                                    AnnotationSurfaceTest.class.getClassLoader());
                            if (type.isAnnotation()) {
                                found.add(type);
                            }
                        } catch (final ClassNotFoundException missing) {
                            throw new IllegalStateException("Cannot load " + binaryName, missing);
                        }
                    });
        } catch (final IOException unreadable) {
            throw new UncheckedIOException("Cannot list " + classes, unreadable);
        }
        return found;
    }

    @Test
    void theDirectionElementIsTheEnumItselfSoNoOtherDirectionCanBeWritten() throws NoSuchMethodException {
        assertThat(PacketType.class.getDeclaredMethod("direction").getReturnType())
                .as("a String direction would let a declaration name a third direction and be "
                        + "refused only where the registration is built")
                .isEqualTo(PacketDirection.class);
    }
}
