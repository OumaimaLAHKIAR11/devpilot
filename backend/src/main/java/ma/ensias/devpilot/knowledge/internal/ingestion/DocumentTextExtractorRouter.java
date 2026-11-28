package ma.ensias.devpilot.knowledge.internal.ingestion;

import java.util.Locale;
import java.util.Objects;

public final class DocumentTextExtractorRouter
        implements DocumentTextExtractor {

    private final DocumentTextExtractor plainTextExtractor;
    private final DocumentTextExtractor pdfExtractor;

    public DocumentTextExtractorRouter(
            DocumentTextExtractor plainTextExtractor,
            DocumentTextExtractor pdfExtractor
    ) {
        this.plainTextExtractor =
                Objects.requireNonNull(plainTextExtractor);
        this.pdfExtractor = Objects.requireNonNull(pdfExtractor);
    }

    @Override
    public ExtractedContent extract(String filename, byte[] content) {
        if (filename == null || filename.isBlank()) {
            throw new ContentExtractionException(
                    "Filename is required");
        }

        String normalized = filename.trim().toLowerCase(Locale.ROOT);

        if (normalized.endsWith(".pdf")) {
            return pdfExtractor.extract(filename, content);
        }

        if (normalized.endsWith(".txt")
                || normalized.endsWith(".md")
                || normalized.endsWith(".markdown")) {
            return plainTextExtractor.extract(filename, content);
        }

        throw new ContentExtractionException(
                "Unsupported document format");
    }
}