package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

public record ReviewListItem(UUID id, CompanySummary company, String productName, String status,
		Instant submittedAt) {
}
