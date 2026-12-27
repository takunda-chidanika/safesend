package com.safesend.cases.service;

import com.safesend.cases.enums.RefusalReason;
import java.util.UUID;

public interface RefusedAccessService {

    /** Adds to the audit log that this user's roles do not allow the action. */
    void record(UUID userId, String action, RefusalReason reason);
}
