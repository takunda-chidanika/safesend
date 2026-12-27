package com.safesend.gateway.config;

import com.safesend.gateway.FakeWallet;

/** A decision moves money as well. Every test of {@link NeverTwiceTest} runs again, now with the case service. */
class ResolveNeverTwiceTest extends NeverTwiceTest {

    @Override
    FakeWallet service() {
        return CASE_SERVICE;
    }

    @Override
    String change() {
        return decision();
    }

    @Override
    String read() {
        return CASE;
    }

    @Override
    String[] advice() {
        return new String[] {"unknown", "safe to send", "same decision"};
    }
}
