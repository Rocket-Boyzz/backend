package com.naeilmarket.rocket.productdraft.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.productdraft.entity.ProductCheck;

public interface ProductCheckRepository extends JpaRepository<ProductCheck, UUID> {

	/** 수정본의 가장 최근 문구 검사 결과. */
	Optional<ProductCheck> findFirstByProductRevisionIdOrderByCheckedAtDescIdDesc(UUID productRevisionId);

}
