package com.smide.plugins.assistant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When the language box says what to practise rather than just what answers are written in. */
class PracticePanelTest {

    @Test
    void aChosenLanguageIsTheSubjectWhileTheTopicIsStillTheStartingPoint() {
        // The screenshot's session: Rust picked, topic untouched at SQL queries. The
        // developer has never chosen SQL, so the session is Rust.
        assertTrue(PracticePanel.languageIsTheSubject("SQL queries", "Rust", false));
        assertTrue(PracticePanel.languageIsTheSubject("sql queries", "Rust", false),
                "the starting point is a suggestion, not a case to argue about");
    }

    @Test
    void aTopicTheDeveloperSaidAnythingAboutRulesAsBefore() {
        assertFalse(PracticePanel.languageIsTheSubject("SQL queries", "Rust", true),
                "SQL in Rust is still SQL in Rust once they have chosen SQL");
        assertFalse(PracticePanel.languageIsTheSubject("Java generics", "Rust", false),
                "a topic about one language keeps its own");
        assertFalse(PracticePanel.languageIsTheSubject("Data structures", "Rust", false),
                "a language-agnostic topic stays the topic, answered in their language");
    }

    @Test
    void withNoLanguageChosenTheTopicIsAlwaysTheSubject() {
        assertFalse(PracticePanel.languageIsTheSubject("SQL queries", "", false),
                "Any language practises the topic, as it always did");
        assertFalse(PracticePanel.languageIsTheSubject("", "Rust", false),
                "nothing typed is nothing to stand in for");
    }
}