package com.naeilmarket.rocket.product.persistence;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.naeilmarket.rocket.product.entity.Product;

public interface ProductRepository extends JpaRepository<Product, UUID> {

	/**
	 * 상품을 행 잠금(PESSIMISTIC_WRITE, PostgreSQL에서는 FOR NO KEY UPDATE)으로 읽는다. 같은 상품을 동시에 내려도 차례로 처리해 뒤의 요청이 앞의 결과(hidden)를 읽게
	 * 한다. 트랜잭션 안에서만 부른다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select p from Product p where p.id = :id")
	Optional<Product> findByIdForUpdate(@Param("id") UUID id);

}
