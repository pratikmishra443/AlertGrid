package com.alertgrid.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

public final class HttpResponseBuilder {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpResponseBuilder() { }

    public static Map<String, Object> build(int statusCode, Object body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=utf-8");
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Access-Control-Allow-Headers", "Content-Type,Authorization");
        headers.put("Access-Control-Allow-Methods", "GET,POST,PUT,OPTIONS");
        try {
            return Map.of(
                    "statusCode", statusCode,
                    "headers", headers,
                    "body", MAPPER.writeValueAsString(body),
                    "isBase64Encoded", false);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize HTTP response", e);
        }
    }
}
