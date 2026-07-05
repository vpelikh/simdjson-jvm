package org.simdjson;

import java.util.Objects;

/**
 * Exception thrown when an exception-supporting simdjson method is called on a
 * failed result.
 *
 * <p>Port of the C++ {@code simdjson::simdjson_error} exception: it carries the
 * {@link ErrorCode} and its {@link #getMessage()} is the error message.
 */
public final class SimdjsonError extends RuntimeException {

    private final ErrorCode error;

    /**
     * Create an exception from a simdjson error code.
     *
     * @param error the error code
     */
    public SimdjsonError(ErrorCode error) {
        super(error.errorMessage());
        this.error = Objects.requireNonNull(error, "error");
    }

    /**
     * The error code that was used.
     */
    public ErrorCode error() {
        return error;
    }
}
