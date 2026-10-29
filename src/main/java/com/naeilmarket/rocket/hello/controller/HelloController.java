package com.naeilmarket.rocket.hello.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 템플릿 동작 확인용 샘플 API. 실제 기능 API를 만들면 지워도 된다.
 */
@RestController
@RequestMapping("/api/v1/hello")
public class HelloController {

	@GetMapping
	public HelloResponse hello(@RequestParam(defaultValue = "World") @NotBlank @Size(max = 20) String name) {
		return new HelloResponse("Hello, " + name + "!");
	}

	@PostMapping
	public HelloResponse helloBody(@Valid @RequestBody HelloRequest request) {
		return new HelloResponse("Hello, " + request.name() + "!");
	}

	public record HelloRequest(@NotBlank @Size(max = 20) String name) {
	}

	public record HelloResponse(String message) {
	}

}
