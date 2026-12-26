package com.safesend.wallet.service;

import java.util.UUID;

public interface RefusedAccessService {

    /** Adds to the audit log that this user has the wrong role for the action. */
    void recordWrongRole(UUID userId, String action);
}
