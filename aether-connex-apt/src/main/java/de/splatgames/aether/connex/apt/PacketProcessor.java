package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.apt.model.DeclaredTypes;
import de.splatgames.aether.connex.apt.model.Encodings;
import de.splatgames.aether.connex.apt.model.ListenerMethods;
import de.splatgames.aether.connex.apt.model.PacketComponent;
import de.splatgames.aether.connex.apt.model.PacketComponents;
import de.splatgames.aether.connex.apt.render.AdapterRenderer;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Writes the codec a packet declaration describes, as Java source a developer can read, keep and
 * stop generating.
 *
 * <p>The processor is rooted at
 * {@link de.splatgames.aether.connex.api.annotation.PacketType}, the one annotation of its family
 * that lands on a type. Every other annotation is read off the packet's own components rather than
 * looked up on its own, which is also what keeps a single annotation written on a record component
 * from counting twice: the component and the field {@code javac} synthesizes from it carry the same
 * mirror, and only the component is read.
 *
 * <p>What is emitted is one class per packet, in the packet's own package, named after it and
 * suffixed {@code Codec}. It holds the phase and the direction the declaration named and a
 * {@code codec()} factory built on
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder)}. Only the read half is generated: a packet writes
 * itself through {@link de.splatgames.aether.connex.api.buffer.Writable}, so generating a write
 * would be a second spelling of a method the packet already has.
 *
 * <h2>What is generated and what is left alone</h2>
 *
 * <p>A component that carries no annotation from
 * {@code de.splatgames.aether.connex.api.annotation} is a component this processor cannot describe -
 * a map, an optional, a nested record or a list of lists carries none by design - and a packet
 * holding one gets no generated codec at all, reported as a note rather than an error. Half a codec
 * would be worse than none: the packet's remaining components would be read in an order nothing
 * states.
 *
 * <p>A repeated component is declared as a {@code java.util.List} of its element type. That is the
 * shape this processor can construct, and a repetition spelled any other way is refused with the
 * same code as an element type that does not match, so the refusal names a declaration that can be
 * written rather than one that cannot.
 *
 * <h2>Diagnostics</h2>
 *
 * <p>Every refusal is reported through {@link javax.annotation.processing.Messager} against the
 * element that caused it, so {@code javac} resolves the file and the line itself and an IDE turns
 * the report into a link. Every code named below is declared on
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} and read from there, never spelled
 * as a number here: one catalog is what makes a developer's search land on one explanation. A
 * mistake this processor shares with the runtime is reported under the runtime's own number, and
 * only a mistake that has no runtime twin spends one from the {@code AC5000} band.
 *
 * <table class="striped">
 *   <caption>What each code means here</caption>
 *   <thead>
 *     <tr><th scope="col">Code</th><th scope="col">Refusal</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@code AC1006}</td><td>the annotated type does not implement {@code Packet}</td></tr>
 *     <tr><td>{@code AC1014}</td><td>the annotated type is an interface, an enum or is
 *         abstract</td></tr>
 *     <tr><td>{@code AC5000}</td><td>the read an annotation names cannot produce the component's
 *         declared type</td></tr>
 *     <tr><td>{@code AC5001}</td><td>one component carries more than one annotation of this
 *         family</td></tr>
 *     <tr><td>{@code AC5002}</td><td>a stated maximum is outside the range the read can reach</td></tr>
 *     <tr><td>{@code AC5003}</td><td>a repeated read does not match the component's repetition</td></tr>
 *     <tr><td>{@code AC5004}</td><td>the annotated type is a concrete class rather than a
 *         record</td></tr>
 *     <tr><td>{@code AC5005}</td><td>a component is named the same as a local the generated decode
 *         reserves for itself</td></tr>
 *     <tr><td>{@code AC5006}</td><td>{@code @PacketType} names a phase
 *         {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)}
 *         refuses</td></tr>
 *     <tr><td>{@code AC5025}</td><td>a component names a type the generated codec cannot see,
 *         because the packet declares it private or nests it inside something private</td></tr>
 *     <tr><td>{@code AC5026}</td><td>{@code @ListenerAdapter} is written on something that is not an
 *         interface</td></tr>
 *     <tr><td>{@code AC5027}</td><td>the annotated packet or listener interface is private, or nested
 *         inside something private, so the class generated beside it cannot name it</td></tr>
 *     <tr><td>{@code AC5028}</td><td>{@code @ListenerAdapter} is written on an interface with a method
 *         that returns a value, which an empty body cannot implement</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>This processor is rooted at two annotations rather than one. {@code @PacketType} lands on a
 * packet and produces its codec; {@link de.splatgames.aether.connex.api.annotation.ListenerAdapter}
 * lands on a listener interface and produces a class implementing it with an empty body for every
 * abstract method it declares or inherits. A nested type gets the same flattened name either way:
 * {@code Outer.Inner} gets {@code Outer_InnerCodec} or {@code Outer_InnerAdapter}. They share
 * this processor rather than having one each because they share everything a processor is: the same
 * rounds, the same {@code Filer}, the same read-back before a write, and the same catalog. What
 * they do not share is a renderer.
 *
 * <p>{@code AC5025} and {@code AC5026} sit above the schema parser's run rather than beside the six numbers before it
 * because those six were all spent before this processor needed a seventh, and the parser's run had
 * already been allocated above them. Moving it down would renumber codes that are published.
 *
 * <p>{@code AC1006} and {@code AC1014} are the codes
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry} reports for the same two mistakes
 * when a protocol is built, so a developer who searches either number lands on one explanation.
 * {@code AC5002} is the range the annotations themselves cannot state: a maximum has to be greater
 * than zero, because a read refuses one that is not, and no higher than {@code 2097151}, because a
 * count and a length both arrive as a three-byte variable-length integer and a maximum above that
 * ceiling is a check that can never fire. {@code AC5004}, {@code AC5005} and {@code AC5006} have no
 * runtime twin: a class that cannot be a record, a component named the same as a local this class
 * reserves for itself, and a phase
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)} would refuse are all
 * mistakes only a compilation can see before the packet is ever built.
 *
 * <h2>Repeated compilations</h2>
 *
 * <p>A generated file is read back before it is written, so a file whose contents are already what
 * this round would write keeps its bytes and its timestamp. What that does and does not promise -
 * and why it promises less under the build this repository runs than it looks like it should - is
 * written out on {@link GeneratedSource}, which is where the reading back happens.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance is used by one compilation, on the thread that compilation runs on, which is what
 * {@link javax.annotation.processing.Processor} requires of every implementation. It holds the
 * processing environment handed to {@code init} and nothing else, and it is not safe for use by two
 * compilations at once.
 *
 * {@snippet lang=java :
 * // Given this packet:
 * @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
 * public record LoginRequest(
 *         @Wire.Text(maxBytes = 16) String username,
 *         @Wire(Wire.Encoding.VAR_INT) int protocolVersion)
 *         implements Packet<LoginListener> {
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(username());
 *         buffer.writeVarInt(protocolVersion());
 *     }
 *
 *     @Override
 *     public void handle(LoginListener listener) {
 *         listener.onLoginRequest(this);
 *     }
 * }
 *
 * // the processor writes LoginRequestCodec next to it, and a registration reads:
 * registry.register(LoginRequestCodec.phase(), LoginRequestCodec.direction(), 0x00,
 *         LoginRequest.class, LoginListener.class, LoginRequestCodec.codec());
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.annotation.PacketType
 * @since 0.1.0
 */
