package com.codeatlas.parser.api;

/** A file needs more than Code Atlas accepts for one file. The message is the reason that the user sees. */
public final class FileLimitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FileLimitException(String message) {
        super(message, null, false, false);
    }
}
