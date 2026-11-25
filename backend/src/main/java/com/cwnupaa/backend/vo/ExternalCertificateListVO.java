package com.cwnupaa.backend.vo;

import lombok.Data;

import java.util.List;

/** 按学校 + 学号查询学生全部证书的返回结构。 */
@Data
public class ExternalCertificateListVO {
    /** 该学校 + 学号是否已匹配到官网实名用户。 */
    private boolean registered;
    private String universityName;
    private String studentId;
    /** 已匹配用户时返回其公开的学籍信息；未注册用户为 null。 */
    private Student student;
    private int total;
    private List<ExternalCertificateVO> certificates;

    @Data
    public static class Student {
        private String realName;
        private String studentId;
        private String universityName;
        private String collegeName;
        private String majorName;
        private String className;
    }
}