@SupportedAnnotationTypes({
        "de.splatgames.aether.connex.api.annotation.PacketType",
        "de.splatgames.aether.connex.api.annotation.ListenerAdapter",
        "de.splatgames.aether.connex.api.annotation.Wire",
        "de.splatgames.aether.connex.api.annotation.Wire.Text",
        "de.splatgames.aether.connex.api.annotation.Wire.Bytes",
        "de.splatgames.aether.connex.api.annotation.Element",
        "de.splatgames.aether.connex.api.annotation.Element.Texts",
        "de.splatgames.aether.connex.api.annotation.Element.ByteArrays"})
public final class PacketProcessor extends AbstractProcessor {

    /**
     * The largest value a count or a length can carry, because both arrive as a three-byte
     * variable-length integer. The constant the buffer checks against is private to it, so the
     * number is repeated here rather than shared, exactly as every other place in the framework that
     * needs it repeats it.
     */
    private static final int REACHABLE_VAR_INT_CEILING = 2_097_151;

    /**
     * The questions about declared types, created once {@code javac} has handed over an environment.
     *
     * <p>Not final and null until {@link #init(ProcessingEnvironment)} runs, which is what a
     * processor's lifecycle imposes: the compiler constructs the instance through a service loader
     * and only afterwards tells it which compilation it belongs to.
     */
    private DeclaredTypes declaredTypes;

    /**
     * The questions about wire encodings, created alongside {@link #declaredTypes} and null until
     * then for the same reason.
     */
    private Encodings encodings;

    /**
     * Where a rendered file goes, created alongside {@link #declaredTypes} and null until then for
     * the same reason.
     */
    private GeneratedSource generatedSource;

    /**
     * Creates a processor.
     *
     * <p>The compiler creates the instance, either from the service declaration on this module's own
     * class path entry or from a {@code CompilationTask}. Nothing is usable until {@code javac} has
     * called {@link #init(javax.annotation.processing.ProcessingEnvironment)}.
     */
    public PacketProcessor() {
        // The processing environment arrives through init, which is what AbstractProcessor exists
        // for; a constructor that took one could not be found by a service loader.
    }

    /**
     * Takes the processing environment and builds the collaborators that need it.
     *
     * <p>Each of the three is a question or a job that needs the compilation's own utilities and
     * holds nothing else, so each is built once here rather than being handed a
     * {@link ProcessingEnvironment} on every call.
     *
     * @param environment the environment {@code javac} hands every processor
     * @throws NullPointerException if the environment is {@code null}
     */
    @Override
    public synchronized void init(final @NotNull ProcessingEnvironment environment) {
        super.init(environment);
        this.declaredTypes = new DeclaredTypes(environment);
        this.encodings = new Encodings(environment);
        this.generatedSource = new GeneratedSource(environment);
    }

