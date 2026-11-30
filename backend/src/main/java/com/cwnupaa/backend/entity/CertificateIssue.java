package com.cwnupaa.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.apache.ibatis.type.JdbcType;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

@TableName(value = "certificate_issue", autoResultMap = true)
public class CertificateIssue {
    @TableId(type = IdType.AUTO)
    private Long issueId;
    private Long certificateTypeId;
    private Long templateFileId;
    private String certificateNo;
    private Integer certificateKind;
    @TableField("level_scope")
    private String levelScope;
    private String teamName;
    private String awardName;
    @JsonIgnore
    private String awardNameEn;
    @JsonIgnore
    @TableField(value = "custom_fields", jdbcType = JdbcType.VARCHAR, typeHandler = JacksonTypeHandler.class)
    private Map<String, String> customFields;
    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate issueDate;
    private String status;
    private String templateSchemaSnapshot;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime revokedAt;

    public Long getIssueId() { return issueId; }
    public void setIssueId(Long issueId) { this.issueId = issueId; }
    public Long getCertificateTypeId() { return certificateTypeId; }
    public void setCertificateTypeId(Long certificateTypeId) { this.certificateTypeId = certificateTypeId; }
    public Long getTemplateFileId() { return templateFileId; }
    public void setTemplateFileId(Long templateFileId) { this.templateFileId = templateFileId; }
    public String getCertificateNo() { return certificateNo; }
    public void setCertificateNo(String certificateNo) { this.certificateNo = certificateNo; }
    public Integer getCertificateKind() { return certificateKind; }
    public void setCertificateKind(Integer certificateKind) { this.certificateKind = certificateKind; }
    public String getLevelScope() { return levelScope; }
    public void setLevelScope(String levelScope) { this.levelScope = levelScope; }
    public String getTeamName() { return teamName; }
    public void setTeamName(String teamName) { this.teamName = teamName; }
    public String getAwardName() { return awardName; }
    public void setAwardName(String awardName) { this.awardName = awardName; }
    public String getAwardNameEn() { return awardNameEn; }
    public void setAwardNameEn(String awardNameEn) { this.awardNameEn = awardNameEn; }
    public Map<String, String> getCustomFields() { return customFields == null ? Map.of() : customFields; }
    public void setCustomFields(Map<String, String> customFields) { this.customFields = customFields; }
    public LocalDate getIssueDate() { return issueDate; }
    public void setIssueDate(LocalDate issueDate) { this.issueDate = issueDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getTemplateSchemaSnapshot() { return templateSchemaSnapshot; }
    public void setTemplateSchemaSnapshot(String templateSchemaSnapshot) { this.templateSchemaSnapshot = templateSchemaSnapshot; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getRevokedAt() { return revokedAt; }
    public void setRevokedAt(LocalDateTime revokedAt) { this.revokedAt = revokedAt; }
}
