package com.alertgrid.model;

import java.util.LinkedHashMap;
import java.util.Map;

public class ChangeLog {
    private String changedAt;
    private String reason;
    private String updatedBy;
    private Map<String, Map<String, String>> changes = new LinkedHashMap<>();

    public String getChangedAt() {
        return changedAt;
    }

    public void setChangedAt(String changedAt) {
        this.changedAt = changedAt;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public Map<String, Map<String, String>> getChanges() {
        return changes;
    }

    public void setChanges(Map<String, Map<String, String>> changes) {
        this.changes = changes == null ? new LinkedHashMap<>() : changes;
    }
}