    /**
     * Answers with the latest source version this compiler supports.
     *
     * <p>Nothing here reads a language feature that could be newer than the processor, so claiming
     * the compiler's own latest is honest and keeps a build on a newer JDK from warning about a
     * processor that is behind it.
     *
     * @return the latest source version {@code javac} supports
     */
    @Override
    public @NotNull SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    /**
     * Handles one round: every packet gets a codec and every annotated listener gets an adapter.
     *
     * <p>Every annotation of {@code de.splatgames.aether.connex.api.annotation} is named in
     * {@link SupportedAnnotationTypes} and claimed by answering {@code true}. This processor is the
     * reader those annotations are written for: the component annotations are read off a packet's
     * components rather than looked up on their own, but they are this processor's input all the
     * same. Leaving them unclaimed made {@code javac -Xlint:all} warn that no processor claimed them,
     * and a build that adds {@code -Werror} failed on that warning although the codec was generated.
     *
     * <p>An annotated element that is not a type is skipped rather than refused. Both annotations
     * target types only, so anything else here was rejected by {@code javac} before this ran, and a
     * second refusal would report the same mistake twice.
     *
     * @param annotations the annotations this round asked about, unused because both are handled
     *                    unconditionally
     * @param round       the round to read the annotated elements out of
     * @return {@code true}, always, because these annotations are this processor's own
     * @throws NullPointerException if either argument is {@code null}
     */
    @Override
    public boolean process(final @NotNull Set<? extends TypeElement> annotations,
                           final @NotNull RoundEnvironment round) {
        if (round.processingOver()) {
            return true;
        }
        for (final javax.lang.model.element.Element annotated
                : round.getElementsAnnotatedWith(PacketType.class)) {
            if (annotated instanceof TypeElement type) {
                describe(type);
            }
        }
        for (final javax.lang.model.element.Element annotated
                : round.getElementsAnnotatedWith(ListenerAdapter.class)) {
            if (annotated instanceof TypeElement type) {
                adapterFor(type);
            }
        }
        return true;
    }

    /**
     * Refuses everything wrong with one packet declaration, then emits its codec if nothing was.
     *
     * <p>Every check runs regardless of whether an earlier one already failed, and every component is
     * validated regardless of whether the type itself was refused. Configuration errors are
     * collected and reported together in this framework, and a type-level refusal
     * returning early would silently suppress every component-level mistake on the same type, costing
     * the developer a second compilation to find what this round already saw.
     *
     * <p>The {@code &} below is deliberate and is not a typo for {@code &&}: it evaluates both checks
     * every time, so a type that is neither concrete nor carries a valid phase reports both mistakes
     * in one compilation rather than the second waiting for the first to be fixed.
     *
     * <p>Nothing is emitted unless every component produced a read. Half a codec would be worse than
     * none, because the packet's remaining components would be read in an order nothing states.
     */
    private void describe(final @NotNull TypeElement type) {
        final PacketType annotation = type.getAnnotation(PacketType.class);
        boolean complete = isAConcretePacketClass(type) & validatePhase(type, annotation)
                & isVisibleToAGeneratedSibling(type, "codec");
        final List<PacketComponent> components = PacketComponents.of(type);
        final List<CodecRenderer.Read> reads = new ArrayList<>(components.size());
        for (final PacketComponent component : components) {
            if (PacketComponents.reservedByTheGenerator(components, component.name())) {
                error(component.declaration(), Diagnostics.COMPONENT_NAME_RESERVED_BY_GENERATOR,
                        "Component " + component.name() + " of " + type.getQualifiedName()
                                + " is named " + component.name() + ", which the generated decode "
                                + "already reserves for its own buffer parameter or for another "
                                + "repeated component's count or index local.",
                        "Rename this component to a name the generator does not already use.");
                complete = false;
                continue;
            }
            final CodecRenderer.Read read = read(type, component);
            if (read == null) {
                complete = false;
            } else {
                reads.add(read);
            }
        }
        if (!complete) {
            return;
        }
        emit(type, reads);
    }

