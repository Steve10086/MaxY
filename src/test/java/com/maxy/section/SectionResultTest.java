package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class SectionResultTest {
    @Test
    void successCarriesValueAndShortCircuitsFailurePaths() {
        SectionResult<String> result = SectionResult.of("value");

        assertTrue(result.isSuccess());
        assertEquals("value", result.orElse("fallback"));
        assertNull(result.getError());
        assertEquals("value", result.orElseThrow(IllegalStateException::new));
    }

    @Test
    void successIfSuccessRunsAction() {
        AtomicBoolean called = new AtomicBoolean();
        SectionResult<String> result = SectionResult.of("value");

        assertSame(result, result.ifSuccess(value -> {
            called.set(true);
            assertEquals("value", value);
        }));
        assertTrue(called.get());
    }

    @Test
    void successMapTransformsValue() {
        SectionResult<String> result = SectionResult.of("value");

        SectionResult<Integer> mapped = result.map(String::length);

        assertTrue(mapped.isSuccess());
        assertEquals(5, mapped.orElse(-1));
        assertInstanceOf(SectionResult.Success.class, mapped);
    }

    @Test
    void errorExposesMessageAndFallback() {
        SectionResult<String> result = SectionResult.error("boom");

        assertFalse(result.isSuccess());
        assertEquals("fallback", result.orElse("fallback"));
        assertEquals("boom", result.getError());
    }

    @Test
    void errorIfSuccessDoesNothing() {
        AtomicBoolean called = new AtomicBoolean();
        SectionResult<String> result = SectionResult.error("boom");

        assertSame(result, result.ifSuccess(value -> called.set(true)));
        assertFalse(called.get());
    }

    @Test
    void errorMapStaysFailedAndDoesNotInvokeMapper() {
        AtomicBoolean mapped = new AtomicBoolean();
        SectionResult<String> result = SectionResult.error("boom");

        SectionResult<Integer> mappedResult = result.map(value -> {
            mapped.set(true);
            return value.length();
        });

        assertFalse(mapped.get());
        assertFalse(mappedResult.isSuccess());
        assertEquals("boom", mappedResult.getError());
        assertInstanceOf(SectionResult.Fail.class, mappedResult);
    }

    @Test
    void errorOrElseThrowThrowsSuppliedException() {
        SectionResult<String> result = SectionResult.error("boom");

        IllegalArgumentException thrown = assertThrows(
                IllegalArgumentException.class,
                () -> result.orElseThrow(() -> new IllegalArgumentException("boom")));

        assertEquals("boom", thrown.getMessage());
    }

    @Test
    void errorSupplierIsLazy() {
        AtomicInteger calls = new AtomicInteger();
        SectionResult<String> result = SectionResult.error(() -> {
            calls.incrementAndGet();
            return "lazy";
        });

        assertEquals(0, calls.get());
        assertEquals("lazy", result.getError());
        assertEquals(1, calls.get());
    }
}
