package ma.ensias.devpilot.agent.repair;

import ma.ensias.devpilot.agent.core.AgentException;

public class PatchFile {

    private final String relativePath;
    private final String content;

    public PatchFile(String relativePath, String content) {
        this.relativePath = validateRelativePath(relativePath);
        this.content = content;
        if (content == null) {
            throw new AgentException(
                    "Source file content cannot be null: " + this.relativePath
            );
        }
    }

    public String getRelativePath() {
        return relativePath;
    }

    public String getContent() {
        return content;
    }

    static String validateRelativePath(String path) {
        if (path == null || path.isBlank()) {
            throw new AgentException("File path cannot be blank");
        }
        if (path.startsWith("/")
                || path.startsWith("\\")
                || path.contains("\\")
                || path.contains(":")
                || path.contains("\0")) {
            throw new AgentException("File path must be a relative POSIX path: " + path);
        }

        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new AgentException("File path is not normalized: " + path);
            }
            if (segment.chars().anyMatch(Character::isISOControl)) {
                throw new AgentException("File path contains an invalid character");
            }
        }
        return path;
    }
}
