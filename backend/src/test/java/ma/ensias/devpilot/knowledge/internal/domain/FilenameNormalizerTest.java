package ma.ensias.devpilot.knowledge.internal.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FilenameNormalizerTest {

    @Test
    void shouldNormalizeWindowsPath() {
        String result = FilenameNormalizer.normalize(
                " Docs\\Java\\Guide.MD "
        );

        assertEquals("guide.md", result);
    }

    @Test
    void shouldNormalizeUnixPath() {
        String result = FilenameNormalizer.normalize(
                "docs/java/guide.md"
        );

        assertEquals("guide.md", result);
    }

    @Test
    void shouldConvertFilenameToLowercase() {
        String result = FilenameNormalizer.normalize(
                "SPRING-BOOT-GUIDE.PDF"
        );

        assertEquals("spring-boot-guide.pdf", result);
    }

    @Test
    void shouldTrimSurroundingSpaces() {
        String result = FilenameNormalizer.normalize(
                "   README.TXT   "
        );

        assertEquals("readme.txt", result);
    }

    @Test
    void shouldNormalizeUnicodeToNfc() {
        String decomposed = "cafe\u0301.txt";

        String result = FilenameNormalizer.normalize(decomposed);

        assertEquals("caf\u00e9.txt", result);
    }

    @Test
    void shouldRejectNullFilename() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize(null)
        );
    }

    @Test
    void shouldRejectEmptyFilename() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize("   ")
        );
    }

    @Test
    void shouldRejectPathWithoutFilename() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize("docs\\")
        );
    }

    @Test
    void shouldRejectDotFilename() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize("..")
        );
    }

    @Test
    void shouldRejectInvalidCharacters() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize("guide?.pdf")
        );
    }

    @Test
    void shouldRejectFilenameLongerThan255Characters() {
        String filename = "a".repeat(256) + ".pdf";

        assertThrows(
                IllegalArgumentException.class,
                () -> FilenameNormalizer.normalize(filename)
        );
    }
}