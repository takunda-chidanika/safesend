package com.safesend.cases.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CaseNoteTest {

    @ParameterizedTest
    @ValueSource(strings = {"1000000002", "Account 1000000002.", "ACC1000000002X", "a1000000002", "1000 000 002",
            "1000-000-002", "1000 - 000 - 002", "1000    000    002",
            "1000 \t\n -  - \u00A0 000002", "10 00 00 00 02", "1 0 0 0 0 0 0 0 0 2", "1000\n000002",
            "1000\u00A0000\u00A0002", "1000\u2013000\u2013002", "1000\u2212000002", "10000\u200B00002", "10000\u00AD00002",
            "\uFF11\uFF10\uFF10\uFF10\uFF10\uFF10\uFF10\uFF10\uFF10\uFF12", "2026-12-27 1000000002",
            "Paid 2 1000 000 002", "1000 000 002 7", "123 1000000002 123", "082 555 1234"})
    void refusesWhatCouldBeAnAccountNumber(String text) {
        assertThatThrownBy(() -> CaseNote.write(text)).isInstanceOf(InvalidNote.class)
                .hasMessage("must not hold a number with 10 digits, because it could be an account number");
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456789", "12345678901", "Called on 2026-12-27 14:30", "2026-12-27 10", "5000.00 of 4999.99",
            "Called 3 times, last at 10:30", "Paid 5000, then 2500, then 99", "Line one\nLine two\twith a tab", "\u00e9"})
    void acceptsOtherNumbersAndText(String text) {
        assertThat(CaseNote.write(text).text()).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t", "\u00A0", "\u2003 "})
    void refusesAnEmptyNote(String text) {
        assertThatThrownBy(() -> CaseNote.write(text)).isInstanceOf(InvalidNote.class).hasMessageContaining("1 to 500");
    }

    /** Zero width space, soft hyphen, byte order mark, an accent on nothing, and letters that show nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"\u200B", "\u00AD \u200B", "\uFEFF", "\u0301", "\uFE0F", "\u3164", "\u2800"})
    void refusesANoteThatShowsNothing(String text) {
        assertThatThrownBy(() -> CaseNote.write(text)).isInstanceOf(InvalidNote.class).hasMessageContaining("visible");
    }

    @ParameterizedTest
    @ValueSource(strings = {"?", "7", "\u4F60", "\uD83D\uDE00", "e\u0301", "\u200Bok"})
    void oneVisibleCharacterIsEnough(String text) {
        assertThat(CaseNote.write(text).text()).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\u0000b", "a\u001Bb", "a\u007Fb"})
    void refusesControlCharacters(String text) {
        assertThatThrownBy(() -> CaseNote.write(text)).isInstanceOf(InvalidNote.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {" secret ", "\u00A0secret\n"})
    void trimsAndNeverPrintsItself(String text) {
        assertThat(CaseNote.write(text).text()).isEqualTo("secret");
        assertThat(CaseNote.write(text).toString()).doesNotContain("secret");
    }

    @Test
    void takesAStoredNoteAsItIs() {
        assertThat(new CaseNote(" 1000000002 ").text()).isEqualTo(" 1000000002 ");
    }
}
