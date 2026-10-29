package com.naeilmarket.rocket.company;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CompanyRepository extends JpaRepository<Company, UUID> {

	boolean existsByLoginId(String loginId);

	boolean existsByBizRegNo(String bizRegNo);

}
