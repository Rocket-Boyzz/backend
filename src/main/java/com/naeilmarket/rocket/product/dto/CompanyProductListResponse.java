package com.naeilmarket.rocket.product.dto;

import java.util.List;

/**
 * 자사 상품 목록 응답. 마지막 페이지이면 {@code nextCursor}는 {@code null}이다.
 */
public record CompanyProductListResponse(List<CompanyProductListItem> items, String nextCursor) {

}
