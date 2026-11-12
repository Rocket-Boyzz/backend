package com.naeilmarket.rocket.worldcup.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.worldcup.entity.WorldCupCandidate;
import com.naeilmarket.rocket.worldcup.entity.WorldCupCandidateId;

/**
 * 월드컵 후보 상품("worldCupCandidate") 저장소. 월드컵 하나의 후보 8개는 월드컵과 같은 트랜잭션에서 저장한다.
 */
public interface WorldCupCandidateRepository extends JpaRepository<WorldCupCandidate, WorldCupCandidateId> {

}
