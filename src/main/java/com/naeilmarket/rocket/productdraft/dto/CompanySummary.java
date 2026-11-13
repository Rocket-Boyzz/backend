package com.naeilmarket.rocket.productdraft.dto;

import java.util.UUID;

import com.naeilmarket.rocket.company.entity.Company;

public record CompanySummary(UUID id, String name) {

	public static CompanySummary from(Company company) {
		return new CompanySummary(company.getId(), company.getName());
	}

}