    /**
     * Refuses a type that cannot be a packet this generator can write a codec for.
     *
     * <p>Four shapes are refused and each carries its own sentence, because what the developer should
     * do about an interface is not what they should do about an abstract class. The first two
     * refusals are the ones {@link de.splatgames.aether.connex.api.registry.PacketRegistry} also
     * reports when a protocol is built, under the same numbers, so a search lands on one explanation.
     *
     * @return whether the type passed every one of them
     */
    private boolean isAConcretePacketClass(final @NotNull TypeElement type) {
        boolean accepted = true;
        if (!this.declaredTypes.isAPacket(type)) {
            error(type, Diagnostics.NOT_A_PACKET_CLASS,
                    type.getQualifiedName() + " is annotated as a packet, but it does not implement "
                            + DeclaredTypes.PACKET + ".",
                    "Implement Packet on this type, naming the listener it dispatches to, or remove "
                            + "the annotation.");
            accepted = false;
        }
        final ElementKind kind = type.getKind();
        if (kind == ElementKind.INTERFACE || kind == ElementKind.ANNOTATION_TYPE) {
            reportPacketTypeNotConcrete(type, "Interface",
                    "no instance of it can ever exist to be written onto a buffer",
                    "interface it implements");
            accepted = false;
        } else if (kind == ElementKind.ENUM) {
            reportPacketTypeNotConcrete(type, "Enum",
                    "its constants are fixed instances that already exist and are never produced by "
                            + "a generated constructor call",
                    "enum whose constants it happens to carry");
            accepted = false;
        } else if (type.getModifiers().contains(Modifier.ABSTRACT)) {
            reportPacketTypeNotConcrete(type, "Abstract class",
                    "no instance of it can ever exist to be written onto a buffer",
                    "abstract class it extends");
            accepted = false;
        } else if (kind != ElementKind.RECORD) {
            error(type, Diagnostics.PACKET_TYPE_MUST_BE_A_RECORD,
                    "Class " + type.getQualifiedName() + " is annotated as a packet, but it is not a "
                            + "record: this generator reads members in field declaration order and "
                            + "binds them positionally to a constructor, and it has no way to learn "
                            + "whether a hand-written constructor's parameter order actually matches "
                            + "that field order, so two components of the same type bound in the "
                            + "wrong order would decode with their values swapped, silently.",
                    "Declare this type as a record, in the field order its wire form should read, or "
                            + "remove the annotation and keep the hand-written codec this framework "
                            + "already supports for a class that cannot be a record.");
            accepted = false;
        }
        return accepted;
    }

    /**
     * Refuses an annotated type that a class generated beside it cannot name.
     *
     * <p>The codec and the adapter are both generated into the type's own package as top-level
     * classes, so they see what any sibling class sees. A type declared {@code private}, or nested
     * inside a {@code private} type, is out of reach from there, and without this refusal the
     * compiler reports {@code has private access} inside the generated file instead of at the
     * declaration. The question is the one already asked of a component's type, asked of the
     * annotated type and every type around it.
     *
     * @param what what is generated beside the type, for the sentence
     * @return whether a class generated beside the type can name it
     */
    private boolean isVisibleToAGeneratedSibling(final @NotNull TypeElement type,
                                                 final @NotNull String what) {
        final TypeElement hidden = this.declaredTypes.firstTypeAGeneratedSiblingCannotSee(type.asType());
        if (hidden == null) {
            return true;
        }
        error(type, Diagnostics.ANNOTATED_TYPE_NOT_VISIBLE,
                type.getQualifiedName() + " is annotated for generation, but "
                        + (hidden.equals(type) ? "it is private" : "it is nested inside "
                        + hidden.getQualifiedName() + ", which is private")
                        + ", so the " + what + " generated beside it cannot name it.",
                "Widen " + hidden.getSimpleName() + " to at least package-private. The " + what
                        + " is generated into the same package, so package-private is enough.");
        return false;
    }

    /**
     * Refuses a phase name {@link PhaseId#of(String)} would refuse.
     *
     * <p>{@code PhaseId.of} applies every check a phase name has to pass, and re-implementing that
     * check here instead of calling it would be a second copy of the same rule, free to drift from
     * the first. Calling it against the literal the annotation states is what turns an
     * {@link IllegalArgumentException} that would otherwise surface out of generated code, the first
     * time the packet is registered, into a compile-time refusal against the declaration that caused
     * it.
     *
     * @param annotation the annotation read off the type, or {@code null} if it could not be read,
     *                   which is a mistake reported elsewhere and not a phase to check
     * @return whether the phase name is one {@code PhaseId} accepts
     */
    private boolean validatePhase(final @NotNull TypeElement type,
                                  final @Nullable PacketType annotation) {
        if (annotation == null) {
            return true;
        }
        try {
            PhaseId.of(annotation.phase());
            return true;
        } catch (final IllegalArgumentException invalid) {
            error(type, Diagnostics.PACKET_TYPE_PHASE_INVALID,
                    "@PacketType(phase = \"" + escape(annotation.phase()) + "\") on "
                            + type.getQualifiedName() + " names a phase PhaseId.of refuses: "
                            + oneLine(invalid.getMessage()),
                    "Choose a phase name PhaseId.of accepts: non-empty, and free of whitespace, "
                            + "control characters, format characters and unpaired surrogates.");
            return false;
        }
    }

