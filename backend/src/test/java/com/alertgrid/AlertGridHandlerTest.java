package com.alertgrid;

import com.alertgrid.model.Notice;
import com.alertgrid.service.ExtractionService;
import com.alertgrid.service.NoticeRepository;
import com.alertgrid.service.NotificationService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AlertGridHandlerTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final FakeRepository repository = new FakeRepository();
    private final FakeNotifications notifications = new FakeNotifications();
    private final AlertGridHandler handler = new AlertGridHandler(repository, new ExtractionService(), notifications);

    @Test
    void normalizesTrailingSlashOnGetNotices() throws Exception {
        Map<String, Object> response = invoke(Map.of("rawPath", "/notices/", "requestContext",
                Map.of("http", Map.of("method", "GET"))));

        assertEquals(200, response.get("statusCode"));
        assertEquals(1, repository.listCalls);
        assertCors(response);
    }

    @Test
    void filtersCohortIncludingAllStudentsAndSortsByDeadline() throws Exception {
        Notice universal = notice("Universal", "2027-01-19T10:00:00+05:30", "all-students");
        Notice cohort = notice("Cohort", "2027-01-20T10:00:00+05:30", "CSE");
        repository.notices.add(cohort);
        repository.notices.add(universal);
        Map<String, Object> event = Map.of("rawPath", "/notices", "queryStringParameters", Map.of("cohort", "CSE"),
                "requestContext", Map.of("http", Map.of("method", "GET")));

        Map<String, Object> response = invoke(event);
        Map<String, Object> body = MAPPER.readValue((String) response.get("body"), new TypeReference<>() { });
        List<?> notices = (List<?>) body.get("notices");

        assertEquals(2, notices.size());
        assertEquals("Universal", ((Map<?, ?>) notices.get(0)).get("title"));
        assertEquals("Cohort", ((Map<?, ?>) notices.get(1)).get("title"));
        assertCors(response);
    }

    @Test
    void rejectsExtractRequestWithoutTextOrImage() throws Exception {
        Map<String, Object> response = invoke(http("POST", "/extract", "{}"));

        assertEquals(400, response.get("statusCode"));
        assertCors(response);
    }

    @Test
    void rejectsBlankBroadcastTitleAndStudentNameBeforeRepositoryAccess() throws Exception {
        Map<String, Object> response = invoke(http("POST", "/notices",
                "{\"title\":\" \",\"studentName\":\"Organizer\"}"));

        assertEquals(400, response.get("statusCode"));
        assertEquals(0, repository.saveCalls);
        assertCors(response);
    }

    @Test
    void rejectsMissingStudentNameBeforeRepositoryAccess() throws Exception {
        Map<String, Object> response = invoke(http("POST", "/notices",
                "{\"title\":\"A notice\",\"studentName\":\" \"}"));

        assertEquals(400, response.get("statusCode"));
        assertEquals(0, repository.saveCalls);
        assertCors(response);
    }

    @Test
    void rejectsBlankSeenReceiptFieldsBeforeRepositoryAccess() throws Exception {
        Map<String, Object> response = invoke(http("POST", "/notices/seen",
                "{\"noticeId\":\" \",\"studentName\":\"Student\"}"));

        assertEquals(400, response.get("statusCode"));
        assertEquals(0, repository.findCalls);
        assertCors(response);
    }

    @Test
    void createsVerifiedNoticeWithCorsHeaders() throws Exception {
        Map<String, Object> response = invoke(http("POST", "/notices",
                "{\"title\":\"A notice\",\"studentName\":\"Organizer\",\"deadline\":\"2027-01-20T15:30:00+05:30\"}"));

        assertEquals(201, response.get("statusCode"));
        assertEquals(1, repository.saveCalls);
        assertCors(response);
    }

    @Test
    void optionsRespondsWithCorsHeadersAndBase64Flag() throws Exception {
        Map<String, Object> response = invoke(http("OPTIONS", "/notices", ""));

        assertEquals(200, response.get("statusCode"));
        assertEquals(Boolean.FALSE, response.get("isBase64Encoded"));
        assertCors(response);
    }

    @Test
    void unknownRouteReturnsCorsHeaders() throws Exception {
        Map<String, Object> response = invoke(http("GET", "/unknown/", "{}"));

        assertEquals(404, response.get("statusCode"));
        assertCors(response);
    }

    @Test
    void internalErrorsRetainCorsHeaders() throws Exception {
        repository.failList = true;
        Map<String, Object> response = invoke(http("GET", "/notices", "{}"));

        assertEquals(500, response.get("statusCode"));
        assertCors(response);
    }

    private Map<String, Object> invoke(Map<String, Object> event) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        handler.handleRequest(new ByteArrayInputStream(MAPPER.writeValueAsBytes(event)), output, null);
        return MAPPER.readValue(output.toByteArray(), new TypeReference<>() { });
    }

    private static Map<String, Object> http(String method, String path, String body) {
        return Map.of("httpMethod", method, "path", path, "body", body);
    }

    private static Notice notice(String title, String deadline, String group) {
        Notice notice = new Notice();
        notice.setTitle(title);
        notice.setDeadline(deadline);
        notice.setTargetGroups(List.of(group));
        notice.setVerified(true);
        return notice;
    }

    private static void assertCors(Map<String, Object> response) {
        assertEquals(Boolean.FALSE, response.get("isBase64Encoded"));
        Map<?, ?> headers = (Map<?, ?>) response.get("headers");
        assertEquals("*", headers.get("Access-Control-Allow-Origin"));
        assertEquals("Content-Type,Authorization", headers.get("Access-Control-Allow-Headers"));
        assertEquals("GET,POST,PUT,OPTIONS", headers.get("Access-Control-Allow-Methods"));
    }

    private static final class FakeRepository implements NoticeRepository {
        private int listCalls;
        private int findCalls;
        private int saveCalls;
        private boolean failList;
        private final List<Notice> notices = new ArrayList<>();

        @Override public List<Notice> listAll() {
            listCalls++;
            if (failList) throw new IllegalStateException("simulated failure");
            return notices;
        }
        @Override public Optional<Notice> findById(String noticeId) { findCalls++; return Optional.empty(); }
        @Override public Notice save(Notice notice) { saveCalls++; return notice; }
        @Override public Notice update(Notice notice) { return notice; }
        @Override public List<String> addSeen(String noticeId, String studentName) { return List.of(studentName); }
    }

    private static final class FakeNotifications implements NotificationService {
        @Override public void publish(String message) { }
        @Override public void scheduleReminder(Notice notice) { }
    }
}
