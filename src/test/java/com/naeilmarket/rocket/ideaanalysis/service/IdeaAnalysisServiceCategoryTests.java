package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.domain.Sort;

import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobFailureNotifier;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.ideaanalysis.dto.IdeaAnalysisRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 1차 분석 접수의 카테고리 목록 확인(ROC-195). 코드 없는 카테고리는 V11부터 DB에 들어갈 수 없으므로(ROC-227), "보낼 세부 카테고리가 없음"은
 * 카테고리 데이터를 아직 넣지 않은 빈 DB에서만 생긴다. 공유 테스트 DB를 비울 수 없어 저장소를 흉내 내 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class IdeaAnalysisServiceCategoryTests {

	private final CategoryRepository categories = mock(CategoryRepository.class);

	private final AiServerClient aiServerClient = mock(AiServerClient.class);

	private final IdeaAnalysisService service = new IdeaAnalysisService(this.categories, mock(AiJobStore.class),
			this.aiServerClient, mock(AiJobFailureNotifier.class), mock(IdeaAnalysisRecords.class),
			Clock.systemUTC());

	@Test
	@DisplayName("ROC-195·227: 카테고리 데이터가 없으면(빈 DB) 설정 문제라 AI를 부르지 않고 503 AI_UNAVAILABLE(ERROR 로그)이다")
	void noCategoryToSend(CapturedOutput output) {
		when(this.categories.findAll(any(Sort.class))).thenReturn(List.of());

		assertThatThrownBy(() -> this.service.submit(new AuthenticatedAccount(UUID.randomUUID(), AccountRole.COMPANY),
				new IdeaAnalysisRequest("짜장 라면"), "req_0123456789ab"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE));
		verifyNoInteractions(this.aiServerClient);
		assertThat(output.getAll()).contains("idea analysis has no leaf category with a naver category code");
	}

}
