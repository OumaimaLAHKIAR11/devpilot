package ma.ensias.devpilot.knowledge.internal.domain;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ContentHasher {

    private ContentHasher() {
        // Utility class
    }

    public static String sha256(byte[] bytes) {

        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException(
                    "File content is required"
            );
        }

        try {
            MessageDigest digest =
                    MessageDigest.getInstance("SHA-256");

            byte[] hash = digest.digest(bytes);

            return HexFormat.of().formatHex(hash);

        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    exception
            );
        }
    }
}