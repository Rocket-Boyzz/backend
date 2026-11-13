package com.naeilmarket.rocket.productimage.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.productimage.entity.ProductImage;

public interface ProductImageRepository extends JpaRepository<ProductImage, UUID> {

}
