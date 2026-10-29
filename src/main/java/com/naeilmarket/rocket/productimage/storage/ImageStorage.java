package com.naeilmarket.rocket.productimage.storage;

/**
 * 상품 이미지 파일을 두는 오브젝트 저장소(ADR-020, ADR 2026-10-29-product-image-upload). 설정
 * {@code rocket.storage.type}으로 구현을 고른다: {@code local}(기본, 로컬 폴더)·{@code s3}(AWS S3).
 *
 * <p>
 * 구현은 저장소 오류를 {@link ImageStorageException}으로 감싸 던진다. 호출하는 쪽은 그 예외만 업로드 실패(502)로 본다.
 */
public interface ImageStorage {

	/**
	 * 파일을 key 위치에 저장한다. 같은 key가 있으면 덮어쓴다(key는 서버가 새 ID로 만들어 겹치지 않는다).
	 * @param key 저장소 경로(storageKey). 예: {@code product-images/{companyId}/{imageId}.jpg}
	 * @param contentType 파일 내용으로 판정한 MIME 형식
	 * @throws ImageStorageException 저장하지 못했을 때
	 */
	void put(String key, byte[] bytes, String contentType);

	/**
	 * key 위치의 파일을 지운다. 없으면 아무것도 하지 않는다.
	 * @throws ImageStorageException 지우지 못했을 때
	 */
	void delete(String key);

	/**
	 * 브라우저가 이미지를 읽을 주소: {@code rocket.storage.public-base-url} + "/" + key.
	 */
	String publicUrl(String key);

}
