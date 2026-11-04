package com.naeilmarket.rocket.dashboard.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 요청의 {@code from}·{@code to}(YYYY-MM-DD, Asia/Seoul)를 기간({@link KstDateRange})으로 바꾸는 규칙. 대시보드 지표(API 명세서 §10)와
 * AI 인사이트 접수(§11, ROC-186)가 같은 규칙을 쓰도록 한 곳에 둔다.
 *
 * <p>
 * 형식이 틀린 항목은 모두 모아 400 {@code INVALID_RANGE}로 알린다(틀린 항목은 {@code details.fields}). 생략한 쪽은 운영 기간의 시작·끝으로
 * 채운 뒤 시작일이 종료일보다 늦어도 같은 오류다(예: 오늘 뒤의 from만 보냄, 내린 상품이면 내린 날 뒤의 from만 보냄).
 */
public final class RequestedPeriod {

	private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

	private RequestedPeriod() {
	}

	/**
	 * @param from 시작일 {@code YYYY-MM-DD}(포함). 비어 있으면 운영 기간 시작(진열일)
	 * @param to 종료일 {@code YYYY-MM-DD}(포함). 비어 있으면 운영 기간 끝(오늘, 내린 상품은 내린 날)
	 * @param operating 상품의 운영 기간
	 * @throws BusinessException 400 {@code INVALID_RANGE}
	 */
	public static KstDateRange resolve(String from, String to, KstDateRange operating) {
		List<Map<String, String>> invalid = new ArrayList<>();
		LocalDate fromDate = null;
		LocalDate toDate = null;
		if (!isBlank(from)) {
			fromDate = parseDate(from);
			if (fromDate == null) {
				invalid.add(field("from", "from은 YYYY-MM-DD 형식의 날짜로 입력해 주세요."));
			}
		}
		if (!isBlank(to)) {
			toDate = parseDate(to);
			if (toDate == null) {
				invalid.add(field("to", "to는 YYYY-MM-DD 형식의 날짜로 입력해 주세요."));
			}
		}
		if (!invalid.isEmpty()) {
			throw invalidRange(invalid);
		}
		LocalDate start = (fromDate != null) ? fromDate : operating.from();
		LocalDate end = (toDate != null) ? toDate : operating.to();
		if (start.isAfter(end)) {
			// 보낸 쪽을 알려 준다. 둘 다 보냈으면 from.
			String name = (fromDate != null) ? "from" : "to";
			throw invalidRange(List.of(field(name,
					"시작일이 종료일보다 늦습니다. 생략한 쪽은 운영 기간의 시작일(진열일)·종료일(오늘, 내린 상품은 내린 날)로 채웁니다.")));
		}
		return new KstDateRange(start, end);
	}

	/**
	 * 앞뒤 공백을 지운 뒤 정확히 {@code YYYY-MM-DD}(ASCII 숫자)이고 실제 있는 날짜면 그 날짜, 아니면 {@code null}. {@code +2026-11-01}처럼
	 * 부호가 있거나 시각이 붙은 값은 받지 않는다.
	 */
	private static LocalDate parseDate(String value) {
		String stripped = value.strip();
		if (!DATE.matcher(stripped).matches()) {
			return null;
		}
		try {
			// ISO_LOCAL_DATE는 STRICT라 2026-02-30 같은 없는 날짜를 거부한다.
			return LocalDate.parse(stripped);
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	private static BusinessException invalidRange(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_RANGE, ErrorCode.INVALID_RANGE.message(),
				Map.of("fields", fields));
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

}
