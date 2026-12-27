package com.safesend.cases.service;

import com.safesend.cases.domain.ReviewRequest;

public interface CaseOpeningService {

    /**
     * Opens one case for the payment. A repeat only adds an audit entry.
     *
     * @throws RuntimeException if the event contradicts an earlier one or cannot be saved. Nothing is changed, and the
     *     caller must try again.
     */
    void open(ReviewRequest request);
}
