package ma.ensias.devpilot.knowledge.internal.rag;

public class PromptBudgetExceededException extends RuntimeException {

    public PromptBudgetExceededException() {
        super("Grounded prompt exceeds the configured character budget");
    }
}
