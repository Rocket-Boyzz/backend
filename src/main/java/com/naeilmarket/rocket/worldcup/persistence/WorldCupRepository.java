package com.naeilmarket.rocket.worldcup.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.worldcup.entity.WorldCup;

/**
 * 월드컵("worldCup") 저장소. 목록·상세 조회는 API 작업(ROC-287·288)에서 필요할 때 더한다.
 */
public interface WorldCupRepository extends JpaRepository<WorldCup, UUID> {

}
