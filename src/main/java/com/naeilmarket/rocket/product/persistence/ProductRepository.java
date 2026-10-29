package com.naeilmarket.rocket.product.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.product.entity.Product;

public interface ProductRepository extends JpaRepository<Product, UUID> {

}
