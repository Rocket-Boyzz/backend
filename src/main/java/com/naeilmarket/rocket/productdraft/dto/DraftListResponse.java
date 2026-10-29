package com.naeilmarket.rocket.productdraft.dto;

import java.util.List;

public record DraftListResponse(List<ProductDraftListItem> items, String nextCursor) {
}
