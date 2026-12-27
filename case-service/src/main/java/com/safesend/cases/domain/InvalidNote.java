package com.safesend.cases.domain;

/** The message says what is wrong and never repeats the note. */
public class InvalidNote extends RuntimeException {

    InvalidNote(String message) {
        super(message);
    }
}
