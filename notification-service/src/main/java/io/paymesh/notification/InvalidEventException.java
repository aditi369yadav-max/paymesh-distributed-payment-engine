package io.paymesh.notification;

/** The message itself is bad, so retrying cannot help. */
class InvalidEventException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    InvalidEventException(String message) {
        super(message);
    }
}
