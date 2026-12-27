package com.safesend.wallet.dto;

import com.safesend.wallet.domain.ListedTransfer;
import java.util.List;

public record TransferListResponse(List<ListedTransferResponse> transfers, boolean hasMore) {

    public static TransferListResponse of(List<ListedTransfer> transfers, boolean hasMore) {
        return new TransferListResponse(transfers.stream().map(ListedTransferResponse::of).toList(), hasMore);
    }
}
