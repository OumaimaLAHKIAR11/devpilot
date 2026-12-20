package ma.ensias.devpilot.gitserver.snapshot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotRequestTest {

    @Test
    void acceptsWorkspaceIdAndFullCommitSha() {
        SnapshotRequest request = new SnapshotRequest(
                "workspace_123",
                "a".repeat(40)
        );

        assertEquals("workspace_123", request.workspaceId());
        assertEquals("a".repeat(40), request.commitSha());
    }

    @Test
    void rejectsMissingBlankAndMalformedRequiredValues() {
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotRequest(null, "a".repeat(40))
        );
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotRequest(" ", "a".repeat(40))
        );
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotRequest("valid_id", null)
        );
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotRequest("valid_id", "abc")
        );
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotRequest("../outside", "a".repeat(40))
        );
    }
}
