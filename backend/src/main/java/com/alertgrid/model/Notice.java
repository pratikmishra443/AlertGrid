package com.alertgrid.model;

import java.util.ArrayList;
import java.util.List;

public class Notice {
    private String noticeId;
    private String title;
    private String deadline;
    private String venue;
    private String category;
    private List<String> targetGroups = new ArrayList<>();
    private String actionItem;
    private double confidence;
    private String studentName;
    private boolean verified;
    private List<String> seenBy = new ArrayList<>();
    private List<ChangeLog> changeLog = new ArrayList<>();
    private String imageUrl;

    public String getNoticeId() { return noticeId; }
    public void setNoticeId(String noticeId) { this.noticeId = noticeId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDeadline() { return deadline; }
    public void setDeadline(String deadline) { this.deadline = deadline; }
    public String getVenue() { return venue; }
    public void setVenue(String venue) { this.venue = venue; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public List<String> getTargetGroups() { return targetGroups; }
    public void setTargetGroups(List<String> targetGroups) {
        this.targetGroups = targetGroups == null ? new ArrayList<>() : new ArrayList<>(targetGroups.stream()
                .filter(group -> group != null && !group.isBlank()).map(String::trim).distinct().toList());
    }
    public String getActionItem() { return actionItem; }
    public void setActionItem(String actionItem) { this.actionItem = actionItem; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
    public String getStudentName() { return studentName; }
    public void setStudentName(String studentName) { this.studentName = studentName; }
    public boolean isVerified() { return verified; }
    public void setVerified(boolean verified) { this.verified = verified; }
    public List<String> getSeenBy() { return seenBy; }
    public void setSeenBy(List<String> seenBy) {
        this.seenBy = seenBy == null ? new ArrayList<>() : new ArrayList<>(seenBy);
    }
    public List<ChangeLog> getChangeLog() { return changeLog; }
    public void setChangeLog(List<ChangeLog> changeLog) {
        this.changeLog = changeLog == null ? new ArrayList<>() : new ArrayList<>(changeLog);
    }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
}
