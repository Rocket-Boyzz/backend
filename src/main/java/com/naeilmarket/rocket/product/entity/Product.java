package com.naeilmarket.rocket.product.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 진열 상품("product"). 소비자 장보기 목록에 나오는 상품이다. 테스트 상품(upcoming)은 운영자 승인 때만 행이 생긴다
 * (ADR-009, BR-002). 진열된 상품의 내용은 수정하지 않는다(03 BR-018).
 *
 * <p>
 * 브랜드명·회사명 컬럼이 없다(BR-003). 테스트 상품의 {@code companyId}는 소유 확인·대시보드용이고, 소비자 응답(공개 상품 API,
 * ROC-111)에는 {@code status = listed}인 상품만 싣고 {@code companyId}·회사명을 넣지 않는다.
 *
 * <p>
 * 내용을 바꾸는 메서드는 없고, 상태는 {@link #hide}로 listed → hidden만 바꾼다(FR-048, ROC-131). 행을 지우지 않으므로 내리기 전에
 * 쌓인 행동 이벤트·가상 주문은 그대로 남는다(ADR-006). 다시 진열(hidden → listed)하는 경로는 없다. 만들게 되면 {@code hiddenAt}을
 * NULL로 되돌려야 한다(V6 CHECK {@code product_hiddenAt_check}, ROC-178).
 */
@Entity
@Table(name = "product")
public class Product {

	public static final String TYPE_UPCOMING = "upcoming";

	public static final String STATUS_LISTED = "listed";

	public static final String STATUS_HIDDEN = "hidden";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false, updatable = false)
	private String productType;

	@Column(nullable = false)
	private Integer categoryId;

	// 테스트 상품만. 기존 상품(existing)은 NULL
	@Column(updatable = false)
	private UUID companyId;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false)
	private int price;

	@Column(nullable = false)
	private String unitLabel;

	// 상품 전체 중량과 단위(g·ml). 테스트 상품은 승인 때 수정본 값을 옮긴다(ROC-180). 기존 상품은 적재 때 채우고, 없으면 NULL
	@Column(precision = 10, scale = 2)
	private BigDecimal totalAmount;

	private String amountUnit;

	@Column(nullable = false)
	private String description;

	// PostgreSQL text[]
	@JdbcTypeCode(SqlTypes.ARRAY)
	@Column(nullable = false)
	private List<String> keywords;

	@Column(nullable = false)
	private UUID mainProductImageId;

	// 진열에 쓰인(승인된) 수정본. 테스트 상품만
	private UUID publishedProductRevisionId;

	@Column(nullable = false)
	private String status;

	// 처음 진열된 시각 = 반응 수집 시작일
	@Column(nullable = false, updatable = false)
	private Instant listedAt;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column(nullable = false)
	private Instant updatedAt;

	// 내린 시각. 진열 중이면 NULL(ROC-178). 지표 운영 기간의 끝이다
	private Instant hiddenAt;

	protected Product() {
	}

	private Product(String productType, Integer categoryId, UUID companyId, String name, int price,
			BigDecimal totalAmount, String amountUnit, String unitLabel, String description, List<String> keywords,
			UUID mainProductImageId, UUID publishedProductRevisionId, Instant now) {
		this.productType = productType;
		this.categoryId = categoryId;
		this.companyId = companyId;
		this.name = name;
		this.price = price;
		this.totalAmount = totalAmount;
		this.amountUnit = amountUnit;
		this.unitLabel = unitLabel;
		this.description = description;
		this.keywords = List.copyOf(keywords);
		this.mainProductImageId = mainProductImageId;
		this.publishedProductRevisionId = publishedProductRevisionId;
		this.status = STATUS_LISTED;
		this.listedAt = now;
		this.createdAt = now;
		this.updatedAt = now;
	}

	/**
	 * 승인된 수정본으로 테스트 상품을 바로 진열 상태로 만든다. 값은 승인 대상 수정본의 것을 그대로 옮긴다.
	 * @param companyId 등록 건의 소유 기업. 회사명·사업자등록번호는 옮기지 않는다(BR-003)
	 * @param totalAmount 전체 중량. {@code amountUnit}과 함께 있거나 함께 {@code null}이다(V8 CHECK)
	 * @param description 소개문. 수정본 소개문이 비어 있으면 호출한 쪽이 기업 상품 설명을 넘긴다(08)
	 * @param now 진열 시각(listedAt·createdAt·updatedAt)
	 */
	public static Product listUpcoming(UUID companyId, Integer categoryId, String name, int price,
			BigDecimal totalAmount, String amountUnit, String unitLabel, String description, List<String> keywords,
			UUID mainProductImageId, UUID publishedProductRevisionId, Instant now) {
		return new Product(TYPE_UPCOMING, categoryId, companyId, name, price, totalAmount, amountUnit, unitLabel,
				description, keywords, mainProductImageId, publishedProductRevisionId, now);
	}

	/**
	 * 상품을 내린다. 이미 내린 상품이면 아무것도 바꾸지 않는다(같은 요청을 다시 보내도 같은 결과). 진열 시각({@code listedAt})은 반응
	 * 수집 시작일이라 그대로 둔다. 이미 내린 상품의 {@code hiddenAt}은 처음 내린 시각 그대로다.
	 *
	 * <p>
	 * 이 메서드는 상품 상태만 바꾼다. 그 상품이 든 진행 중 월드컵을 닫는 일은 부르는 쪽이 같은 트랜잭션에서
	 * {@code WorldCupAutoClose.closeOpenContaining}으로 해야 한다(ROC-299).
	 * @param now 내린 시각({@code updatedAt}·{@code hiddenAt})
	 */
	public void hide(Instant now) {
		if (STATUS_HIDDEN.equals(this.status)) {
			return;
		}
		this.status = STATUS_HIDDEN;
		this.updatedAt = now;
		this.hiddenAt = now;
	}

	public UUID getId() {
		return this.id;
	}

	public String getProductType() {
		return this.productType;
	}

	public Integer getCategoryId() {
		return this.categoryId;
	}

	public UUID getCompanyId() {
		return this.companyId;
	}

	public String getName() {
		return this.name;
	}

	public int getPrice() {
		return this.price;
	}

	/** 전체 중량. 없으면 {@code null}. */
	public BigDecimal getTotalAmount() {
		return this.totalAmount;
	}

	/** 전체 중량의 단위(g·ml). 없으면 {@code null}. */
	public String getAmountUnit() {
		return this.amountUnit;
	}

	public String getUnitLabel() {
		return this.unitLabel;
	}

	public String getDescription() {
		return this.description;
	}

	public List<String> getKeywords() {
		return this.keywords;
	}

	public UUID getMainProductImageId() {
		return this.mainProductImageId;
	}

	public UUID getPublishedProductRevisionId() {
		return this.publishedProductRevisionId;
	}

	public String getStatus() {
		return this.status;
	}

	public Instant getListedAt() {
		return this.listedAt;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getUpdatedAt() {
		return this.updatedAt;
	}

	/** 내린 시각. 진열 중이면 {@code null}. */
	public Instant getHiddenAt() {
		return this.hiddenAt;
	}

}