    /**
     * Builds the read for one component, or refuses it.
     *
     * <p>Exactly one annotation of the family names how a component travels. None means this
     * generator cannot describe the packet at all, which is a note rather than an error: a map, an
     * optional, a nested record or a list of lists carries none by design, and the answer is a
     * hand-written codec rather than a mistake to fix. More than one is a genuine contradiction, and
     * is refused.
     *
     * @return the read, or {@code null} if the component was refused or is undescribable
     */
    private @Nullable CodecRenderer.Read read(final @NotNull TypeElement type,
                                              final @NotNull PacketComponent component) {
        final Wire wire = component.declaration().getAnnotation(Wire.class);
        final Wire.Text text = component.declaration().getAnnotation(Wire.Text.class);
        final Wire.Bytes bytes = component.declaration().getAnnotation(Wire.Bytes.class);
        final Element elements = component.declaration().getAnnotation(Element.class);
        final Element.Texts texts = component.declaration().getAnnotation(Element.Texts.class);
        final Element.ByteArrays arrays =
                component.declaration().getAnnotation(Element.ByteArrays.class);

        final List<String> stated = new ArrayList<>();
        if (wire != null) {
            stated.add("@Wire");
        }
        if (text != null) {
            stated.add("@Wire.Text");
        }
        if (bytes != null) {
            stated.add("@Wire.Bytes");
        }
        if (elements != null) {
            stated.add("@Element");
        }
        if (texts != null) {
            stated.add("@Element.Texts");
        }
        if (arrays != null) {
            stated.add("@Element.ByteArrays");
        }

        if (stated.isEmpty()) {
            this.processingEnv.getMessager().printMessage(Kind.NOTE,
                    "No codec is generated for " + type.getQualifiedName() + ": its component "
                            + component.name() + " carries no annotation naming how it is read, so "
                            + "this packet's codec stays hand-written.", component.declaration());
            return null;
        }
        if (stated.size() > 1) {
            error(component.declaration(), Diagnostics.MORE_THAN_ONE_ENCODING_ANNOTATION,
                    "Component " + component.name() + " of " + type.getQualifiedName() + " carries "
                            + String.join(" and ", stated) + ", and each of them names a read of its "
                            + "own.", "Keep the one annotation that describes how this component "
                            + "travels and remove the others.");
            return null;
        }

        if (wire != null) {
            return readValue(type, component, wire);
        }
        if (text != null) {
            return readText(type, component, text);
        }
        if (bytes != null) {
            return readBytes(type, component, bytes);
        }
        if (elements != null) {
            return readElements(type, component, elements);
        }
        if (texts != null) {
            return readTexts(type, component, texts);
        }
        return readByteArrays(type, component, arrays);
    }

