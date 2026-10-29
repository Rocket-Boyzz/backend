package com.naeilmarket.rocket.productdraft.dto;

import java.util.List;

public record ReviewListResponse(List<ReviewListItem> items, String nextCursor) {
}
