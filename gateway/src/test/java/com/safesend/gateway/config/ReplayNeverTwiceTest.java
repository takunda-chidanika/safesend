package com.safesend.gateway.config;

import com.safesend.gateway.FakeWallet;

/** Sending an event again can be repeated, but only by the analyst. Every test of {@link NeverTwiceTest} runs again. */
class ReplayNeverTwiceTest extends NeverTwiceTest {

    @Override
    FakeWallet service() {
        return CASE_SERVICE;
    }

    @Override
    String change() {
        return replay();
    }

    @Override
    String read() {
        return SET_ASIDE;
    }

    @Override
    String[] advice() {
        return new String[] {"unknown", "safe to click again", "second click does nothing more"};
    }
}
