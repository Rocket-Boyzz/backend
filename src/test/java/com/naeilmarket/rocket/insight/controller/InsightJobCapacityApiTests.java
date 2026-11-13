package com.naeilmarket.rocket.insight.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-186: AI 작업 보관 상한({@code rocket.ai.jobs.max-entries})을 3으로 낮춘 컨텍스트에서 API를 거쳐 확인한다(공통 ADR-043 제안).
 * 보관소는 컨텍스트 안에서 테스트끼리 공유되므로 이 클래스는 시나리오 하나만 두고 한 흐름으로 확인한다.
 */
@SpringBootTest(properties = "rocket.ai.jobs.max-entries=3")
class InsightJobCapacityApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	@Test
	@DisplayName("ROC-186: 상한을 넘으면 가장 오래된 끝난 작업부터 지우고, 진행 중 작업만으로 꽉 차면 새 접수를 503 AI_UNAVAILABLE로 거절한다")
	void evictsOldestFinishedThenRejectsWhenFullOfActiveJobs() throws Exception {
		// 1. 상한 3: 진행 중 작업 3개
		Submitted a = submitNew();
		Submitted b = submitNew();
		Submitted c = submitNew();

		// 2. 가장 오래된 작업 a가 끝나면, 네 번째 접수가 a를 지우고 들어간다. 진행 중인 b·c는 그대로다.
		finish(a);
		Submitted d = submitNew();

		assertThat(getJob(a.owned().token(), a.jobId()).getResponse().getStatus()).isEqualTo(404);
		aiJobIs(b.jobId(), "RUNNING", "");
		aiJobIs(c.jobId(), "RUNNING", "");
		aiJobIs(d.jobId(), "RUNNING", "");
		assertThat(text(getJob(b.owned().token(), b.jobId()), "$.status")).isEqualTo("RUNNING");
		assertThat(text(getJob(c.owned().token(), c.jobId()), "$.status")).isEqualTo("RUNNING");
		assertThat(text(getJob(d.owned().token(), d.jobId()), "$.status")).isEqualTo("RUNNING");

		// 3. b·c·d가 모두 끝난 뒤에는 새 접수가 오래된 것부터 지운다(b → c → d 순서로 E·F·G가 들어간다).
		finish(b);
		finish(c);
		finish(d);
		Submitted e = submitNew();
		Submitted f = submitNew();
		Submitted g = submitNew();

		// 4. 진행 중 작업만으로 꽉 찼다: AI를 부르지 않고 503 AI_UNAVAILABLE(로그인·권한 문제가 아니라 일시 거절)
		Owned h = ownedProductWithViewers(1);
		aiAccepts(newJobId());
		int postsBefore = aiPostCount();
		MvcResult rejected = submit(h, PERIOD);

		assertThat(rejected.getResponse().getStatus()).as(bodyOf(rejected)).isEqualTo(503);
		assertThat(errorCode(rejected)).isEqualTo("AI_UNAVAILABLE");
		assertThat(text(rejected, "$.error.message")).isEqualTo("AI 요청이 많아 지금은 접수할 수 없습니다. 잠시 후 다시 시도해 주세요.");
		assertThat(aiPostCount()).isEqualTo(postsBefore);
		// 이미 진행 중인 같은 기간의 접수는 자리를 더 쓰지 않으므로 꽉 차 있어도 같은 작업을 돌려준다.
		assertThat(acceptedJobId(submit(e.owned(), PERIOD))).isEqualTo(e.jobId());
		assertThat(aiPostCount()).isEqualTo(postsBefore);

		// 5. 하나가 끝나면 다시 접수할 수 있다.
		finish(e);
		MvcResult accepted = submit(h, PERIOD);
		assertThat(accepted.getResponse().getStatus()).as(bodyOf(accepted)).isEqualTo(202);
		assertThat(getJob(e.owned().token(), e.jobId()).getResponse().getStatus()).isEqualTo(404);
		aiJobIs(f.jobId(), "RUNNING", "");
		aiJobIs(g.jobId(), "RUNNING", "");
		assertThat(getJob(f.owned().token(), f.jobId()).getResponse().getStatus()).isEqualTo(200);
		assertThat(getJob(g.owned().token(), g.jobId()).getResponse().getStatus()).isEqualTo(200);
	}

	private record Submitted(Owned owned, String jobId) {
	}

	/** 새 기업·상품으로 접수해 진행 중 작업 하나를 만든다. */
	private Submitted submitNew() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);
		MvcResult result = submit(owned, PERIOD);
		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat(acceptedJobId(result)).isEqualTo(jobId);
		return new Submitted(owned, jobId);
	}

	/**
	 * AI가 작업을 끝냈다고 하게 하고 조회해 보관소의 상태를 FAILED로 바꾼다. COMPLETED는 DB에 남아 보관소에서 지운 뒤에도 조회되므로
	 * (ROC-203, ADR-053) 지워졌는지(404) 보려고 FAILED로 끝낸다.
	 */
	private void finish(Submitted job) throws Exception {
		aiJobIs(job.jobId(), "FAILED", ",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"실패\",\"details\":{}}");
		MvcResult result = getJob(job.owned().token(), job.jobId());
		assertThat(text(result, "$.status")).isEqualTo("FAILED");
	}

}
