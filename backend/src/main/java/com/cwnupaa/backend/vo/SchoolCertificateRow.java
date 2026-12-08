package com.cwnupaa.backend.vo;

import java.time.LocalDate;

public record SchoolCertificateRow(String rowKey, String source, String competitionName, String awardName,
                                   String awardNameEn, String memberName, String studentId, LocalDate issueDate,
                                   String certificateNo) {
}
