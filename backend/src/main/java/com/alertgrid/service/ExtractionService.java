package com.alertgrid.service;

import com.alertgrid.model.Notice;
import com.alertgrid.util.AwsClients;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.rekognition.model.DetectTextRequest;
import software.amazon.awssdk.services.rekognition.model.DetectTextResponse;
import software.amazon.awssdk.services.rekognition.model.TextTypes;
import software.amazon.awssdk.services.rekognition.model.Image;
import software.amazon.awssdk.services.rekognition.model.S3Object;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ExtractionService {
    public static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final Logger LOGGER = Logger.getLogger(ExtractionService.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern DATA_PREFIX = Pattern.compile("^data:image/(png|jpe?g|webp);base64,", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE = Pattern.compile("\\b(\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2})?)?(?:[+-]\\d{2}:?\\d{2}|Z)?)\\b");
    private static final Pattern CLOCK_TIME = Pattern.compile("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b");
    private static final Pattern VENUE = Pattern.compile("(?im)^\\s*(?:venue|room|location)\\s*[:\\-]\\s*(.+?)\\s*$");

    public record DecodedImage(byte[] bytes, String contentType, String extension) { }

    public Notice extract(String text, String imageBase64) {
        String combined = text == null ? "" : text.trim();
        if (imageBase64 != null && !imageBase64.isBlank()) {
            DecodedImage image = decodeImage(imageBase64);
            String bucket = requiredEnv("BUCKET_NAME");
            String key = "notices/" + UUID.randomUUID() + "." + image.extension();
            AwsClients.s3().putObject(PutObjectRequest.builder().bucket(bucket).key(key)
                    .contentType(image.contentType()).build(), software.amazon.awssdk.core.sync.RequestBody.fromBytes(image.bytes()));
            DetectTextResponse response = AwsClients.rekognition().detectText(DetectTextRequest.builder()
                    .image(Image.builder().s3Object(S3Object.builder().bucket(bucket).name(key).build()).build())
                    .build());
            String detected = response.textDetections().stream()
                    .filter(item -> item.type() == TextTypes.LINE && item.detectedText() != null)
                    .map(item -> item.detectedText().trim()).filter(line -> !line.isBlank())
                    .reduce((left, right) -> left + "\n" + right).orElse("");
            combined = (combined + "\n" + detected).trim();
            Notice notice = parseText(combined);
            notice.setImageUrl("s3://" + bucket + "/" + key);
            return notice;
        }
        return parseText(combined);
    }

    public static DecodedImage decodeImage(String imageBase64) {
        if (imageBase64 == null || imageBase64.isBlank()) {
            throw new IllegalArgumentException("imageBase64 must not be blank");
        }
        String encoded = imageBase64.trim();
        String declaredType = null;
        Matcher prefix = DATA_PREFIX.matcher(encoded);
        if (prefix.find()) {
            declaredType = normalizeType(prefix.group(1));
            encoded = encoded.substring(prefix.end());
        } else if (encoded.startsWith("data:")) {
            throw new IllegalArgumentException("Only PNG, JPEG, and WebP data URLs are supported");
        }
        String compact = encoded.replaceAll("\\s", "");
        if (compact.isEmpty() || compact.length() > ((MAX_IMAGE_BYTES + 2L) / 3L) * 4L + 4L) {
            throw new IllegalArgumentException("Image payload is empty or exceeds 5 MB");
        }
        try {
            Base64.getDecoder().decode(compact);
            byte[] bytes = Base64.getMimeDecoder().decode(encoded);
            if (bytes.length == 0) {
                throw new IllegalArgumentException("Image payload is empty");
            }
            if (bytes.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("Image payload exceeds 5 MB");
            }
            String detectedType = detectType(bytes);
            String type = declaredType == null ? detectedType : declaredType;
            if (type == null || (detectedType != null && !detectedType.equals(type))) {
                throw new IllegalArgumentException("Image content does not match a supported PNG, JPEG, or WebP type");
            }
            return new DecodedImage(bytes, type, extension(type));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed or unsupported imageBase64 payload: " + e.getMessage(), e);
        }
    }

    public Notice parseText(String text) {
        String source = text == null ? "" : text.trim();
        try {
            String content = bedrockText(source);
            Notice parsed = parseModelJson(content);
            if (parsed != null) {
                parsed.setImageUrl(null);
                return parsed;
            }
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Bedrock extraction unavailable; using deterministic parser", e);
        }
        return heuristicParse(source);
    }

    private static String bedrockText(String text) {
        String prompt = "Convert this notice into one JSON object with fields title, deadline, venue, category, "
                + "targetGroups, actionItem, confidence. Use an ISO-8601 deadline with +05:30 timezone. "
                + "targetGroups must be an array of strings. If no deadline is present, set deadline to null. Notice:\n" + text;
        for (String modelId : List.of("us.amazon.nova-micro-v1:0", "amazon.nova-micro-v1:0")) {
            try {
                var response = AwsClients.bedrock().converse(ConverseRequest.builder().modelId(modelId)
                        .messages(Message.builder().role(ConversationRole.USER)
                                .content(ContentBlock.builder().text(prompt).build()).build()).build());
                return response.output().message().content().stream().map(ContentBlock::text)
                        .filter(value -> value != null).reduce("", String::concat);
            } catch (RuntimeException e) {
                LOGGER.log(Level.FINE, "Bedrock model unavailable: " + modelId, e);
            }
        }
        throw new IllegalStateException("No configured Bedrock Nova Micro model is available");
    }

    public static Notice parseModelJson(String response) {
        if (response == null || response.isBlank()) {
            return null;
        }
        int start = response.indexOf('{');
        int end = response.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(response.substring(start, end + 1));
            Notice notice = new Notice();
            notice.setTitle(nonBlank(root.path("title").asText(null), "Notice requiring review"));
            notice.setDeadline(parseDeadline(root.path("deadline").asText(null)));
            notice.setVenue(nonBlank(root.path("venue").asText(null), "To be confirmed"));
            notice.setCategory(nonBlank(root.path("category").asText(null), "Academic"));
            notice.setTargetGroups(normalizeGroups(root.get("targetGroups")));
            notice.setActionItem(nonBlank(root.path("actionItem").asText(null), "Review the notice"));
            double confidence = root.path("confidence").isNumber() ? root.path("confidence").asDouble() : 0.65;
            notice.setConfidence(Double.isFinite(confidence) ? Math.max(0, Math.min(1, confidence)) : 0.65);
            return notice;
        } catch (Exception e) {
            LOGGER.log(Level.FINE, "Bedrock response was not valid notice JSON", e);
            return null;
        }
    }

    public static Notice heuristicParse(String text) {
        Notice notice = new Notice();
        notice.setTitle(nonBlank(firstLine(text), "Notice requiring review"));
        notice.setDeadline(heuristicDeadline(text));
        Matcher venue = VENUE.matcher(text);
        notice.setVenue(venue.find() ? venue.group(1).trim() : "To be confirmed");
        notice.setCategory(text.toLowerCase(Locale.ROOT).contains("exam") ? "Academic" : "General");
        notice.setTargetGroups(inferGroups(text));
        notice.setActionItem("Review the notice and confirm required action");
        notice.setConfidence(0.35);
        return notice;
    }

    private static String heuristicDeadline(String text) {
        Matcher iso = ISO_DATE.matcher(text);
        if (iso.find()) {
            String value = iso.group(1).replace(' ', 'T');
            try {
                if (value.matches("\\d{4}-\\d{2}-\\d{2}")) {
                    return java.time.LocalDate.parse(value).atTime(23, 59).atZone(ZoneId.of("Asia/Kolkata"))
                            .toOffsetDateTime().toString();
                }
                return parseDeadline(value);
            } catch (IllegalArgumentException ignored) {
                // Continue with the deterministic default when the date-looking text is invalid.
            }
        }
        String time = "23:59";
        Matcher clock = CLOCK_TIME.matcher(text);
        if (clock.find()) {
            time = clock.group();
        }
        return defaultDeadline().withHour(Integer.parseInt(time.substring(0, 2)))
                .withMinute(Integer.parseInt(time.substring(3, 5))).withSecond(0).withNano(0).toOffsetDateTime().toString();
    }

    private static String parseDeadline(String value) {
        if (value == null || value.isBlank() || "null".equalsIgnoreCase(value.trim())) {
            return defaultDeadline().toOffsetDateTime().toString();
        }
        try {
            return OffsetDateTime.parse(value.trim()).toString();
        } catch (Exception ignored) {
            try {
                return java.time.LocalDateTime.parse(value.trim()).atZone(ZoneId.of("Asia/Kolkata")).toOffsetDateTime().toString();
            } catch (Exception e) {
                return defaultDeadline().toOffsetDateTime().toString();
            }
        }
    }

    private static java.time.ZonedDateTime defaultDeadline() {
        return java.time.ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).plusHours(18);
    }

    private static List<String> normalizeGroups(JsonNode node) {
        List<String> groups = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(value -> {
                if (value.isTextual() && !value.asText().isBlank()) groups.add(value.asText().trim());
                else if (value.isObject() && value.hasNonNull("name") && !value.get("name").asText().isBlank()) {
                    groups.add(value.get("name").asText().trim());
                }
            });
        } else if (node != null && node.isTextual() && !node.asText().isBlank()) {
            for (String item : node.asText().split(",")) {
                if (!item.isBlank()) groups.add(item.trim());
            }
        }
        return groups.stream().distinct().toList();
    }

    private static List<String> inferGroups(String text) {
        List<String> groups = new ArrayList<>();
        Matcher matcher = Pattern.compile("(?i)\\b(All-Students|CSE|ECE|EEE|MECH|CIVIL|MBA|BCA)\\b").matcher(text);
        while (matcher.find()) groups.add(matcher.group(1));
        return groups.stream().distinct().toList();
    }

    private static String firstLine(String text) {
        return text.lines().map(String::trim).filter(line -> !line.isBlank()).findFirst()
                .map(line -> line.length() > 120 ? line.substring(0, 120) : line).orElse(null);
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String normalizeType(String type) {
        return type.toLowerCase(Locale.ROOT).startsWith("jp") ? "image/jpeg" : "image/" + type.toLowerCase(Locale.ROOT);
    }

    private static String detectType(byte[] bytes) {
        if (bytes.length >= 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static String extension(String type) {
        return switch (type) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/webp" -> "webp";
            default -> throw new IllegalArgumentException("Unsupported image type");
        };
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing required environment variable " + key);
        return value;
    }
}
