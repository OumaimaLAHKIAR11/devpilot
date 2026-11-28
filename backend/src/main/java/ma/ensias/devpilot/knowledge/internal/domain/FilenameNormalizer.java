package ma.ensias.devpilot.knowledge.internal.domain;

import java.text.Normalizer;
import java.util.Locale;

public final class FilenameNormalizer {

    private FilenameNormalizer() {
        // Utility class
    }

    public static String normalize(String filename) {

        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException(
                    "Filename is required"
            );
        }

        // 1. Unicode normalization
        String normalized = Normalizer.normalize(
                filename,
                Normalizer.Form.NFC
        );

        // 2. Remove unnecessary surrounding spaces
        normalized = normalized.trim();

        // 3. Normalize Windows separators
        normalized = normalized.replace('\\', '/');

        // 4. Extract basename
        int lastSeparator = normalized.lastIndexOf('/');

        if (lastSeparator >= 0) {
            normalized = normalized.substring(lastSeparator + 1);
        }

        // 5. Normalize case independently of the system locale
        normalized = normalized.toLowerCase(Locale.ROOT);

        // 6. Validate the final filename
        validate(normalized);

        return normalized;
    }

    private static void validate(String filename) {

        if (filename.isBlank()) {
            throw new IllegalArgumentException(
                    "Filename must not be empty"
            );
        }

        if (filename.equals(".") || filename.equals("..")) {
            throw new IllegalArgumentException(
                    "Invalid filename"
            );
        }

        if (filename.length() > 255) {
            throw new IllegalArgumentException(
                    "Filename exceeds maximum length of 255"
            );
        }

        if (filename.matches(".*[<>:\"|?*\\p{Cntrl}].*")) {
            throw new IllegalArgumentException(
                    "Filename contains invalid characters"
            );
        }
    }
}