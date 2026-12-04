package com.timelapse.backend.service.ai.analysis;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.ai.admission")
public class AiRequestLimits {

    private int concurrent = 14;
    private int classificationConcurrent = 1;
    private int perUserConcurrent = 2;
    private int requestsPerMinute = 14;
    private int inputTokensPerMinute = 225000;
    private int perUserRequestsPerMinute = 10;
    private int perUserRequestsPerDay = 100;
    private int maxWaiters = 100;

    public int getConcurrent() {
        return concurrent;
    }

    public void setConcurrent(int value) {
        concurrent = value;
    }

    public int getClassificationConcurrent() {
        return classificationConcurrent;
    }

    public void setClassificationConcurrent(int value) {
        classificationConcurrent = value;
    }

    public int getPerUserConcurrent() {
        return perUserConcurrent;
    }

    public void setPerUserConcurrent(int value) {
        perUserConcurrent = value;
    }

    public int getRequestsPerMinute() {
        return requestsPerMinute;
    }

    public void setRequestsPerMinute(int value) {
        requestsPerMinute = value;
    }

    public int getInputTokensPerMinute() {
        return inputTokensPerMinute;
    }

    public void setInputTokensPerMinute(int value) {
        inputTokensPerMinute = value;
    }

    public int getPerUserRequestsPerMinute() {
        return perUserRequestsPerMinute;
    }

    public void setPerUserRequestsPerMinute(int value) {
        perUserRequestsPerMinute = value;
    }

    public int getPerUserRequestsPerDay() {
        return perUserRequestsPerDay;
    }

    public void setPerUserRequestsPerDay(int value) {
        perUserRequestsPerDay = value;
    }

    public int getMaxWaiters() {
        return maxWaiters;
    }

    public void setMaxWaiters(int value) {
        maxWaiters = value;
    }
}