    /**
     * Builds the read for a scalar component, or refuses it.
     *
     * <p>The visibility check runs only once the type matched. A component whose declared type the
     * encoding cannot produce has already been refused for that, and reporting that its type is also
     * out of reach would send the developer after a second mistake that disappears when the first is
     * fixed.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readValue(final @NotNull TypeElement type,
                                                   final @NotNull PacketComponent component,
                                                   final @NotNull Wire wire) {
        final Wire.Encoding encoding = wire.value();
        if (!this.encodings.produces(encoding, component.type())) {
            reportWireReadTypeMismatch(type, component, "@Wire(Wire.Encoding." + encoding + ")",
                    "PacketBuffer." + CodecRenderer.reader(encoding), Encodings.produced(encoding),
                    "Name the encoding this component's type is actually read with, or declare the "
                            + "component as the type that encoding produces.");
            return null;
        }
        if (refuseATypeTheGeneratedCodecCannotSee(type, component, component.type())) {
            return null;
        }
        return CodecRenderer.scalar(component.name(),
                this.declaredTypes.renderedNameOf(component.type()), encoding,
                this.encodings.enumTypeOf(encoding, component.type()));
    }

    /**
     * Builds the read for a text component, or refuses it.
     *
     * <p>Both checks run before either answer is given, so a component that is neither a
     * {@code String} nor within a reachable bound reports both mistakes in one compilation.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readText(final @NotNull TypeElement type,
                                                  final @NotNull PacketComponent component,
                                                  final @NotNull Wire.Text text) {
        boolean accepted = true;
        if (!this.declaredTypes.isString(component.type())) {
            reportWireReadTypeMismatch(type, component, "@Wire.Text",
                    "PacketBuffer.readString(int)", "a " + DeclaredTypes.STRING,
                    "Declare this component as a String, or annotate it with the type it is "
                            + "actually read as.");
            accepted = false;
        }
        if (!withinReach(component, "@Wire.Text", "maxBytes", text.maxBytes())) {
            accepted = false;
        }
        if (!accepted) {
            return null;
        }
        return CodecRenderer.text(component.name(), text.maxBytes());
    }

    /**
     * Builds the read for a byte-array component, or refuses it.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readBytes(final @NotNull TypeElement type,
                                                   final @NotNull PacketComponent component,
                                                   final @NotNull Wire.Bytes bytes) {
        boolean accepted = true;
        if (!DeclaredTypes.isByteArray(component.type())) {
            reportWireReadTypeMismatch(type, component, "@Wire.Bytes",
                    "PacketBuffer.readByteArray(int)", "a byte[]",
                    "Declare this component as a byte[], or annotate it with the type it is actually "
                            + "read as.");
            accepted = false;
        }
        if (!withinReach(component, "@Wire.Bytes", "maxLength", bytes.maxLength())) {
            accepted = false;
        }
        if (!accepted) {
            return null;
        }
        return CodecRenderer.byteArray(component.name(), bytes.maxLength());
    }

    /**
     * Builds the read for a repeated scalar component, or refuses it.
     *
     * <p>The element type is {@code null} for anything that is not a {@code List} of exactly one
     * thing, and that is refused with the same code as an element type the encoding cannot produce:
     * the refusal then names a declaration that can be written rather than one that cannot.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readElements(final @NotNull TypeElement type,
                                                      final @NotNull PacketComponent component,
                                                      final @NotNull Element elements) {
        boolean accepted = true;
        final TypeMirror element = this.declaredTypes.repetitionElementOf(component.type());
        if (element == null || !this.encodings.produces(elements.of(), element)) {
            reportRepeatedReadTypeMismatch(type, component,
                    "@Element(of = Wire.Encoding." + elements.of() + ")",
                    Encodings.produced(elements.of()),
                    "Declare this component as a " + DeclaredTypes.LIST + " of what that encoding "
                            + "produces, or name the encoding its elements are actually read with.");
            accepted = false;
        }
        if (!withinReach(component, "@Element", "maxElements", elements.maxElements())) {
            accepted = false;
        }
        if (!accepted) {
            return null;
        }
        if (refuseATypeTheGeneratedCodecCannotSee(type, component, element)) {
            return null;
        }
        return CodecRenderer.repeatedScalar(component.name(), type.getQualifiedName().toString(),
                elements.maxElements(), this.declaredTypes.renderedNameOf(element), elements.of(),
                this.encodings.enumTypeOf(elements.of(), element));
    }

    /**
     * Builds the read for a repeated text component, or refuses it.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readTexts(final @NotNull TypeElement type,
                                                   final @NotNull PacketComponent component,
                                                   final @NotNull Element.Texts texts) {
        boolean accepted = true;
        final TypeMirror element = this.declaredTypes.repetitionElementOf(component.type());
        if (element == null || !this.declaredTypes.isString(element)) {
            reportRepeatedReadTypeMismatch(type, component, "@Element.Texts", DeclaredTypes.STRING,
                    "Declare this component as a " + DeclaredTypes.LIST + " of String, or annotate "
                            + "it with the shape it actually has.");
            accepted = false;
        }
        if (!withinReach(component, "@Element.Texts", "maxElements", texts.maxElements())) {
            accepted = false;
        }
        if (!withinReach(component, "@Element.Texts", "maxBytes", texts.maxBytes())) {
            accepted = false;
        }
        if (!accepted) {
            return null;
        }
        return CodecRenderer.repeatedText(component.name(), type.getQualifiedName().toString(),
                texts.maxElements(), texts.maxBytes());
    }

    /**
     * Builds the read for a repeated byte-array component, or refuses it.
     *
     * @return the read, or {@code null} if the component was refused
     */
    private @Nullable CodecRenderer.Read readByteArrays(final @NotNull TypeElement type,
                                                        final @NotNull PacketComponent component,
                                                        final @NotNull Element.ByteArrays arrays) {
        boolean accepted = true;
        final TypeMirror element = this.declaredTypes.repetitionElementOf(component.type());
        if (element == null || !DeclaredTypes.isByteArray(element)) {
            reportRepeatedReadTypeMismatch(type, component, "@Element.ByteArrays", "byte[]",
                    "Declare this component as a " + DeclaredTypes.LIST + " of byte[], or annotate "
                            + "it with the shape it actually has.");
            accepted = false;
        }
        if (!withinReach(component, "@Element.ByteArrays", "maxElements", arrays.maxElements())) {
            accepted = false;
        }
        if (!withinReach(component, "@Element.ByteArrays", "maxLength", arrays.maxLength())) {
            accepted = false;
        }
        if (!accepted) {
            return null;
        }
        return CodecRenderer.repeatedByteArray(component.name(), type.getQualifiedName().toString(),
                arrays.maxElements(), arrays.maxLength());
    }

    /**
     * Refuses a stated maximum the read it bounds can never reach.
     *
     * <p>Two ways to be unreachable, and the refusal says which. Zero or less is refused by the read
     * itself at run time; anything above the ceiling is a check that can never fire, because a count
     * and a length both arrive as a three-byte variable-length integer.
     *
     * @param annotation the annotation as the developer wrote it, for the sentence
     * @param name       the attribute's own name, for the sentence
     * @param stated     what the developer stated
     * @return whether the maximum is inside the range the read can use
     */
    private boolean withinReach(final @NotNull PacketComponent component,
                                final @NotNull String annotation,
                                final @NotNull String name,
                                final int stated) {
        if (stated > 0 && stated <= REACHABLE_VAR_INT_CEILING) {
            return true;
        }
        final String why = stated <= 0
                ? "a read refuses a maximum that is not greater than zero"
                : "a count and a length both arrive as a three-byte variable-length integer, so no "
                        + "maximum above " + REACHABLE_VAR_INT_CEILING + " can ever be reached";
        error(component.declaration(), Diagnostics.DECLARED_MAXIMUM_OUT_OF_RANGE,
                annotation + " on component " + component.name() + " states " + name + " = " + stated
                        + ", which is outside the range this read can use: " + why + ".",
                "State a " + name + " between 1 and " + REACHABLE_VAR_INT_CEILING
                        + ", chosen for what this component is worth allocating for.");
        return false;
    }

