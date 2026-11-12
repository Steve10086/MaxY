package com.maxy.section.contract;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an adapter that must expose a vanilla or external signature (dense section arrays, full
 * light packets, dense masks).
 *
 * <p>The static contract scanner skips annotated files. Internal code must never call into these
 * adapters for section access.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR})
public @interface VanillaCompat {
    String value() default "";
}
