package com.naeilmarket.rocket.productimage.storage;

/**
 * 오브젝트 저장소에 파일을 저장·삭제하지 못했다. 메시지에는 key만 넣고 파일 내용·자격 증명은 넣지 않는다.
 */
public class ImageStorageException extends RuntimeException {

	public ImageStorageException(String message) {
		super(message);
	}

	public ImageStorageException(String message, Throwable cause) {
		super(message, cause);
	}

}
