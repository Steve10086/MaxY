package com.maxy.section.contract;

import com.maxy.section.SectionPosKey;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SectionContractViolationExceptionTest {
    @Test
    void fullColumnFailureIsExplicit() {
        SectionContractViolationException exception = assertThrows(
                SectionContractViolationException.class,
                () -> {
                    throw SectionContractViolationException.fullColumnAccess("test.fullColumn");
                });
        assertTrue(exception.getMessage().contains("test.fullColumn"));
        assertTrue(exception.getMessage().contains("full-column"));
    }

    @Test
    void unloadedFailureNamesPosition() {
        long pos = SectionPosKey.asLong(-1, 64, 2);
        SectionContractViolationException exception =
                SectionContractViolationException.unloadedSection("test.unloaded", pos);
        assertTrue(exception.getMessage().contains("test.unloaded"));
        assertTrue(exception.getMessage().contains("(-1, 64, 2)"));
    }
}
