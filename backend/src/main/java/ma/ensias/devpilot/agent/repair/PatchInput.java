package ma.ensias.devpilot.agent.repair;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import ma.ensias.devpilot.agent.core.AgentException;
import ma.ensias.devpilot.agent.diagnosis.DiagnosisResult;

public class PatchInput {

    private final DiagnosisResult diagnosis;
    private final List<PatchFile> files;
    private final Set<String> allowedFilePaths;

    public PatchInput(
            DiagnosisResult diagnosis,
            List<PatchFile> files,
            Set<String> allowedFilePaths) {

        this.diagnosis = diagnosis;
        this.files = files == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(files));
        this.allowedFilePaths = allowedFilePaths == null
                ? null
                : Collections.unmodifiableSet(new HashSet<>(allowedFilePaths));
        validate();
    }

    public DiagnosisResult getDiagnosis() {
        return diagnosis;
    }

    public List<PatchFile> getFiles() {
        return files;
    }

    public Set<String> getAllowedFilePaths() {
        return allowedFilePaths;
    }

    public void validate() {
        if (diagnosis == null) {
            throw new AgentException("Patch diagnosis cannot be null");
        }
        if (files == null || files.isEmpty()) {
            throw new AgentException("Patch source files cannot be empty");
        }

        Set<String> suppliedPaths = new HashSet<>();
        for (PatchFile file : files) {
            if (file == null) {
                throw new AgentException("Patch source files cannot contain null");
            }
            String path = PatchFile.validateRelativePath(file.getRelativePath());
            if (!suppliedPaths.add(path)) {
                throw new AgentException("Duplicate source file path: " + path);
            }
            if (file.getContent() == null) {
                throw new AgentException("Source file content cannot be null: " + path);
            }
        }

        if (allowedFilePaths == null || allowedFilePaths.isEmpty()) {
            throw new AgentException("Allowed patch file paths cannot be empty");
        }

        Set<String> checkedAllowedPaths = new HashSet<>();
        for (String path : allowedFilePaths) {
            String validPath = PatchFile.validateRelativePath(path);
            if (!checkedAllowedPaths.add(validPath)) {
                throw new AgentException("Duplicate allowed file path: " + validPath);
            }
            if (!suppliedPaths.contains(validPath)) {
                throw new AgentException(
                        "Allowed path was not supplied as source context: " + validPath
                );
            }
        }
    }
}
