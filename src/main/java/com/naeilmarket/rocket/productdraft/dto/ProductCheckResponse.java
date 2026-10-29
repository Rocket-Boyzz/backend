package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.naeilmarket.rocket.productdraft.entity.ProductCheck;

public record ProductCheckResponse(String result, List<Map<String, Object>> hits, Instant checkedAt) {

	static ProductCheckResponse from(ProductCheck check) {
		return new ProductCheckResponse(check.getResult(), check.getHits(), check.getCheckedAt());
	}

}
