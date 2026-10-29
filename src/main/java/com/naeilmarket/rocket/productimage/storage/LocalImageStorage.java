package com.naeilmarket.rocket.productimage.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.core.io.InputStreamSource;

/**
 * 로컬 폴더에 파일을 두는 저장소({@code rocket.storage.type=local}, 기본). 로컬 개발용이다. 저장한 파일을 내려 주는
 * 엔드포인트는 없어서 공개 URL은 설정한 주소를 이어 붙인 값일 뿐이다.
 */
public class LocalImageStorage implements ImageStorage {

	private final Path root;

	private final PublicBaseUrl publicBaseUrl;

	public LocalImageStorage(Path root, String publicBaseUrl) {
		this.root = root.toAbsolutePath().normalize();
		this.publicBaseUrl = new PublicBaseUrl(publicBaseUrl);
	}

	@Override
	public void put(String key, InputStreamSource content, long length, String contentType) {
		Path target = resolve(key);
		try (InputStream in = content.getInputStream()) {
			Files.createDirectories(target.getParent());
			Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException ex) {
			throw new ImageStorageException("Local storage put failed: " + key, ex);
		}
	}

	@Override
	public void delete(String key) {
		try {
			Files.deleteIfExists(resolve(key));
		}
		catch (IOException ex) {
			throw new ImageStorageException("Local storage delete failed: " + key, ex);
		}
	}

	@Override
	public String publicUrl(String key) {
		return this.publicBaseUrl.resolve(key);
	}

	// key는 서버가 만들지만, 폴더 밖(../ 등)을 가리키면 쓰거나 지우지 않는다. 저장소 오류로 알린다.
	private Path resolve(String key) {
		Path target = this.root.resolve(key).normalize();
		if (!target.startsWith(this.root) || target.equals(this.root)) {
			throw new ImageStorageException("Storage key escapes the storage directory");
		}
		return target;
	}

}
