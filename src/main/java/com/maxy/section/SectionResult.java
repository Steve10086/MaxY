package com.maxy.section;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Result of a section operation, mirroring the semantics of
 * {@code net.minecraft.server.level.ChunkResult}.
 */
public sealed interface SectionResult<T> permits SectionResult.Success, SectionResult.Fail {
    static <T> SectionResult<T> of(T value) {
        return new Success<>(value);
    }

    static <T> SectionResult<T> error(String error) {
        return error(() -> error);
    }

    static <T> SectionResult<T> error(Supplier<String> errorSupplier) {
        return new Fail<>(errorSupplier);
    }

    boolean isSuccess();

    T orElse(T value);

    String getError();

    SectionResult<T> ifSuccess(Consumer<T> action);

    <R> SectionResult<R> map(Function<T, R> mappingFunction);

    <E extends Throwable> T orElseThrow(Supplier<E> exceptionSupplier) throws E;

    record Success<T>(T value) implements SectionResult<T> {
        @Override
        public boolean isSuccess() {
            return true;
        }

        @Override
        public T orElse(T fallback) {
            return this.value;
        }

        @Override
        public String getError() {
            return null;
        }

        @Override
        public SectionResult<T> ifSuccess(Consumer<T> action) {
            action.accept(this.value);
            return this;
        }

        @Override
        public <R> SectionResult<R> map(Function<T, R> mappingFunction) {
            return new Success<>(mappingFunction.apply(this.value));
        }

        @Override
        public <E extends Throwable> T orElseThrow(Supplier<E> exceptionSupplier) throws E {
            return this.value;
        }
    }

    record Fail<T>(Supplier<String> error) implements SectionResult<T> {
        @Override
        public boolean isSuccess() {
            return false;
        }

        @Override
        public T orElse(T fallback) {
            return fallback;
        }

        @Override
        public String getError() {
            return this.error.get();
        }

        @Override
        public SectionResult<T> ifSuccess(Consumer<T> action) {
            return this;
        }

        @Override
        public <R> SectionResult<R> map(Function<T, R> mappingFunction) {
            return new Fail<>(this.error);
        }

        @Override
        public <E extends Throwable> T orElseThrow(Supplier<E> exceptionSupplier) throws E {
            throw exceptionSupplier.get();
        }
    }
}
