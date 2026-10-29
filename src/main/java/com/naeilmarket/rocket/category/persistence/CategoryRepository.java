package com.naeilmarket.rocket.category.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.category.entity.Category;

public interface CategoryRepository extends JpaRepository<Category, Integer> {

}
