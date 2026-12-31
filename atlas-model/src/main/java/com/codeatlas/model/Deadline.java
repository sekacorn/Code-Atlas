package com.codeatlas.model;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The time at which a scan must stop. Each stage of a scan calls {@link #check} in its loops, also
 * in the inner ones, because the code of a repository can make any of them slow.
 */
public final class Deadline {

    /** For work that has no limit, such as a query of a saved scan. */
    public static final Deadline NONE = new Deadline(() -> 0, Long.MAX_VALUE);

    private final LongSupplier clock;
    private final long end;

    Deadline(LongSupplier clock, long end) {
        this.clock = clock;
        this.end = end;
    }

    /** A deadline this long after now. */
    public static Deadline after(long millis) {
        long start = System.nanoTime();
        return new Deadline(() -> System.nanoTime() - start, TimeUnit.MILLISECONDS.toNanos(millis));
    }

    /** A deadline that passes after so many checks. Tests use it to stop in the middle of a stage. */
    public static Deadline afterChecks(int checks) {
        long[] done = {0};
        return new Deadline(() -> done[0]++, checks);
    }

    /** Ends the scan when its time is over. */
    public void check(String operation) {
        if (clock.getAsLong() >= end) {
            throw new IllegalStateException("Scan duration limit exceeded while " + operation);
        }
    }

    /** The time that is left, or 0. */
    public long remainingNanos() {
        return Math.max(0, end - clock.getAsLong());
    }

    public boolean isLimited() {
        return this != NONE;
    }
}
