package com.zeqi.application.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.service.PreScreenScoringService;

import java.util.LinkedHashSet;

public final class JobLabels {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JobLabels() {}

    public static String mergeJson(String existing, String incoming) {
        var labels = new LinkedHashSet<>(PreScreenScoringService.parseStringList(existing));
        labels.addAll(PreScreenScoringService.parseStringList(incoming));
        if (labels.isEmpty()) return null;
        try {
            return MAPPER.writeValueAsString(labels);
        } catch (JsonProcessingException e) {
            return existing != null && !existing.isBlank() ? existing : incoming;
        }
    }
}
