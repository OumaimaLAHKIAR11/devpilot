package ma.ensias.devpilot.agent.repair;

import java.util.List;

public class PatchResult {

    private String unifiedDiff;
    private List<String> modifiedFiles;
    private String justification;
    private List<String> risks;

    public PatchResult() {
    }

    public PatchResult(
            String unifiedDiff,
            List<String> modifiedFiles,
            String justification,
            List<String> risks) {

        this.unifiedDiff = unifiedDiff;
        this.modifiedFiles = modifiedFiles == null ? null : List.copyOf(modifiedFiles);
        this.justification = justification;
        this.risks = risks == null ? null : List.copyOf(risks);
    }

    public String getUnifiedDiff() {
        return unifiedDiff;
    }

    public List<String> getModifiedFiles() {
        return modifiedFiles;
    }

    public String getJustification() {
        return justification;
    }

    public List<String> getRisks() {
        return risks;
    }

    public void setUnifiedDiff(String unifiedDiff) {
        this.unifiedDiff = unifiedDiff;
    }

    public void setModifiedFiles(List<String> modifiedFiles) {
        this.modifiedFiles = modifiedFiles == null ? null : List.copyOf(modifiedFiles);
    }

    public void setJustification(String justification) {
        this.justification = justification;
    }

    public void setRisks(List<String> risks) {
        this.risks = risks == null ? null : List.copyOf(risks);
    }
}
