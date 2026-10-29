package com.naeilmarket.rocket.company.dto;

import java.util.UUID;

import com.naeilmarket.rocket.company.entity.BizRegNo;
import com.naeilmarket.rocket.company.entity.Company;

public record CompanySummary(UUID id, String name, String maskedBizRegNo) {

	public static CompanySummary from(Company company) {
		return new CompanySummary(company.getId(), company.getName(), BizRegNo.mask(company.getBizRegNo()));
	}

}
