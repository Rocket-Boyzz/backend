package com.naeilmarket.rocket.hello.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record HelloRequest(@NotBlank @Size(max = 20) String name) {
}
