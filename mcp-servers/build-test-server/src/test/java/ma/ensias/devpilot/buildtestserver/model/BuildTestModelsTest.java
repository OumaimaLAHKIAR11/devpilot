package ma.ensias.devpilot.buildtestserver.model;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildTestModelsTest {

    @Test
    void createsValidRequest() {
        BuildTestRequest request = new BuildTestRequest(
                "workspace-123",
                "diff --git a/pom.xml b/pom.xml\n",
                BuildProfile.MAVEN_VERIFY
        );

        assertEquals("workspace-123", request.workspaceId());
        assertEquals(BuildProfile.MAVEN_VERIFY, request.buildProfile());
    }

    @Test
    void rejectsNullAndBlankRequiredRequestFields() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestRequest(null, "diff", BuildProfile.MAVEN_VERIFY)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestRequest(" ", "diff", BuildProfile.MAVEN_VERIFY)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestRequest("workspace-1", null, BuildProfile.MAVEN_VERIFY)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestRequest("workspace-1", " \n", BuildProfile.MAVEN_VERIFY)
        );
        assertThrows(
                NullPointerException.class,
                () -> new BuildTestRequest("workspace-1", "diff", null)
        );
    }

    @Test
    void acceptsWorkspaceIdsWithinTheSharedFormat() {
        assertTrue(
                new BuildTestRequest(
                        "A_z-09",
                        "diff",
                        BuildProfile.MAVEN_VERIFY
                ).workspaceId().matches("[a-zA-Z0-9_-]{1,64}")
        );
        assertEquals(
                64,
                new BuildTestRequest(
                        "a".repeat(64),
                        "diff",
                        BuildProfile.MAVEN_VERIFY
                ).workspaceId().length()
        );
    }

    @Test
    void rejectsInvalidWorkspaceIds() {
        for (String invalidId : List.of(
                "../workspace",
                "workspace/name",
                "workspace name",
                "a".repeat(65)
        )) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new BuildTestRequest(
                            invalidId,
                            "diff",
                            BuildProfile.MAVEN_VERIFY
                    )
            );
        }
    }

    @Test
    void rejectsOversizedDiffByUtf8ByteLength() {
        String oversizedDiff = "é".repeat(
                BuildTestRequest.MAX_UNIFIED_DIFF_BYTES / 2 + 1
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestRequest(
                        "workspace-1",
                        oversizedDiff,
                        BuildProfile.MAVEN_VERIFY
                )
        );
    }

    @Test
    void acceptsDiffAtTheMaximumUtf8ByteLength() {
        String maximumDiff = "x".repeat(
                BuildTestRequest.MAX_UNIFIED_DIFF_BYTES
        );

        assertEquals(
                BuildTestRequest.MAX_UNIFIED_DIFF_BYTES,
                new BuildTestRequest(
                        "workspace-1",
                        maximumDiff,
                        BuildProfile.MAVEN_VERIFY
                ).unifiedDiff().getBytes(StandardCharsets.UTF_8).length
        );
    }

    @Test
    void createsValidCommandResultAndKeepsStreamsSeparate() {
        CommandResult command = commandResult();

        assertEquals(17, command.exitCode());
        assertEquals("stdout output", command.stdout());
        assertEquals("stderr output", command.stderr());
        assertTrue(command.stdoutTruncated());
    }

    @Test
    void rejectsInvalidCommandResultFields() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandResult(
                        null, 0, 0, "", "", false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandResult(
                        " ", 0, 0, "", "", false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandResult(
                        "maven-verify", 0, -1, "", "", false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandResult(
                        "maven-verify", 0, 0, null, "", false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandResult(
                        "maven-verify", 0, 0, "", null, false, false
                )
        );
    }

    @Test
    void createsValidBuildTestResultWithImmutableCommands() {
        List<CommandResult> commands = new ArrayList<>(List.of(commandResult()));
        BuildTestResult result = new BuildTestResult(
                "run-123",
                BuildTestStatus.PASSED,
                true,
                commands,
                1250,
                null,
                null
        );

        commands.clear();

        assertEquals(1, result.commands().size());
        assertThrows(
                UnsupportedOperationException.class,
                () -> result.commands().clear()
        );
    }

    @Test
    void rejectsInvalidBuildTestResultFields() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestResult(
                        null, BuildTestStatus.PASSED, false, List.of(), 0, null, null
                )
        );
        assertThrows(
                NullPointerException.class,
                () -> new BuildTestResult(
                        "run-123", null, false, List.of(), 0, null, null
                )
        );
        assertThrows(
                NullPointerException.class,
                () -> new BuildTestResult(
                        "run-123", BuildTestStatus.PASSED, false, null, 0, null, null
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestResult(
                        "run-123",
                        BuildTestStatus.PASSED,
                        false,
                        List.of(),
                        -1,
                        null,
                        null
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildTestResult(
                        "run-123",
                        BuildTestStatus.PASSED,
                        false,
                        Arrays.asList(commandResult(), null),
                        0,
                        null,
                        null
                )
        );
    }

    @Test
    void exposesOnlyTheInitialPredefinedBuildProfile() {
        assertEquals(List.of(BuildProfile.MAVEN_VERIFY), List.of(BuildProfile.values()));
    }

    @Test
    void exposesAllSupportedStatuses() {
        assertEquals(
                List.of(
                        BuildTestStatus.PASSED,
                        BuildTestStatus.FAILED,
                        BuildTestStatus.TIMED_OUT,
                        BuildTestStatus.REJECTED,
                        BuildTestStatus.ERROR
                ),
                List.of(BuildTestStatus.values())
        );
    }

    private CommandResult commandResult() {
        return new CommandResult(
                "maven-verify",
                17,
                1200,
                "stdout output",
                "stderr output",
                true,
                false
        );
    }
}
