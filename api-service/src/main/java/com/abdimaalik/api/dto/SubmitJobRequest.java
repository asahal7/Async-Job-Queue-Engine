package com.abdimaalik.api.dto;

import com.abdimaalik.api.domain.JobType;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SubmitJobRequest(

        @NotNull(message = "is required")
        JobType type,

        @NotBlank(message = "must not be empty")
        @Size(max = SubmitJobRequest.MAX_TEXT_CHARS, message = "must be at most {max} characters")
        // PostgreSQL text cannot store NUL characters, so reject them here instead of failing with a 500.
        @Pattern(regexp = "[^\\u0000]*", message = "must not contain NUL characters")
        String text) {

    public static final int MAX_TEXT_CHARS = 20_000;
}
