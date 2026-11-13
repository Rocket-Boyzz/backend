package com.naeilmarket.rocket.shopping.dto;

import java.util.List;

public record ProductListResponse(List<ShoppingProductItem> items, String nextCursor) {
}
