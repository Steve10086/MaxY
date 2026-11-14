package com.maxy.section.contract;

import com.maxy.section.SectionPosKey;

/**
 * Thrown when production code attempts a column-wide section access that the H contract forbids.
 *
 * <p>There is no column fallback: a gap that would require reading every section of a column must
 * fail loudly instead of materializing or scanning the whole column.</p>
 */
public final class SectionContractViolationException extends RuntimeException {
    public SectionContractViolationException(String message) {
        super(message);
    }

    public static SectionContractViolationException unloadedSection(String operation, long sectionPos) {
        return new SectionContractViolationException(
                operation + " attempted to access unloaded section "
                        + format(sectionPos)
                        + "; only loaded sections may be iterated");
    }

    public static SectionContractViolationException fullColumnAccess(String operation) {
        return fullColumnAccess(operation, "unknown");
    }

    public static SectionContractViolationException fullColumnAccess(String operation, String caller) {
        return new SectionContractViolationException(
                operation + " attempted full-column section access from " + caller
                        + "; column-wide section access is forbidden");
    }

    private static String format(long sectionPos) {
        return "(" + SectionPosKey.x(sectionPos) + ", "
                + SectionPosKey.y(sectionPos) + ", "
                + SectionPosKey.z(sectionPos) + ")";
    }
}
