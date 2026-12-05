package ma.ensias.devpilot.knowledge.internal.retrieval;

public class ContextBudgetExceededException extends RuntimeException {

    public ContextBudgetExceededException() {
        super("Retrieved passages exceed the configured context budget");
    }
}
