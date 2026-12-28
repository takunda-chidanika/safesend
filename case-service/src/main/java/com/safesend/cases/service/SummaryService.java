package com.safesend.cases.service;

/** Gives open cases a summary. Nothing waits for it: a case opens and is decided without one. */
public interface SummaryService {

    /**
     * Asks fraud for each open case without a summary, one at a time. A failure is logged and tried again later. For
     * one thread only.
     */
    void addMissing();

    /**
     * Deletes the summaries of cases that were opened 29 days ago or earlier. The cases and the audit log stay. A
     * failure is logged and tried again later.
     */
    void deleteExpired();
}
