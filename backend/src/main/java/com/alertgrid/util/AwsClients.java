package com.alertgrid.util;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.rekognition.RekognitionClient;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;

public final class AwsClients {
    private AwsClients() { }

    private static Region region() {
        String configured = System.getenv("AWS_REGION");
        return Region.of(configured == null || configured.isBlank() ? "us-east-1" : configured);
    }

    public static DynamoDbClient dynamoDb() {
        return DynamoDbHolder.CLIENT;
    }

    public static S3Client s3() {
        return S3Holder.CLIENT;
    }

    public static RekognitionClient rekognition() {
        return RekognitionHolder.CLIENT;
    }

    public static BedrockRuntimeClient bedrock() {
        return BedrockHolder.CLIENT;
    }

    public static SnsClient sns() {
        return SnsHolder.CLIENT;
    }

    public static SchedulerClient scheduler() {
        return SchedulerHolder.CLIENT;
    }

    private static final class DynamoDbHolder {
        private static final DynamoDbClient CLIENT = DynamoDbClient.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    private static final class S3Holder {
        private static final S3Client CLIENT = S3Client.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    private static final class RekognitionHolder {
        private static final RekognitionClient CLIENT = RekognitionClient.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    private static final class BedrockHolder {
        private static final BedrockRuntimeClient CLIENT = BedrockRuntimeClient.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    private static final class SnsHolder {
        private static final SnsClient CLIENT = SnsClient.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    private static final class SchedulerHolder {
        private static final SchedulerClient CLIENT = SchedulerClient.builder().region(region())
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }
}
