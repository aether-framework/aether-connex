package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.diagnostic.Diagnostic;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.core.internal.FrameDecoder;
import de.splatgames.aether.connex.core.internal.FrameEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class PipelineSlotsTest {

    @ParameterizedTest
    @MethodSource("frameworkSlots")
    void installingAHandlerUnderAFrameworkSlotNameIsRefusedWithADefinitionError(final String slot) {
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, () -> PipelineSlots.userSlot(slot));

        assertThat(failure.problems())
                .singleElement()
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PIPELINE_SLOT_RESERVED);
                    assertThat(problem.code().id()).isEqualTo("AC1012");
                    assertThat(problem.description()).contains(slot);
                });
    }

    @ParameterizedTest
    @MethodSource("frameworkSlots")
    void theRefusalNamesTheReservedSlotToUseInstead(final String slot) {
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, () -> PipelineSlots.userSlot(slot));

        assertThat(failure.problems())
                .singleElement()
                .extracting(Diagnostic::action)
                .asString()
                .contains(PipelineSlots.USER_HANDLER);
    }

    @Test
    void theReservedUserSlotIsAcceptedBecauseItIsTheSlotACallerIsMeantToAskFor() {
        assertThat(PipelineSlots.userSlot(PipelineSlots.USER_HANDLER)).isEqualTo(PipelineSlots.USER_HANDLER);
    }

    @Test
    void aNameOfTheCallersOwnIsHandedBackAndReachesThePipelineUnderThatName() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelHandler audit = new ChannelInboundHandlerAdapter();

        channel.pipeline().addLast(PipelineSlots.userSlot("audit"), audit);

        assertThat(channel.pipeline().get("audit")).isSameAs(audit);
        channel.finishAndReleaseAll();
    }

    // Unicode escapes rather than the literal characters themselves, because every one of these
    // renders as nothing or as a reordering of what follows it: U+00A0 (no-break space), U+2007
    // (figure space), U+200B (zero-width space), U+FEFF (byte order mark) and U+202E
    // (right-to-left override, which reverses the rest of any line it is printed into, including
    // AC1012's own). None of them is caught by String#isBlank, which is exactly why they were
    // reachable before.
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t", "\u00A0", "\u2007", "\u200B", "\uFEFF", "\u202E"})
    void aBlankSlotNameIsRefusedBecauseNothingCouldAddressTheHandlerAfterwards(final String blank) {
        assertThatThrownBy(() -> PipelineSlots.userSlot(blank))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    // A name that mixes an invisible or reordering code point in with something that renders is
    // accepted: "my handler" has an interior space, "audit\u202Etrail" has a right-to-left override
    // (U+202E) next to letters that still render, and "audit trail" is the same interior-space case
    // spelled out. None of these is made up entirely of whitespace, space, control or format code
    // points, so validate(String) does not treat any of them as blank - a Netty handler name is the
    // caller's to choose, and Netty itself accepts a space in one. A unicode escape is used rather
    // than the literal character, for the same reason the blank-name cases above do the same.
    @ParameterizedTest
    @ValueSource(strings = {"my handler", "audit\u202Etrail", "audit trail"})
    void aNameThatRendersSomethingIsAcceptedEvenWithAnInteriorSpaceOrFormatCodePoint(final String name) {
        assertThat(PipelineSlots.userSlot(name)).isEqualTo(name);
    }

    @Test
    void aNullSlotNameIsRefused() {
        assertThatThrownBy(() -> PipelineSlots.userSlot(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("name");
    }

    @Test
    void aSlotNameContainingAnUnpairedSurrogateIsRefused() {
        assertThatThrownBy(() -> PipelineSlots.userSlot("audit\uD800trail"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("surrogate");
    }

    @Test
    void noTwoDeclaredSlotsShareAName() {
        assertThat(declaredSlots()).doesNotHaveDuplicates();
    }

    @Test
    void theReservedUserSlotIsNoneOfTheSlotsTheFrameworkInstallsInto() {
        assertThat(frameworkSlots()).doesNotContain(PipelineSlots.USER_HANDLER);
    }

    @Test
    void aHandlerInTheReservedSlotIsStillInItAtTheSamePositionAfterASameNameReplaceOfAFrameworkSlot() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final ChannelHandler user = new ChannelInboundHandlerAdapter();
        final ChannelHandler firstDecoder = new ChannelInboundHandlerAdapter();
        pipeline.addLast(PipelineSlots.FRAME_DECODER, firstDecoder);
        pipeline.addLast(PipelineSlots.FRAME_ENCODER, new ChannelInboundHandlerAdapter());
        pipeline.addLast(PipelineSlots.USER_HANDLER, user);
        final int positionBefore = pipeline.names().indexOf(PipelineSlots.USER_HANDLER);
        final List<String> slotsBefore = declaredSlotOrder(pipeline);

        // A framework handler replaced under its own unchanged name, which is the one pipeline edit
        // the install scan accepts a second handler at a framework slot for. No phase change makes
        // this edit - a phase change touches no pipeline at all - and the reserved slot has to
        // survive it whoever makes it.
        final ChannelHandler secondDecoder = new ChannelInboundHandlerAdapter();
        pipeline.replace(PipelineSlots.FRAME_DECODER, PipelineSlots.FRAME_DECODER, secondDecoder);

        assertThat(pipeline.get(PipelineSlots.FRAME_DECODER))
                .as("the swap has to have happened, or this test proves nothing about surviving it")
                .isSameAs(secondDecoder);
        assertThat(pipeline.get(PipelineSlots.USER_HANDLER)).isSameAs(user);
        assertThat(pipeline.names().indexOf(PipelineSlots.USER_HANDLER)).isEqualTo(positionBefore);
        assertThat(declaredSlotOrder(pipeline)).isEqualTo(slotsBefore);
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerInTheReservedSlotIsStillInItAtTheSameRelativeOrderAfterAnEncryptionHandoverInsertsAheadOfEverything() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        final ChannelHandler user = new ChannelInboundHandlerAdapter();
        pipeline.addLast(PipelineSlots.FRAME_DECODER, new ChannelInboundHandlerAdapter());
        pipeline.addLast(PipelineSlots.FRAME_ENCODER, new ChannelInboundHandlerAdapter());
        pipeline.addLast(PipelineSlots.USER_HANDLER, user);
        final List<String> slotsBefore = declaredSlotOrder(pipeline);

        // The edit an encryption handover is made of, exactly as PipelineSlots documents it: a stage
        // arrives ahead of everything, not merely ahead of the frame decoder. Modelling it as an
        // addBefore(FRAME_DECODER, ...) would land the insertion after the reserved slot, which is
        // no longer between the head of the pipeline and the frame decoder, so the absolute position
        // of every declared slot moves - what has to survive is their order relative to each other,
        // not any one of their absolute indices.
        final ChannelHandler inserted = new ChannelInboundHandlerAdapter();
        pipeline.addFirst("encryption-stand-in", inserted);

        assertThat(pipeline.get("encryption-stand-in"))
                .as("the insertion has to have happened, or this test proves nothing about surviving it")
                .isSameAs(inserted);
        assertThat(pipeline.names().indexOf("encryption-stand-in"))
                .as("the handover documented in PipelineSlots inserts ahead of everything, so it has to "
                        + "be the new head of the pipeline or this test does not model what it claims to")
                .isZero();
        assertThat(pipeline.get(PipelineSlots.USER_HANDLER)).isSameAs(user);
        assertThat(declaredSlotOrder(pipeline)).isEqualTo(slotsBefore);
        channel.finishAndReleaseAll();
    }

    @Test
    void installingTheReservedSlotBetweenTheTwoFramingHandlersLeaksUnframedBytesOnTheWire() {
        // This is the order the class previously documented, head to tail: FRAME_DECODER, USER_HANDLER,
        // FRAME_ENCODER. Netty traverses an outbound write from tail towards head, so a write that
        // originates in USER_HANDLER never reaches FRAME_ENCODER, which sits further towards the head.
        // The bytes that reach the wire are the payload with no length prefix at all, which permanently
        // desynchronises whatever is reading the stream on the other end. This is why that order was
        // wrong and is no longer what this class publishes.
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(1024));
        channel.pipeline().addLast(PipelineSlots.USER_HANDLER, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelActive(final ChannelHandlerContext ctx) {
                final ByteBuf payload = Unpooled.buffer();
                payload.writeBytes(new byte[]{1, 2, 3});
                ctx.writeAndFlush(payload);
            }
        });
        channel.pipeline().addLast(PipelineSlots.FRAME_ENCODER, new FrameEncoder(1024));

        channel.pipeline().fireChannelActive();

        final ByteBuf written = channel.readOutbound();
        assertThat(written).as("the write has to have reached the wire for this test to prove anything")
                .isNotNull();
        assertThat(ByteBufUtil.hexDump(written))
                .as("no length prefix precedes the payload, because FRAME_ENCODER sits tail-ward of "
                        + "USER_HANDLER and an outbound write traveling tail-wards never reaches it")
                .isEqualTo("010203");
        written.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aWriteFromTheReservedSlotReachesTheWireFramed() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(1024));
        channel.pipeline().addLast(PipelineSlots.FRAME_ENCODER, new FrameEncoder(1024));
        channel.pipeline().addLast(PipelineSlots.USER_HANDLER, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelActive(final ChannelHandlerContext ctx) {
                final ByteBuf payload = Unpooled.buffer();
                payload.writeBytes(new byte[]{1, 2, 3});
                ctx.writeAndFlush(payload);
            }
        });

        channel.pipeline().fireChannelActive();

        final ByteBuf written = channel.readOutbound();
        assertThat(written)
                .as("a write from the reserved slot has to pass through the frame encoder, which sits "
                        + "downstream of it on the outbound side")
                .isNotNull();
        assertThat(ByteBufUtil.hexDump(written)).isEqualTo("03010203");
        written.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void theReservedSlotCodeIsNamedAtExactlyOneReportSite() {
        final long sites = Pattern.compile("Diagnostics\\.PIPELINE_SLOT_RESERVED\\b")
                .matcher(sourceOfPipelineSlots())
                .results()
                .count();

        assertThat(sites)
                .as("a code reported from two places is a code whose two messages drift apart")
                .isEqualTo(1L);
    }

    private static String sourceOfPipelineSlots() {
        final CodeSource codeSource = PipelineSlots.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("the class must have been loaded from a location on disk").isNotNull();
        try {
            final Path classes = Path.of(codeSource.getLocation().toURI());
            final Path file = classes.resolveSibling("../src/main/java/de/splatgames/aether/connex/"
                    + "PipelineSlots.java").normalize();
            assertThat(file).as("the class's own source must be where the module keeps it").exists();
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final URISyntaxException | IOException cause) {
            throw new AssertionError("The source of PipelineSlots has to be readable.", cause);
        }
    }

    private static List<String> declaredSlotOrder(final ChannelPipeline pipeline) {
        final List<String> declared = declaredSlots();
        final List<String> present = new ArrayList<>();
        for (final String name : pipeline.names()) {
            if (declared.contains(name)) {
                present.add(name);
            }
        }
        return present;
    }

    private static List<String> frameworkSlots() {
        final List<String> slots = new ArrayList<>(declaredSlots());
        slots.remove(PipelineSlots.USER_HANDLER);
        return slots;
    }

    private static List<String> declaredSlots() {
        final List<String> slots = new ArrayList<>();
        for (final Field field : PipelineSlots.class.getDeclaredFields()) {
            final int modifiers = field.getModifiers();
            if (field.getType() != String.class
                    || !Modifier.isPublic(modifiers)
                    || !Modifier.isStatic(modifiers)
                    || !Modifier.isFinal(modifiers)) {
                continue;
            }
            try {
                slots.add((String) field.get(null));
            } catch (final IllegalAccessException cause) {
                throw new AssertionError("A published slot name has to be readable: " + field, cause);
            }
        }
        return slots;
    }
}
