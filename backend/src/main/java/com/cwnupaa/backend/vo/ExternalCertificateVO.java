package com.cwnupaa.backend.vo;

import lombok.Data;

import java.util.List;

/** 外部证书查询接口返回的单张证书。 */
@Data
public class ExternalCertificateVO {
    /** 稳定标识：issued:{issueId}、grant:{grantId} 或 verified:{verifyId}。 */
    private String certificateId;
    /** 数据来源：issued=官方签发的电子证书，verified=审核通过的自主认证奖项。 */
    private String source;
    private String certificateNo;

    /** 查询学生当前实名资料对应的学校、学院、专业和行政班级。 */
    private String universityName;
    private String collegeName;
    private String majorName;
    private String className;

    private String contestLevel;
    private String contestCategory;
    private String contestName;
    private String awardLevel;
    private String firstAdvisor;

    private String studentNames;
    private String studentIds;
    private List<Recipient> recipients;

    /** 证书落款日期（yyyy-MM-dd）。 */
    private String awardDate;
    /** 团队或个人。 */
    private String teamType;
    private String teamName;
    private String remark;

    /** 证书文件类型与文件名；没有文件时为空。 */
    private String fileType;
    private String fileName;
    /** 短期预览/下载链接；没有文件或无法生成时为空。 */
    private String previewUrl;
    private String downloadUrl;

    @Data
    public static class Recipient {
        private String name;
        private String studentId;
        private String universityName;
        private String collegeName;
        private String majorName;
        private String className;
    }
}
