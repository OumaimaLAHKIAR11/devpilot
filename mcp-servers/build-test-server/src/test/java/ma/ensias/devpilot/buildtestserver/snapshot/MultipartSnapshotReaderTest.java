package ma.ensias.devpilot.buildtestserver.snapshot;

import org.apache.james.mime4j.stream.MimeConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultipartSnapshotReaderTest {

    @Test
    void buildsStrictMimeConfigWithBoundedHeadersPartsDepthAndContent() {
        long maximumMultipartBytes = 536_870_912L;

        MimeConfig config = MultipartSnapshotReader.createMimeConfig(
                maximumMultipartBytes
        );

        assertTrue(config.isStrictParsing());
        assertEquals(16_384, config.getMaxHeaderLen());
        assertEquals(32, config.getMaxHeaderCount());
        assertEquals(8_192, config.getMaxLineLen());
        assertEquals(96, config.getMaxTotalHeaderCount());
        assertEquals(49_152L, config.getMaxTotalHeaderLen());
        assertEquals(2, config.getMaxPartCount());
        assertEquals(2, config.getMaxNestingDepth());
        assertEquals(maximumMultipartBytes, config.getMaxContentLen());
    }
}
