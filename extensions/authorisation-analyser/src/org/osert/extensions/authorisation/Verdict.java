package org.osert.extensions.authorisation;

import java.util.Arrays;

/** How an account's response compares with the master's. */
enum Verdict {
    /** The master's own response, which the others are compared with. */
    BASELINE("Baseline"),
    /** The same status and the same body: the account received what the master did. */
    SAME("Same"),
    /** The same status and another body: the account was not refused, and what it was given is to be looked at. */
    SIMILAR("Similar"),
    /** Another status than the master's. */
    DIFFERENT("Different"),
    /** Nothing to compare: the request could not be sent, or the master's failed. */
    NONE("N/A"),
    /** Still being sent. */
    PENDING("...");

    final String label;

    Verdict(String label) {
        this.label = label;
    }

    /**
     * Compare an account's response with the master's. The status decides first: an account that is given the same
     * status as the master was not refused, so it is never called Different, whatever its body; it is Same when the
     * body is the master's byte for byte, and Similar, to be looked at, when it is not.
     */
    static Verdict compare(int masterStatus, byte[] masterBody, int status, byte[] body) {
        if (masterStatus <= 0 || status <= 0) return NONE;
        if (status != masterStatus) return DIFFERENT;
        return Arrays.equals(masterBody, body) ? SAME : SIMILAR;
    }
}
