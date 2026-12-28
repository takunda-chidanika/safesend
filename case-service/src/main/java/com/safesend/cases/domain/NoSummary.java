package com.safesend.cases.domain;

/** There is no summary this time. The message ends up in the technical log, so it never holds a text or a token. */
public class NoSummary extends RuntimeException {

    public NoSummary(String message) {
        super(message);
    }
}
