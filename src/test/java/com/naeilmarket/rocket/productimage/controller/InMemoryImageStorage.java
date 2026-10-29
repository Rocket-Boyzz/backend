package com.naeilmarket.rocket.productimage.controller;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.core.io.InputStreamSource;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.productimage.storage.ImageStorageException;

/**
 * 테스트용 메모리 저장소. 저장·삭제 호출을 기록하고, {@link #failPuts}로 업로드 실패를 흉내 낸다.
 */
class InMemoryImageStorage implements ImageStorage {

	static final String PUBLIC_BASE_URL = "https://cdn.test/media";

	final Map<String, StoredFile> files = new ConcurrentHashMap<>();

	final List<String> putKeys = new CopyOnWriteArrayList<>();

	final List<String> deletedKeys = new CopyOnWriteArrayList<>();

	volatile boolean failPuts;

	@Override
	public void put(String key, InputStreamSource content, long length, String contentType) {
		this.putKeys.add(key);
		if (this.failPuts) {
			throw new ImageStorageException("simulated storage failure: " + key, new RuntimeException("boom"));
		}
		try (InputStream in = content.getInputStream()) {
			byte[] bytes = in.readAllBytes();
			if (bytes.length != length) {
				throw new IllegalStateException("length mismatch: " + bytes.length + " != " + length);
			}
			this.files.put(key, new StoredFile(bytes, contentType));
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	@Override
	public void delete(String key) {
		this.deletedKeys.add(key);
		this.files.remove(key);
	}

	@Override
	public String publicUrl(String key) {
		return PUBLIC_BASE_URL + "/" + key;
	}

	void reset() {
		this.files.clear();
		this.putKeys.clear();
		this.deletedKeys.clear();
		this.failPuts = false;
	}

	record StoredFile(byte[] bytes, String contentType) {
	}

}
