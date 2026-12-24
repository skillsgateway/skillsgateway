package dev.skillsgateway.server.policy;

/**
 * A rule that failed to produce a verdict at evaluation time (GW_APPROVAL_0007): a runtime error inside the
 * expression, an exceeded evaluation bound, or facts that could not be built. The gate treats
 * every carrier of this exception as a denial — a rule that cannot say {@code false} has not said
 * it.
 */
public class PolicyEvaluationException extends RuntimeException {

    public PolicyEvaluationException(String message) {
        super(printable(message));
    }

    public PolicyEvaluationException(String message, Throwable cause) {
        super(printable(message), cause);
    }

    /** Messages quote upstream paths and YAML, and reach the plain-text log. */
    private static String printable(String message) {
        return message == null ? null : message.replaceAll("\\p{Cntrl}", " ");
    }
}