    /**
     * Renders one packet's codec and hands it to the source output.
     *
     * <p>The generated name flattens nesting rather than reproducing it: a packet nested inside
     * another type would otherwise want a nested generated class, and a class generated beside the
     * outer type cannot be nested inside it. Replacing the separator keeps one file per packet in the
     * packet's own package, with a name that still says which packet it belongs to.
     */
    private void emit(final @NotNull TypeElement type,
                      final @NotNull List<CodecRenderer.Read> reads) {
        final PacketType annotation = type.getAnnotation(PacketType.class);
        final String packageName = this.processingEnv.getElementUtils()
                .getPackageOf(type).getQualifiedName().toString();
        final String qualified = type.getQualifiedName().toString();
        final String generated = flattenedName(packageName, qualified) + "Codec";
        final String source = CodecRenderer.render(qualified, packageName, generated,
                PacketProcessor.class.getName(), CodecRenderer.Regeneration.ON_THE_NEXT_COMPILATION,
                annotation.phase(), annotation.direction(), reads);
        this.generatedSource.write(type, packageName, generated, source);
    }

    /**
     * Renders one listener interface's adapter and hands it to the source output.
     *
     * <p>An adapter is asked for on an interface, and only on one: a class already chooses which
     * methods it has, and generating a second class implementing it would answer a question nobody
     * asked. Refused rather than ignored, because an annotation that does nothing where it was
     * written is worse than one that says it does not belong there.
     */
    private void adapterFor(final @NotNull TypeElement type) {
        if (type.getKind() != ElementKind.INTERFACE) {
            error(type, Diagnostics.LISTENER_ADAPTER_NOT_AN_INTERFACE,
                    "@ListenerAdapter is written on " + type.getQualifiedName()
                            + ", which is a " + type.getKind().toString().toLowerCase(Locale.ROOT)
                            + " rather than an interface.",
                    "Write it on the listener interface whose methods the adapter should implement, "
                            + "or delete it: a class already decides which methods it has.");
            return;
        }
        boolean complete = isVisibleToAGeneratedSibling(type, "adapter");
        for (final ListenerMethods.Returning returning
                : ListenerMethods.valueReturningMethodsOf(type, this.processingEnv)) {
            final boolean declaredHere = returning.method().getEnclosingElement().equals(type);
            error(declaredHere ? returning.method() : type,
                    Diagnostics.LISTENER_ADAPTER_METHOD_RETURNS_A_VALUE,
                    "@ListenerAdapter is written on " + type.getQualifiedName() + ", whose method "
                            + returning.method().getSimpleName() + " returns "
                            + returning.returnType() + (declaredHere ? "" : " (inherited from "
                            + ((TypeElement) returning.method().getEnclosingElement())
                            .getQualifiedName() + ")")
                            + ", and an empty adapter has no value to return.",
                    "Declare the method void, give it a default body in the interface, or remove "
                            + "@ListenerAdapter and implement the interface by hand.");
            complete = false;
        }
        if (!complete) {
            return;
        }
        final String packageName = this.processingEnv.getElementUtils()
                .getPackageOf(type).getQualifiedName().toString();
        final String qualified = type.getQualifiedName().toString();
        final String nested = relativeName(packageName, qualified);
        final String generated = flattenedName(packageName, qualified) + AdapterRenderer.SUFFIX;
        this.generatedSource.write(type, packageName, generated,
                AdapterRenderer.render(packageName, generated, nested,
                        ListenerMethods.signaturesOf(type, this.processingEnv, this.declaredTypes)));
    }

    /**
     * Returns a type's name relative to its package, which is how a file in that package names it.
     *
     * @param packageName the package of the type, empty for the default package
     * @param qualified   the qualified name of the type
     * @return {@code Outer.Inner} for {@code com.example.Outer.Inner} in {@code com.example}
     */
    private static @NotNull String relativeName(final @NotNull String packageName,
                                                final @NotNull String qualified) {
        return packageName.isEmpty() ? qualified : qualified.substring(packageName.length() + 1);
    }

    /**
     * Returns the name a type nested in other types gets as a top-level class beside them.
     *
     * <p>A class generated beside the outer type cannot be nested inside it, so the nesting is
     * flattened: {@code Outer.Inner} becomes {@code Outer_Inner}. Codecs and adapters share this one
     * spelling, so a reader who knows one finds the other.
     *
     * @param packageName the package of the type, empty for the default package
     * @param qualified   the qualified name of the type
     * @return the type's name relative to its package, with every {@code .} replaced by {@code _}
     */
    private static @NotNull String flattenedName(final @NotNull String packageName,
                                                 final @NotNull String qualified) {
        return relativeName(packageName, qualified).replace('.', '_');
    }

