package com.naeilmarket.rocket.productimage.storage;

import org.springframework.core.io.InputStreamSource;

/**
 * 상품 이미지 파일을 두는 오브젝트 저장소(ADR-020, ADR 2026-10-29-product-image-upload). 설정
 * {@code rocket.storage.type}으로 구현을 고른다: {@code local}(기본, 로컬 폴더)·{@code s3}(AWS S3).
 *
 * <p>
 * 구현은 저장소 오류를 {@link ImageStorageException}으로 감싸 던진다. 호출하는 쪽은 그 예외만 업로드 실패(502)로 본다.
 */
public interface ImageStorage {

	/**
	 * 파일을 key 위치에 저장한다. 같은 key가 있으면 덮어쓴다(key는 서버가 새 ID로 만들어 겹치지 않는다). 내용은 메모리에
	 * 모두 올리지 않고 스트림으로 보낸다.
	 * @param key 저장소 경로(storageKey). 예: {@code product-images/{imageId}.jpg}
	 * @param content 내용. 재시도할 때 처음부터 다시 읽도록 열 때마다 새 스트림을 준다(multipart 임시 파일 등)
	 * @param length 내용 길이(바이트)
	 * @param contentType 파일 내용으로 판정한 MIME 형식
	 * @throws ImageStorageException 저장하지 못했을 때. 이때도 저장소에 파일이 남았을 수 있다(타임아웃 등)
	 */
	void put(String key, InputStreamSource content, long length, String contentType);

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
