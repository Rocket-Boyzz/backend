package com.naeilmarket.rocket.shopping.dto;

import java.util.List;

import com.naeilmarket.rocket.shopping.dto.ShoppingProductItem;

public record ProductListResponse(List<ShoppingProductItem> items, String nextCursor) {
}
