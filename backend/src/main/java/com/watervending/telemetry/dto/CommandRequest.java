package com.watervending.telemetry.dto;

import jakarta.validation.constraints.NotBlank;

public record CommandRequest(
        @NotBlank(message = "action is required")
        String action
) {
}
