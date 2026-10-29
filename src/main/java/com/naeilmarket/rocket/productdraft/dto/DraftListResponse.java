package com.naeilmarket.rocket.productdraft.dto;

import java.util.List;

import com.naeilmarket.rocket.productdraft.dto.ProductDraftListItem;

public record DraftListResponse(List<ProductDraftListItem> items, String nextCursor) {
}
