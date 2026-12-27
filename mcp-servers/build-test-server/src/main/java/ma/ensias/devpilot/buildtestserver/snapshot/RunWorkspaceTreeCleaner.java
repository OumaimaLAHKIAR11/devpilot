package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.Path;

@FunctionalInterface
interface RunWorkspaceTreeCleaner {

    RunWorkspaceTreeCleaner DEFAULT = RunWorkspace::deleteTreeWithoutFollowingLinks;

    void delete(Path root) throws IOException;
}
