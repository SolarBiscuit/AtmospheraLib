package com.solarbiscuit.atmosphera.lib.util;

/**
 * 0.18.0 (CORE-010): what to do when an edited file could not be read. A file polled while an editor writes it is often half
 * there: it is tried again at the next polls, and given up (until its next edit) only after {@value #TRIES} failures of
 * the same version. One thread.
 */
public final class ReadRetry {
    static final int TRIES = 5;
    private long stamp = Long.MIN_VALUE;
    private int failures;

    /** Notes a failed read of the file's version {@code stamp} (its modification time). */
    public void failed(long stamp) {
        if (stamp != this.stamp) {
            this.stamp = stamp;
            failures = 0;
        }
        failures++;
    }

    /** True for the first failure of a version: the one to log. */
    public boolean first() {
        return failures == 1;
    }

    /** True once this version has failed too often to be tried again. */
    public boolean givenUp() {
        return failures >= TRIES;
    }
}
