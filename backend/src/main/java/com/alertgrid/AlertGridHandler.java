package com.alertgrid;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.alertgrid.model.ChangeLog;
import com.alertgrid.model.Notice;
import com.alertgrid.service.ExtractionService;
import com.alertgrid.service.NoticeRepository;
import com.alertgrid.service.NotificationService;
import com.alertgrid.util.HttpResponseBuilder;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AlertGridHandler implements RequestStreamHandler {
    private static final Logger LOGGER = Logger.getLogger(AlertGridHandler.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final NoticeRepository repository;
    private final ExtractionService extractionService;
    private final NotificationService notificationService;

    public AlertGridHandler() {
        this(NoticeRepository.aws(), new ExtractionService(), NotificationService.aws());
    }

    public AlertGridHandler(NoticeRepository repository, ExtractionService extractionService,
                            NotificationService notificationService) {
        this.repository = java.util.Objects.requireNonNull(repository);
        this.extractionService = java.util.Objects.requireNonNull(extractionService);
        this.notificationService = java.util.Objects.requireNonNull(notificationService);
    }

    @Override
    public void handleRequest(InputStream input, OutputStream output, Context context) throws IOException {
        Map<String, Object> event;
        try {
            event = MAPPER.readValue(input, new TypeReference<>() { });
        } catch (IOException e) {
            write(output, HttpResponseBuilder.build(400, Map.of("error", "Request must be valid JSON")));
            return;
        }
        if (event == null) {
            write(output, HttpResponseBuilder.build(400, Map.of("error", "Request must be a JSON object")));
            return;
        }

        try {
            Map<String, Object> response = isSchedulerEvent(event)
                    ? handleSchedulerEvent(event)
                    : handleHttpEvent(event);
            write(output, response);
        } catch (BadRequestException | IllegalArgumentException e) {
            write(output, HttpResponseBuilder.build(400, Map.of("error", safeMessage(e))));
        } catch (NoticeNotFoundException e) {
            write(output, HttpResponseBuilder.build(404, Map.of("error", e.getMessage())));
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "AlertGrid request failed", e);
            write(output, HttpResponseBuilder.build(500, Map.of("error", "Internal server error")));
        }
    }

    private Map<String, Object> handleHttpEvent(Map<String, Object> event) throws Exception {
        String path = text(event.get("rawPath"));
        if (path == null) path = text(event.get("path"));
        if (path == null) path = "/";
        path = path.replaceAll("/+$", "");
        String method = text(event.get("httpMethod"));
        if (method == null) {
            Map<String, Object> context = object(event.get("requestContext"));
            Map<String, Object> http = object(context.get("http"));
            method = text(http.get("method"));
        }
        method = method == null ? "" : method.toUpperCase();
        if ("OPTIONS".equals(method)) {
            return HttpResponseBuilder.build(200, Map.of("message", "OK"));
        }

        Map<String, String> query = stringMap(event.get("queryStringParameters"));
        Map<String, Object> body = readBody(event);
        if ("GET".equals(method) && "/notices".equals(path)) {
            return listNotices(query.get("cohort"));
        }
        if ("POST".equals(method) && "/extract".equals(path)) {
            String text = text(body.get("text"));
            String imageBase64 = text(body.get("imageBase64"));
            if (isBlank(text) && isBlank(imageBase64)) {
                throw new BadRequestException("At least one of text or imageBase64 is required");
            }
            Notice draft = extractionService.extract(text, imageBase64);
            return HttpResponseBuilder.build(200, Map.of("draft", draft));
        }
        if ("POST".equals(method) && "/notices".equals(path)) {
            return createNotice(body);
        }
        if ("POST".equals(method) && "/notices/change".equals(path)) {
            return changeNotice(body);
        }
        if ("POST".equals(method) && "/notices/seen".equals(path)) {
            return markSeen(body);
        }
        return HttpResponseBuilder.build(404, Map.of("error", "Route not found"));
    }

    private Map<String, Object> listNotices(String cohort) {
        List<Notice> notices = repository.listAll().stream().filter(Notice::isVerified)
                .filter(notice -> isBlank(cohort) || notice.getTargetGroups().stream()
                        .anyMatch(group -> group.equalsIgnoreCase("All-Students"))
                        || notice.getTargetGroups().stream().anyMatch(group -> group.equalsIgnoreCase(cohort)))
                .sorted(Comparator.comparing(notice -> parseInstant(notice.getDeadline())))
                .toList();
        return HttpResponseBuilder.build(200, Map.of("notices", notices));
    }

    private Map<String, Object> createNotice(Map<String, Object> body) {
        Notice notice;
        try {
            notice = MAPPER.convertValue(body, Notice.class);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Notice payload is invalid");
        }
        requireText(notice.getTitle(), "title");
        requireText(notice.getStudentName(), "studentName");
        notice.setTitle(notice.getTitle().trim());
        notice.setStudentName(notice.getStudentName().trim());
        notice.setConfidence(Double.isFinite(notice.getConfidence())
                ? Math.max(0, Math.min(1, notice.getConfidence())) : 0.65);
        notice.setNoticeId("NTC-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase());
        notice.setDeadline(normalizeDeadline(notice.getDeadline()));
        notice.setCategory(nonBlank(notice.getCategory(), "General"));
        notice.setVenue(nonBlank(notice.getVenue(), "To be confirmed"));
        notice.setTargetGroups(notice.getTargetGroups());
        notice.setSeenBy(new ArrayList<>());
        notice.setChangeLog(new ArrayList<>());
        notice.setVerified(true);
        repository.save(notice);
        notificationService.publish("New notice: " + notice.getTitle() + "\nDeadline: " + notice.getDeadline()
                + "\nVenue: " + notice.getVenue());
        notificationService.scheduleReminder(notice);
        return HttpResponseBuilder.build(201, Map.of("notice", notice));
    }

    private Map<String, Object> changeNotice(Map<String, Object> body) {
        String noticeId = text(body.get("noticeId"));
        requireText(noticeId, "noticeId");
        String updatedBy = text(body.get("updatedBy"));
        requireText(updatedBy, "updatedBy");
        updatedBy = updatedBy.trim();
        String reason = nonBlank(text(body.get("reason")), "Notice details changed");
        String newDeadlineValue = text(body.get("newDeadline"));
        String newVenueValue = text(body.get("newVenue"));
        if (!isBlank(newVenueValue)) newVenueValue = newVenueValue.trim();
        if (isBlank(newDeadlineValue) && isBlank(newVenueValue)) {
            throw new BadRequestException("At least one of newDeadline or newVenue is required");
        }
        Notice notice = repository.findById(noticeId).orElseThrow(() -> new NoticeNotFoundException(noticeId));
        ChangeLog change = new ChangeLog();
        change.setChangedAt(OffsetDateTime.now(ZoneId.of("Asia/Kolkata")).toString());
        change.setReason(reason);
        change.setUpdatedBy(updatedBy);
        Map<String, Map<String, String>> changes = new LinkedHashMap<>();
        boolean deadlineChanged = false;
        if (!isBlank(newDeadlineValue)) {
            String normalized = normalizeDeadline(newDeadlineValue);
            if (!normalized.equals(notice.getDeadline())) {
                changes.put("deadline", Map.of("previous", nonBlank(notice.getDeadline(), "Not set"),
                        "updated", normalized));
                notice.setDeadline(normalized);
                deadlineChanged = true;
            }
        }
        if (!isBlank(newVenueValue) && !newVenueValue.equals(notice.getVenue())) {
            changes.put("venue", Map.of("previous", nonBlank(notice.getVenue(), "Not set"), "updated", newVenueValue));
            notice.setVenue(newVenueValue);
        }
        change.setChanges(changes);
        notice.getChangeLog().add(change);
        notice.setSeenBy(new ArrayList<>(List.of(updatedBy)));
        repository.update(notice);
        if (deadlineChanged) notificationService.scheduleReminder(notice);
        notificationService.publish("[URGENT CHANGE] " + notice.getTitle() + "\nReason: " + reason
                + "\nDeadline: " + notice.getDeadline() + "\nVenue: " + notice.getVenue());
        return HttpResponseBuilder.build(200, Map.of("notice", notice));
    }

    private Map<String, Object> markSeen(Map<String, Object> body) {
        String noticeId = text(body.get("noticeId"));
        String studentName = text(body.get("studentName"));
        requireText(noticeId, "noticeId");
        requireText(studentName, "studentName");
        noticeId = noticeId.trim();
        studentName = studentName.trim();
        if (repository.findById(noticeId).isEmpty()) throw new NoticeNotFoundException(noticeId);
        List<String> seenBy = repository.addSeen(noticeId, studentName);
        return HttpResponseBuilder.build(200, Map.of("noticeId", noticeId, "seenBy", seenBy));
    }

    private Map<String, Object> handleSchedulerEvent(Map<String, Object> event) {
        Map<String, Object> detail = object(event.get("detail"));
        String noticeId = nonBlank(text(detail.get("noticeId")), text(event.get("noticeId")));
        requireText(noticeId, "noticeId");
        Notice notice = repository.findById(noticeId).orElseThrow(() -> new NoticeNotFoundException(noticeId));
        notificationService.publish("[DEADLINE REMINDER] " + notice.getTitle() + "\nDeadline: "
                + notice.getDeadline() + "\nVenue: " + notice.getVenue());
        return HttpResponseBuilder.build(200, Map.of("message", "Reminder published", "noticeId", noticeId));
    }

    private static Map<String, Object> readBody(Map<String, Object> event) {
        Object raw = event.get("body");
        if (raw == null) return new LinkedHashMap<>();
        String body = String.valueOf(raw);
        if (Boolean.TRUE.equals(event.get("isBase64Encoded"))) {
            try {
                body = new String(java.util.Base64.getDecoder().decode(body), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Request body has invalid base64 encoding");
            }
        }
        try {
            Map<String, Object> parsed = MAPPER.readValue(body, new TypeReference<>() { });
            if (parsed == null) throw new BadRequestException("Request body must be a JSON object");
            return parsed;
        } catch (IOException e) {
            throw new BadRequestException("Request body must be valid JSON");
        }
    }

    private static boolean isSchedulerEvent(Map<String, Object> event) {
        return "alertgrid.scheduler".equals(text(event.get("source")));
    }

    private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> {
            if (key instanceof String stringKey) result.put(stringKey, item);
        });
        return result;
    }

    private static Map<String, String> stringMap(Object value) {
        Map<String, String> result = new LinkedHashMap<>();
        object(value).forEach((key, item) -> {
            if (item != null) result.put(key, String.valueOf(item));
        });
        return result;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String normalizeDeadline(String value) {
        if (isBlank(value)) {
            return OffsetDateTime.now(ZoneId.of("Asia/Kolkata")).plusHours(18).toString();
        }
        try {
            return OffsetDateTime.parse(value.trim()).toString();
        } catch (Exception e) {
            try {
                return java.time.LocalDateTime.parse(value.trim()).atZone(ZoneId.of("Asia/Kolkata")).toOffsetDateTime().toString();
            } catch (Exception invalid) {
                throw new BadRequestException("deadline must be an ISO-8601 date-time");
            }
        }
    }

    private static Instant parseInstant(String value) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (Exception e) {
            return Instant.MAX;
        }
    }

    private static String safeMessage(Exception exception) {
        return isBlank(exception.getMessage()) ? "Invalid request" : exception.getMessage();
    }

    private static String nonBlank(String value, String fallback) {
        return isBlank(value) ? fallback : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void requireText(String value, String field) {
        if (isBlank(value)) throw new BadRequestException(field + " must not be blank");
    }

    private static void write(OutputStream output, Map<String, Object> response) throws IOException {
        output.write(MAPPER.writeValueAsBytes(response));
    }

    private static final class BadRequestException extends RuntimeException {
        private BadRequestException(String message) { super(message); }
    }

    private static final class NoticeNotFoundException extends RuntimeException {
        private NoticeNotFoundException(String noticeId) { super("Notice not found: " + noticeId); }
    }
}
