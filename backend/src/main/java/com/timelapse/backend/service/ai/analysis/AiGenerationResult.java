package com.timelapse.backend.service.ai.analysis;

import com.fasterxml.jackson.databind.JsonNode;

/** Validated by the action service before persistence; model is the actual selected route. */
public record AiGenerationResult(JsonNode result, String model) {}
