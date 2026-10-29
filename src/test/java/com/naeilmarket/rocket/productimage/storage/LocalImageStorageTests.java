package com.naeilmarket.rocket.productimage.storage;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalImageStorageTests {

	@TempDir
	Path root;

	@Test
	@DisplayName("put은 폴더 아래 key 경로에 파일을 쓰고 delete는 지운다(없어도 오류 없음)")
	void putAndDelete() throws Exception {
		LocalImageStorage storage = new LocalImageStorage(this.root, "http://localhost:8080/local-storage");
		String key = "product-images/i1.png";

		storage.put(key, new ByteArrayResource(new byte[] { 1, 2, 3 }), 3, "image/png");
		assertThat(Files.readAllBytes(this.root.resolve(key))).containsExactly(1, 2, 3);

		storage.delete(key);
		assertThat(this.root.resolve(key)).doesNotExist();
		storage.delete(key);
	}

	@Test
	@DisplayName("폴더 밖을 가리키는 key는 쓰거나 지우지 않고 ImageStorageException이다")
	void rejectsKeyOutsideRoot() {
		LocalImageStorage storage = new LocalImageStorage(this.root.resolve("store"), "http://x");

		assertThatThrownBy(
				() -> storage.put("../escape.png", new ByteArrayResource(new byte[] { 1 }), 1, "image/png"))
			.isInstanceOf(ImageStorageException.class);
		assertThatThrownBy(() -> storage.delete("../escape.png")).isInstanceOf(ImageStorageException.class);
		assertThat(this.root.resolve("escape.png")).doesNotExist();
	}

	@Test
	@DisplayName("공개 URL은 public-base-url + / + key다")
	void publicUrl() {
		LocalImageStorage storage = new LocalImageStorage(this.root, "http://localhost:8080/local-storage//");

		assertThat(storage.publicUrl("product-images/c1/i1.png"))
			.isEqualTo("http://localhost:8080/local-storage/product-images/c1/i1.png");
	}

}
