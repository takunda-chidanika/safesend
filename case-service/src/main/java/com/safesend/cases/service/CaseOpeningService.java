package com.safesend.cases.service;

import com.safesend.cases.domain.ReviewRequest;

public interface CaseOpeningService {

    /**
     * Opens one case for the payment. A repeat only adds an audit entry. If the case was decided and its decision was
     * sent long ago, the wallet seems to have lost it, and the same event is sent again.
     *
     * @throws com.safesend.cases.domain.WrongEvent if the event contradicts an earlier one, so it can never be used
     * @throws RuntimeException if anything else fails. Nothing is changed, and the caller must try again.
     */
    void open(ReviewRequest request);
}
