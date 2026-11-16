package com.maxy.section.generation;

/**
 * Raised when a section stage or column reader needs 2D column metadata that was not initialized
 * and persisted by the column lifecycle. Section generation must not create it on demand.
 */
public final class ColumnMetadataUnavailableException extends IllegalStateException {
    private final long columnKey;

    public ColumnMetadataUnavailableException(long columnKey, String detail) {
        super("Column metadata for column " + columnKey + " is unavailable: " + detail);
        this.columnKey = columnKey;
    }

    public long columnKey() {
        return this.columnKey;
    }
}
