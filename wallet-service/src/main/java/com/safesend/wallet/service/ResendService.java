package com.safesend.wallet.service;

public interface ResendService {

    /** Sends the first event of payments that wait too long again, at most 100 at a time. The relay does the sending. */
    void resendWaiting();
}
