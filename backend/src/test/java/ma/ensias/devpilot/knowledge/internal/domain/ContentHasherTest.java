package ma.ensias.devpilot.knowledge.internal.domain;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ContentHasherTest {

    @Test
    void shouldGenerateDeterministicHash() {
        byte[] content = "DevPilot".getBytes(StandardCharsets.UTF_8);

        String firstHash = ContentHasher.sha256(content);
        String secondHash = ContentHasher.sha256(content);

        assertEquals(firstHash, secondHash);
    }

    @Test
    void shouldGenerateDifferentHashesForDifferentContents() {
        byte[] firstContent =
                "DevPilot".getBytes(StandardCharsets.UTF_8);

        byte[] secondContent =
                "DevPilot Platform".getBytes(StandardCharsets.UTF_8);

        assertNotEquals(
                ContentHasher.sha256(firstContent),
                ContentHasher.sha256(secondContent)
        );
    }

    @Test
    void shouldGenerate64CharacterHash() {
        byte[] content = "Hello".getBytes(StandardCharsets.UTF_8);

        String hash = ContentHasher.sha256(content);

        assertEquals(64, hash.length());
    }

    @Test
    void shouldGenerateLowercaseHexadecimalHash() {
        byte[] content = "Hello".getBytes(StandardCharsets.UTF_8);

        String hash = ContentHasher.sha256(content);

        assertTrue(hash.matches("[a-f0-9]{64}"));
    }

    @Test
    void shouldRejectNullContent() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ContentHasher.sha256(null)
        );
    }

    @Test
    void shouldRejectEmptyContent() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ContentHasher.sha256(new byte[0])
        );
    }
}