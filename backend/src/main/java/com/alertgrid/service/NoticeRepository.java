package com.alertgrid.service;

import com.alertgrid.model.ChangeLog;
import com.alertgrid.model.Notice;
import com.alertgrid.util.AwsClients;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface NoticeRepository {
    static NoticeRepository aws() {
        return new DynamoNoticeRepository();
    }

    List<Notice> listAll();
    Optional<Notice> findById(String noticeId);
    Notice save(Notice notice);
    Notice update(Notice notice);
    List<String> addSeen(String noticeId, String studentName);
}

final class DynamoNoticeRepository implements NoticeRepository {
    private static final String TABLE_NAME = "AlertGridNotices";
    @Override
    public List<Notice> listAll() {
        List<Notice> notices = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanRequest.Builder request = ScanRequest.builder().tableName(TABLE_NAME);
            if (startKey != null && !startKey.isEmpty()) {
                request.exclusiveStartKey(startKey);
            }
            var result = AwsClients.dynamoDb().scan(request.build());
            result.items().forEach(item -> notices.add(fromItem(item)));
            startKey = result.lastEvaluatedKey();
        } while (startKey != null && !startKey.isEmpty());
        return notices;
    }

    @Override
    public Optional<Notice> findById(String noticeId) {
        requireText(noticeId, "noticeId");
        Map<String, AttributeValue> key = Map.of("noticeId", AttributeValue.builder().s(noticeId).build());
        Map<String, AttributeValue> item = AwsClients.dynamoDb().getItem(
                GetItemRequest.builder().tableName(TABLE_NAME).key(key).consistentRead(true).build()).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(fromItem(item));
    }

    @Override
    public Notice save(Notice notice) {
        requireText(notice.getNoticeId(), "noticeId");
        requireText(notice.getTitle(), "title");
        requireText(notice.getStudentName(), "studentName");
        AwsClients.dynamoDb().putItem(PutItemRequest.builder().tableName(TABLE_NAME).item(toItem(notice))
                .conditionExpression("attribute_not_exists(noticeId)").build());
        return notice;
    }

    @Override
    public Notice update(Notice notice) {
        requireText(notice.getNoticeId(), "noticeId");
        requireText(notice.getTitle(), "title");
        requireText(notice.getStudentName(), "studentName");
        Map<String, AttributeValue> values = toItem(notice);
        values.remove("noticeId");
        Map<String, String> names = new HashMap<>();
        StringBuilder expression = new StringBuilder("SET ");
        List<String> assignments = new ArrayList<>();
        values.keySet().forEach(key -> {
            String token = "#f_" + key;
            names.put(token, key);
            assignments.add(token + " = :v_" + key);
        });
        expression.append(String.join(", ", assignments));
        Map<String, AttributeValue> expressionValues = new HashMap<>();
        values.forEach((key, value) -> expressionValues.put(":v_" + key, value));
        AwsClients.dynamoDb().updateItem(UpdateItemRequest.builder().tableName(TABLE_NAME)
                .key(Map.of("noticeId", AttributeValue.builder().s(notice.getNoticeId()).build()))
                .updateExpression(expression.toString()).conditionExpression("attribute_exists(noticeId)")
                .expressionAttributeNames(names).expressionAttributeValues(expressionValues).build());
        return notice;
    }

    @Override
    public List<String> addSeen(String noticeId, String studentName) {
        requireText(noticeId, "noticeId");
        requireText(studentName, "studentName");
        Map<String, AttributeValue> key = Map.of("noticeId", AttributeValue.builder().s(noticeId).build());
        Map<String, AttributeValue> values = Map.of(
                ":empty", AttributeValue.builder().l(List.of()).build(),
                ":person", AttributeValue.builder().l(List.of(AttributeValue.builder().s(studentName).build())).build(),
                ":student", AttributeValue.builder().s(studentName).build());
        try {
            AwsClients.dynamoDb().updateItem(UpdateItemRequest.builder().tableName(TABLE_NAME).key(key)
                    .updateExpression("SET seenBy = list_append(if_not_exists(seenBy, :empty), :person)")
                    .conditionExpression("attribute_exists(noticeId) AND (attribute_not_exists(seenBy) OR NOT contains(seenBy, :student))")
                    .expressionAttributeValues(values).build());
        } catch (ConditionalCheckFailedException e) {
            Optional<Notice> current = findById(noticeId);
            if (current.isEmpty()) {
                throw e;
            }
            return current.get().getSeenBy();
        }
        return findById(noticeId).orElseThrow(() -> new IllegalStateException("Notice disappeared after read receipt update")).getSeenBy();
    }

    private static Map<String, AttributeValue> toItem(Notice notice) {
        Map<String, AttributeValue> item = new HashMap<>();
        put(item, "noticeId", notice.getNoticeId());
        put(item, "title", notice.getTitle());
        put(item, "deadline", notice.getDeadline());
        put(item, "venue", notice.getVenue());
        put(item, "category", notice.getCategory());
        put(item, "actionItem", notice.getActionItem());
        put(item, "studentName", notice.getStudentName());
        put(item, "imageUrl", notice.getImageUrl());
        item.put("confidence", AttributeValue.builder().n(Double.toString(notice.getConfidence())).build());
        item.put("verified", AttributeValue.builder().bool(notice.isVerified()).build());
        item.put("targetGroups", AttributeValue.builder().l(nonNull(notice.getTargetGroups()).stream()
                .map(value -> AttributeValue.builder().s(value).build()).toList()).build());
        item.put("seenBy", AttributeValue.builder().l(nonNull(notice.getSeenBy()).stream()
                .map(value -> AttributeValue.builder().s(value).build()).toList()).build());
        item.put("changeLog", AttributeValue.builder().l(notice.getChangeLog().stream()
                .map(DynamoNoticeRepository::changeLogAttribute).toList()).build());
        return item;
    }

    private static Notice fromItem(Map<String, AttributeValue> item) {
        Notice notice = new Notice();
        notice.setNoticeId(string(item, "noticeId"));
        notice.setTitle(string(item, "title"));
        notice.setDeadline(string(item, "deadline"));
        notice.setVenue(string(item, "venue"));
        notice.setCategory(string(item, "category"));
        notice.setActionItem(string(item, "actionItem"));
        notice.setStudentName(string(item, "studentName"));
        notice.setImageUrl(string(item, "imageUrl"));
        if (item.containsKey("confidence") && !item.get("confidence").n().isBlank()) {
            notice.setConfidence(Double.parseDouble(item.get("confidence").n()));
        }
        notice.setVerified(item.containsKey("verified") && item.get("verified").bool());
        notice.setTargetGroups(listStrings(item.get("targetGroups")));
        notice.setSeenBy(listStrings(item.get("seenBy")));
        AttributeValue changeLog = item.get("changeLog");
        if (changeLog != null && changeLog.l() != null) {
            notice.setChangeLog(changeLog.l().stream().map(DynamoNoticeRepository::changeLogFromAttribute).toList());
        }
        return notice;
    }

    private static AttributeValue changeLogAttribute(ChangeLog change) {
        Map<String, AttributeValue> item = new HashMap<>();
        put(item, "changedAt", change.getChangedAt());
        put(item, "reason", change.getReason());
        put(item, "updatedBy", change.getUpdatedBy());
        Map<String, AttributeValue> changes = new HashMap<>();
        change.getChanges().forEach((field, diff) -> {
            Map<String, AttributeValue> values = new HashMap<>();
            put(values, "previous", diff.get("previous"));
            put(values, "updated", diff.get("updated"));
            changes.put(field, AttributeValue.builder().m(values).build());
        });
        item.put("changes", AttributeValue.builder().m(changes).build());
        return AttributeValue.builder().m(item).build();
    }

    private static ChangeLog changeLogFromAttribute(AttributeValue value) {
        Map<String, AttributeValue> item = value.m() == null ? Map.of() : value.m();
        ChangeLog change = new ChangeLog();
        change.setChangedAt(string(item, "changedAt"));
        change.setReason(string(item, "reason"));
        change.setUpdatedBy(string(item, "updatedBy"));
        Map<String, Map<String, String>> changes = new HashMap<>();
        AttributeValue rawChanges = item.get("changes");
        if (rawChanges != null && rawChanges.m() != null) {
            rawChanges.m().forEach((field, diffValue) -> {
                Map<String, String> diff = new HashMap<>();
                if (diffValue.m() != null) {
                    putString(diff, "previous", string(diffValue.m(), "previous"));
                    putString(diff, "updated", string(diffValue.m(), "updated"));
                }
                changes.put(field, diff);
            });
        }
        change.setChanges(changes);
        return change;
    }

    private static void putString(Map<String, String> values, String key, String value) {
        if (value != null) values.put(key, value);
    }

    private static void put(Map<String, AttributeValue> item, String key, String value) {
        if (value != null && !value.isBlank()) {
            item.put(key, AttributeValue.builder().s(value).build());
        }
    }

    private static String string(Map<String, AttributeValue> item, String key) {
        AttributeValue value = item.get(key);
        return value == null || value.s() == null ? null : value.s();
    }

    private static List<String> listStrings(AttributeValue value) {
        if (value == null || value.l() == null) return new ArrayList<>();
        return value.l().stream().map(AttributeValue::s).filter(v -> v != null && !v.isBlank()).toList();
    }

    private static List<String> nonNull(List<String> values) {
        return values == null ? List.of() : values.stream().filter(v -> v != null && !v.isBlank()).distinct().toList();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
