package com.alertgrid.service;

import com.alertgrid.model.Notice;
import com.alertgrid.util.AwsClients;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindow;
import software.amazon.awssdk.services.scheduler.model.GetScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.ScheduleState;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.Target;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleRequest;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;

public interface NotificationService {
    static NotificationService aws() {
        return new AwsNotificationService();
    }

    void publish(String message);
    void scheduleReminder(Notice notice);
}

final class AwsNotificationService implements NotificationService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter SCHEDULE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC);

    @Override
    public void publish(String message) {
        String topicArn = requiredEnv("SNS_TOPIC_ARN");
        AwsClients.sns().publish(PublishRequest.builder().topicArn(topicArn).message(message).build());
    }

    @Override
    public void scheduleReminder(Notice notice) {
        String functionArn = requiredEnv("AWS_LAMBDA_FUNCTION_ARN");
        String roleArn = requiredEnv("SCHEDULER_ROLE_ARN");
        Instant deadline = OffsetDateTime.parse(notice.getDeadline()).toInstant();
        Instant minimum = Instant.now().plusSeconds(120);
        Instant scheduledAt = deadline.minusSeconds(3600).isAfter(minimum) ? deadline.minusSeconds(3600) : minimum;
        String scheduleName = ("alertgrid-" + notice.getNoticeId()).replaceAll("[^A-Za-z0-9._-]", "-");
        String input;
        try {
            input = MAPPER.writeValueAsString(Map.of("source", "alertgrid.scheduler", "noticeId", notice.getNoticeId()));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to serialize reminder payload", e);
        }
        Target target = Target.builder().arn(functionArn).roleArn(roleArn).input(input).build();
        var client = AwsClients.scheduler();
        var current = UpdateScheduleRequest.builder().name(scheduleName).scheduleExpression("at(" + SCHEDULE_FORMAT.format(scheduledAt) + ")")
                .scheduleExpressionTimezone("UTC").state(ScheduleState.ENABLED)
                .flexibleTimeWindow(FlexibleTimeWindow.builder().mode("OFF").build())
                .actionAfterCompletion(ActionAfterCompletion.DELETE).target(target);
        try {
            client.getSchedule(GetScheduleRequest.builder().name(scheduleName).build());
            client.updateSchedule(current.build());
        } catch (ResourceNotFoundException e) {
            client.createSchedule(CreateScheduleRequest.builder().name(scheduleName)
                    .scheduleExpression("at(" + SCHEDULE_FORMAT.format(scheduledAt) + ")")
                    .scheduleExpressionTimezone("UTC").state(ScheduleState.ENABLED)
                    .flexibleTimeWindow(FlexibleTimeWindow.builder().mode("OFF").build())
                    .actionAfterCompletion(ActionAfterCompletion.DELETE).target(target).build());
        }
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable " + key);
        }
        return value;
    }
}
