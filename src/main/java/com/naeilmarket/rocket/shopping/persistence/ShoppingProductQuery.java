package com.naeilmarket.rocket.shopping.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductDetail;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductItem;
import com.naeilmarket.rocket.shopping.search.SearchTerms;
import com.naeilmarket.rocket.shopping.search.SearchText;

/**
 * 진열 상품("product")을 조회 전용으로 읽는다. 엔티티를 두지 않고 SQL로 필요한 컬럼만 읽는다.
 * 필터가 선택이라 SQL을 조건에 따라 만든다(NULL 파라미터 비교는 PostgreSQL이 타입을 정하지 못한다).
 */
@Repository
public class ShoppingProductQuery {

	private static final char LIKE_ESCAPE = '\\';

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	ShoppingProductQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 진열 중인 상품을 listedAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset).
	 * @param categoryId 이 카테고리와 그 아래 모든 하위 카테고리의 상품만. {@code null}이면 전체
	 * @param terms 검색어(정규화·동의어 변형). 상품명·keywords 원소 중 하나라도 변형 하나를 포함하거나(대소문자·공백 무시), 카테고리 이름
	 * 낱말이 변형과 같거나 변형으로 끝나는 세부 카테고리(depth 3)의 상품만. {@code null}이면 전체
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<ListedRow> findListed(Integer categoryId, SearchTerms terms, ShoppingProductCursor after, int limit) {
		StringBuilder sql = new StringBuilder("""
				select p.id, p."productType", p."categoryId", p.name, p.price, p."unitLabel", p."listedAt", i."storageKey"
				from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.status = 'listed'""");
		MapSqlParameterSource params = new MapSqlParameterSource();
		if (categoryId != null) {
			// 스키마가 트리 깊이·상품의 카테고리 depth를 강제하지 않아 3단계 조인 대신 재귀로 하위를 모은다.
			// union(중복 제거)이라 잘못된 순환 데이터가 있어도 끝난다. 없는 카테고리면 빈 집합이다.
			sql.append(" and p.\"categoryId\" in (with recursive subtree(id) as ("
					+ "select id from category where id = :categoryId"
					+ " union select c.id from category c join subtree s on c.\"parentCategoryId\" = s.id)"
					+ " select id from subtree)");
			params.addValue("categoryId", categoryId);
		}
		if (terms != null) {
			appendSearchCondition(sql, params, terms);
		}
		if (after != null) {
			sql.append(" and (p.\"listedAt\", p.id) < (:afterListedAt, :afterId)");
			params.addValue("afterListedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by p.\"listedAt\" desc, p.id desc limit :limit");
		params.addValue("limit", limit);

		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new ListedRow(
						new ShoppingProductItem(rs.getObject("id", UUID.class), rs.getString("productType"),
								rs.getInt("categoryId"), rs.getString("name"), rs.getInt("price"),
								rs.getString("unitLabel"), imageUrl(rs.getString("storageKey"))),
						rs.getObject("listedAt", OffsetDateTime.class).toInstant()));
	}

	/**
	 * 진열 중인 상품 중 검색어({@link #findListed}의 {@code terms}와 같은 조건)에 맞는 것이 하나라도 있는지. 카테고리·커서 조건 없이
	 * 진열 상품 전체에서 본다. 오타 교정을 할지 정할 때 쓴다("원래 검색어로는 아무것도 없다").
	 */
	public boolean existsListed(SearchTerms terms) {
		StringBuilder sql = new StringBuilder("select exists (select 1 from product p where p.status = 'listed'");
		MapSqlParameterSource params = new MapSqlParameterSource();
		appendSearchCondition(sql, params, terms);
		sql.append(")");
		return Boolean.TRUE.equals(this.jdbc.queryForObject(sql.toString(), params, Boolean.class));
	}

	/**
	 * 오타 교정 후보로 쓸 세부 카테고리(depth 3) 이름 낱말(이름을 {@code /}로 나눠 정규화한 것). 글자 수가 범위 안인 것만 읽는다.
	 */
	public Set<String> findCategoryWords(int minLength, int maxLength) {
		String sql = "select distinct w.word from (select " + normalized("t.token") + " as word"
				+ " from category c, unnest(string_to_array(c.name, '/')) as t(token) where c.depth = 3) w"
				+ " where char_length(w.word) between :minLength and :maxLength";
		return readWords(sql, minLength, maxLength);
	}

	/**
	 * 오타 교정 후보로 쓸 진열 중인 상품명 낱말(상품명을 공백으로 나눠 소문자로 바꾼 것). 글자 수가 범위 안인 것만 읽는다.
	 */
	public Set<String> findListedProductWords(int minLength, int maxLength) {
		String sql = "select distinct w.word from (select lower(t.word) as word"
				+ " from product p, unnest(regexp_split_to_array(p.name, :whitespaceRun)) as t(word)"
				+ " where p.status = 'listed') w"
				+ " where char_length(w.word) between :minLength and :maxLength";
		return readWords(sql, minLength, maxLength);
	}

	private Set<String> readWords(String sql, int minLength, int maxLength) {
		MapSqlParameterSource params = new MapSqlParameterSource().addValue("whitespace", SearchText.WHITESPACE_CLASS)
			.addValue("whitespaceRun", SearchText.WHITESPACE_CLASS + "+")
			.addValue("minLength", minLength)
			.addValue("maxLength", maxLength);
		return new LinkedHashSet<>(this.jdbc.query(sql, params, (rs, rowNum) -> rs.getString("word")));
	}

	/**
	 * 검색 조건을 {@code and (…)}로 붙인다. 상품명·keywords 원소·카테고리 이름 중 하나라도 맞으면 된다(상품 행에 거는 조건이라 여러 곳이
	 * 맞아도 한 번만 나온다).
	 *
	 * <p>
	 * 상품명·keywords·카테고리 이름 낱말을 {@link SearchText}와 같은 규칙(소문자, 공백 제거)으로 바꿔 {@code like any}로 비교한다.
	 * 부분 일치라 GIN(keywords) 인덱스는 쓰지 못한다. {@code like any}에는 {@code escape} 절을 쓸 수 없어 기본 이스케이프 문자(백슬래시)를
	 * 쓴다. 검색어의 %·_·\는 글자 그대로 찾도록 {@link #escapeLike}가 이스케이프한다.
	 */
	private static void appendSearchCondition(StringBuilder sql, MapSqlParameterSource params, SearchTerms terms) {
		params.addValue("whitespace", SearchText.WHITESPACE_CLASS);
		params.addValue("keywordPatterns", likePatterns(terms.variants()));
		sql.append(" and (" + normalized("p.name") + " like any (array[:keywordPatterns])"
				+ " or exists (select 1 from unnest(p.keywords) as k(keyword) where " + normalized("k.keyword")
				+ " like any (array[:keywordPatterns]))");
		if (!terms.categoryVariants().isEmpty()) {
			// 세부 카테고리(depth 3)의 이름 낱말(/로 나눈 것)이 검색어나 그 변형과 같거나 그것으로 끝나는 카테고리. 그 카테고리 상품만
			// 가져오고(상위 카테고리 이름으로 하위 전체를 가져오지 않는다) 재귀는 쓰지 않는다.
			params.addValue("categoryPatterns", endsWithPatterns(terms.categoryVariants()));
			sql.append(" or p.\"categoryId\" in (select c.id from category c where c.depth = 3"
					+ " and exists (select 1 from unnest(string_to_array(c.name, '/')) as t(token) where "
					+ normalized("t.token") + " like any (array[:categoryPatterns])))");
		}
		sql.append(")");
	}

	/** SQL 값을 {@link SearchText#normalize}와 같은 모양(소문자, 공백 제거)으로 바꾸는 식. */
	private static String normalized(String expression) {
		return "lower(regexp_replace(" + expression + ", :whitespace, '', 'g'))";
	}

	private static List<String> likePatterns(List<String> values) {
		return values.stream().map((value) -> "%" + escapeLike(value) + "%").toList();
	}

	/** 값으로 끝나는(같은 것 포함) 낱말과 맞는 패턴. */
	private static List<String> endsWithPatterns(List<String> values) {
		return values.stream().map((value) -> "%" + escapeLike(value)).toList();
	}

	/**
	 * 진열 중인 상품 하나. 없거나 진열 중이 아니면 빈 값.
	 */
	public Optional<ShoppingProductDetail> findListedDetail(UUID productId) {
		String sql = """
				select p.id, p."productType", p."categoryId", p.name, p.price, p."unitLabel", p.description, i."storageKey"
				from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.id = :id and p.status = 'listed'""";
		return this.jdbc
			.query(sql, new MapSqlParameterSource("id", productId),
					(rs, rowNum) -> new ShoppingProductDetail(rs.getObject("id", UUID.class),
							rs.getString("productType"), rs.getInt("categoryId"), rs.getString("name"),
							rs.getInt("price"), rs.getString("unitLabel"), rs.getString("description"),
							imageUrl(rs.getString("storageKey"))))
			.stream()
			.findFirst();
	}

	/**
	 * 대표 이미지 공개 주소. 이미지 업로드 응답과 같은 규칙(rocket.storage.public-base-url + "/" + storageKey)을
	 * 저장소 구현에서 그대로 쓴다. 주소는 DB에 두지 않고 응답할 때 만든다.
	 */
	private String imageUrl(String storageKey) {
		return this.imageStorage.publicUrl(storageKey);
	}

	private static String escapeLike(String value) {
		StringBuilder escaped = new StringBuilder(value.length());
		for (char c : value.toCharArray()) {
			if (c == LIKE_ESCAPE || c == '%' || c == '_') {
				escaped.append(LIKE_ESCAPE);
			}
			escaped.append(c);
		}
		return escaped.toString();
	}

	/**
	 * 목록 항목과 커서를 만들 진열 시각. 진열 시각은 응답에 넣지 않는다.
	 */
	public record ListedRow(ShoppingProductItem item, Instant listedAt) {

		public ShoppingProductCursor cursor() {
			return new ShoppingProductCursor(this.listedAt, this.item.id());
		}

	}

}