    /**
     * Refuses a component whose type a class generated beside the packet cannot name.
     *
     * <p>Split from the question it asks so that the question has no diagnostics in it: what is out
     * of reach is {@link DeclaredTypes}' answer, and what to do about it is this method's.
     *
     * @param named the type to check, which is the component's own type for a scalar and the element
     *              type for a repetition
     * @return whether the component was refused, so a caller can stop rather than render
     */
    private boolean refuseATypeTheGeneratedCodecCannotSee(final @NotNull TypeElement type,
                                                          final @NotNull PacketComponent component,
                                                          final @NotNull TypeMirror named) {
        final TypeElement hidden = this.declaredTypes.firstTypeAGeneratedSiblingCannotSee(named);
        if (hidden == null) {
            return false;
        }
        error(component.declaration(), Diagnostics.COMPONENT_TYPE_NOT_VISIBLE,
                "Component " + component.name() + " of " + type.getQualifiedName() + " names "
                        + hidden.getQualifiedName() + ", which is private and so cannot be named by "
                        + "the codec generated beside it.",
                "Widen " + hidden.getSimpleName() + " to at least package-private, or move it out "
                        + "of the packet. The codec is generated into this package, so a "
                        + "package-private type beside the packet is enough.");
        return true;
    }

    /**
     * Reports that a type annotated as a packet cannot be a concrete one.
     *
     * <p>One raiser for each code two or more refusals need, because a code is reported from exactly
     * one place. What differs between those refusals is the sentence each one carries, and a sentence
     * is an argument rather than a reason for a second reporting site.
     *
     * @param kind    what the type is, as the sentence opens with it
     * @param why     the clause saying why that shape cannot be a packet
     * @param instead what to annotate instead, completing the action line
     */
    private void reportPacketTypeNotConcrete(final @NotNull TypeElement type,
                                             final @NotNull String kind,
                                             final @NotNull String why,
                                             final @NotNull String instead) {
        error(type, Diagnostics.PACKET_TYPE_NOT_CONCRETE,
                kind + " " + type.getQualifiedName() + " is annotated as a packet, but " + why + ".",
                "Annotate the concrete class or record this connection actually sends, not the "
                        + instead + ".");
    }

    /**
     * Reports that the read an annotation names cannot produce the component's declared type.
     *
     * @param annotation the annotation as the developer wrote it
     * @param read       the buffer method that read names
     * @param produced   what that method produces
     * @param action     what to do about it
     */
    private void reportWireReadTypeMismatch(final @NotNull TypeElement type,
                                            final @NotNull PacketComponent component,
                                            final @NotNull String annotation,
                                            final @NotNull String read,
                                            final @NotNull String produced,
                                            final @NotNull String action) {
        error(component.declaration(), Diagnostics.WIRE_READ_TYPE_MISMATCH,
                annotation + " on component " + component.name() + " of " + type.getQualifiedName()
                        + " names " + read + ", which produces " + produced + " and cannot decode "
                        + "the declared type " + component.type() + ".",
                action);
    }

    /**
     * Reports that a repeated read does not match the component's repetition.
     *
     * @param annotation the annotation as the developer wrote it
     * @param element    what the annotation says the repetition holds
     * @param action     what to do about it
     */
    private void reportRepeatedReadTypeMismatch(final @NotNull TypeElement type,
                                                final @NotNull PacketComponent component,
                                                final @NotNull String annotation,
                                                final @NotNull String element,
                                                final @NotNull String action) {
        error(component.declaration(), Diagnostics.REPEATED_READ_TYPE_MISMATCH,
                annotation + " on component " + component.name() + " of " + type.getQualifiedName()
                        + " names a repetition of " + element + ", which the declared type "
                        + component.type() + " is not.",
                action);
    }

    /**
     * Reports one refusal against the element that caused it.
     *
     * <p>The shape every refusal here has: the code, then what is wrong, then what to do about it.
     * Reporting against the element is what lets {@code javac} resolve the file and the line itself,
     * and what turns the report into a link in an IDE.
     *
     * @param at          the element to attach the report to
     * @param code        the code, read from the catalog at the call site rather than held here
     * @param description what is wrong, as a finished sentence
     * @param action      what to do about it, as a finished sentence
     */
    private void error(final @NotNull javax.lang.model.element.Element at,
                       final @NotNull DiagnosticCode code,
                       final @NotNull String description,
                       final @NotNull String action) {
        this.processingEnv.getMessager().printMessage(Kind.ERROR,
                code.id() + ": " + description + " Fix: " + action, at);
    }

    /**
     * Folds the line terminators of a borrowed sentence so a refusal stays one message.
     *
     * <p>{@link PhaseId} quotes the offending name back in its own sentence, and that sentence is not
     * written for a build log: a control character in the name arrives in it as itself, so a phase
     * carrying a newline would split one refusal across two lines and the second half would read as a
     * message of its own.
     *
     * <p>Only the line terminators are folded, because the rest of the sentence is {@code PhaseId}'s
     * and reads best as {@code PhaseId} wrote it.
     */
    private static @NotNull String oneLine(final @NotNull String message) {
        return message.replace("\r", "\\r").replace("\n", "\\n");
    }

    /**
     * Escapes a name being quoted back into a refusal as a Java string literal would spell it.
     *
     * <p>A phase name is quoted back into the refusal as the annotation spells it, so the sentence
     * reads as the line the developer wrote. That is a diagnostic's escaping and not the renderer's:
     * what a generated file does with the same name is the renderer's rule to change, and a message
     * that followed it would change with it for no reason a reader could see.
     */
    private static @NotNull String escape(final @NotNull String literal) {
        return literal.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
