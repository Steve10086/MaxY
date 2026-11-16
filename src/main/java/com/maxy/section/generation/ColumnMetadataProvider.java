package com.maxy.section.generation;

/**
 * Read-only lookup for column metadata. Implementations must return persisted or already-created
 * metadata only; they must not create it from a section stage.
 */
@FunctionalInterface
public interface ColumnMetadataProvider {
    ColumnMetadata get(long columnKey);
}
