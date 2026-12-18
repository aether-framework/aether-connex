package de.splatgames.aether.connex.core.internal.jfr;

import jdk.jfr.Recording;
import org.jetbrains.annotations.NotNull;

import java.time.Duration;

// The one place every allocation-cost test in this module opens its jdk.ThreadAllocationStatistics
// recording through - public because the two cost tests that measure PacketDispatcher and
// FrameDecoder sit in core.internal rather than core.internal.jfr. An unconfigured Recording enables
// every event whose class carries no @Enabled(false), which now includes PhaseChangedEvent and
// PacketRejectedEvent - so a cost test that opens its own Recording and forgets to disable the two
// custom events is not measuring what it says it is measuring, it is measuring that plus whatever
// those two events cost. The reason for one shared limits layer instead of one per codec
// applies here word for word: three cost tests disabling the two events and a fourth that forgot is
// exactly the failure a shared helper prevents.
public final class CostRecordingSupport {

    private CostRecordingSupport() {
    }

    public static @NotNull Recording newAllocationCounter() {
        final Recording recording = new Recording();
        recording.enable("jdk.ThreadAllocationStatistics").withPeriod(Duration.ofMillis(10));
        recording.disable(PhaseChangedEvent.class);
        recording.disable(PacketRejectedEvent.class);
        return recording;
    }
}
