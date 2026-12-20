package ma.ensias.devpilot.gitserver.workspace;

import ma.ensias.devpilot.gitserver.snapshot.SnapshotErrorCode;
import ma.ensias.devpilot.gitserver.snapshot.SnapshotExportException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Pattern;

@Component
public class ExistingWorkspaceResolver {

    private static final Pattern VALID_ID =
            Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    private final Path configuredWorkspaceRoot;

    public ExistingWorkspaceResolver(
            @Value("${devpilot.execution.workspace-dir:./workspace}")
            String workspaceDirectory
    ) {
        this.configuredWorkspaceRoot = Path.of(workspaceDirectory)
                .toAbsolutePath()
                .normalize();
    }

    public Path resolveRepository(String workspaceId) {
        if (workspaceId == null || !VALID_ID.matcher(workspaceId).matches()) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.INVALID_REQUEST
            );
        }

        try {
            Path root = configuredWorkspaceRoot.toRealPath();
            Path workspace = root.resolve(workspaceId);
            requireDirectoryWithoutFollowingLinks(
                    workspace,
                    SnapshotErrorCode.WORKSPACE_NOT_FOUND
            );

            Path repository = workspace.resolve("repository");
            requireDirectoryWithoutFollowingLinks(
                    repository,
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND
            );

            Path realWorkspace = workspace.toRealPath();
            Path realRepository = repository.toRealPath();

            if (!realWorkspace.startsWith(root)
                    || !realRepository.startsWith(realWorkspace)
                    || realRepository.equals(realWorkspace)) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.REPOSITORY_NOT_FOUND
                );
            }

            Path gitMetadata = realRepository.resolve(".git");
            if (Files.isSymbolicLink(gitMetadata)
                    || !Files.isDirectory(gitMetadata, LinkOption.NOFOLLOW_LINKS)) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.REPOSITORY_NOT_FOUND
                );
            }

            Path objects = gitMetadata.resolve("objects");
            Path objectInfo = objects.resolve("info");
            Path objectPack = objects.resolve("pack");
            requireDirectoryWithoutFollowingLinks(
                    objects,
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND
            );
            requireOptionalDirectoryWithoutFollowingLinks(
                    objectInfo,
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND
            );
            requireOptionalDirectoryWithoutFollowingLinks(
                    objectPack,
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND
            );

            Path alternates = gitMetadata.resolve("objects")
                    .resolve("info")
                    .resolve("alternates");
            if (Files.exists(alternates, LinkOption.NOFOLLOW_LINKS)) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.REPOSITORY_NOT_FOUND
                );
            }

            Path commonDirectory = gitMetadata.resolve("commondir");
            if (Files.exists(commonDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.REPOSITORY_NOT_FOUND
                );
            }

            return realRepository;
        } catch (IOException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND,
                    e
            );
        }
    }

    private static void requireDirectoryWithoutFollowingLinks(
            Path path,
            SnapshotErrorCode errorCode
    ) {
        if (Files.isSymbolicLink(path)
                || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotExportException(errorCode);
        }
    }

    private static void requireOptionalDirectoryWithoutFollowingLinks(
            Path path,
            SnapshotErrorCode errorCode
    ) {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && (Files.isSymbolicLink(path)
                || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))) {
            throw new SnapshotExportException(errorCode);
        }
    }
}
