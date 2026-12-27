package de.splatgames.aether.connex.examples.docs.tutorial.part4;

// @start region="tutorial-4-report-codec-test"
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

class ReportCodecTest {

    @Test
    void whatIsWrittenIsReadBack() {
        CodecProperties.checkAll(ReportCodec.codec(), random -> {
            List<Integer> temperatures = new ArrayList<>();
            int count = random.nextInt(Report.MAX_READINGS + 1);
            for (int i = 0; i < count; i++) {
                temperatures.add(random.nextInt(-500, 501));
            }
            return new Report(random.nextInt(1000), temperatures);
        });
    }
}
// @end
