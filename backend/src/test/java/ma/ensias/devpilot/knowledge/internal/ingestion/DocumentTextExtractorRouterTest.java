package ma.ensias.devpilot.knowledge.internal.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

class DocumentTextExtractorRouterTest {

    @Test
    void shouldRoutePdfToPdfExtractor() {
        DocumentTextExtractor plain = mock(DocumentTextExtractor.class);
        DocumentTextExtractor pdf = mock(DocumentTextExtractor.class);

        DocumentTextExtractorRouter router =
                new DocumentTextExtractorRouter(plain, pdf);

        byte[] content = "pdf".getBytes();

        when(pdf.extract("manual.pdf", content))
                .thenReturn(new ExtractedContent("PDF text", "pdf"));

        assertEquals(
                "PDF text",
                router.extract("manual.pdf", content).text()
        );

        verify(pdf).extract("manual.pdf", content);
        verifyNoInteractions(plain);
    }

    @Test
    void shouldRouteMarkdownToPlainTextExtractor() {
        DocumentTextExtractor plain = mock(DocumentTextExtractor.class);
        DocumentTextExtractor pdf = mock(DocumentTextExtractor.class);

        DocumentTextExtractorRouter router =
                new DocumentTextExtractorRouter(plain, pdf);

        byte[] content = "# Guide".getBytes();

        when(plain.extract("guide.md", content))
                .thenReturn(new ExtractedContent("# Guide", "md"));

        assertEquals(
                "# Guide",
                router.extract("guide.md", content).text()
        );

        verify(plain).extract("guide.md", content);
        verifyNoInteractions(pdf);
    }

    @Test
    void shouldRejectUnsupportedExtension() {
        DocumentTextExtractorRouter router =
                new DocumentTextExtractorRouter(
                        mock(DocumentTextExtractor.class),
                        mock(DocumentTextExtractor.class)
                );

        assertThrows(
                ContentExtractionException.class,
                () -> router.extract("archive.zip", new byte[]{1})
        );
    }
}