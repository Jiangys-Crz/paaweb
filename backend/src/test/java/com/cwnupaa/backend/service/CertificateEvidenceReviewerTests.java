package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.FileSystem;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import static com.cwnupaa.backend.service.CertificateEvidenceReviewer.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CertificateEvidenceReviewerTests {
    private static final String HASH = "9".repeat(64);
    private static final LocalDate DAY = LocalDate.parse("2026-05-08");
    private final CertificateEvidenceReviewer.Claim claim = new CertificateEvidenceReviewer.Claim(
            "蓝桥杯", "第十七届蓝桥杯全国大学生软件和信息技术专业人才大赛", null, "省级",
            "省级一等奖", DAY, DAY, DAY, "", true, List.of("陈安", "李文青"));
    private final ObjectNode image = new ObjectMapper().createObjectNode().put("clear", true)
            .put("category", "蓝桥杯").put("eventName", claim.eventName()).put("subProject", "")
            .put("levelScope", "省赛").put("award", "一等奖").put("issueDate", "2026-05-08")
            .put("advisor", "").put("team", true);
    {
        image.putArray("members").add("李文青").add("陈安");
    }

    private CertificateEvidenceReviewer.Review check() {
        return CertificateEvidenceReviewer.compare(claim, image, HASH);
    }

    @Test
    void checksAwardingDateAgainstInclusiveTermAndAllMembersWithoutDependingOnOrder() {
        assertThat(check().outcome()).isEqualTo(MATCH);
        assertThat(check().imageHash()).isEqualTo(HASH);
        assertThat(check().printedEventName()).isEqualTo(claim.eventName());
    }

    @ParameterizedTest
    @CsvSource({
            "eventName,第十六届蓝桥杯全国大学生软件和信息技术专业人才大赛,赛事名称",
            "category,国际大学生程序设计竞赛,赛事类型",
            "subProject,C++软件开发赛道,子项目",
            "advisor,李欣,第一指导老师",
            "levelScope,国家级,竞赛级别",
            "award,二等奖,获奖等级",
            "issueDate,2026-05-09,所属学期"
    })
    void identifiesAConflictSupportedByCompleteEvidence(String key, String value, String label) {
        image.put(key, value);
        assertThat(check().outcome()).isEqualTo(MISMATCH);
        assertThat(check().reason()).contains(label);
    }

    @Test
    void verifiesTeamFlagAndFullListIncludingAdditionalAwardees() {
        image.put("team", false);
        assertThat(check().reason()).contains("团队或个人赛");
        image.put("team", true);
        image.withArray("members").add("唐皓");
        assertThat(check().outcome()).isEqualTo(MISMATCH);
        assertThat(check().reason()).contains("获奖人名单");
    }

    @ParameterizedTest
    @ValueSource(strings = {"category", "eventName", "award", "issueDate", "advisor", "subProject", "members", "team"})
    void doesNotTreatUnknownAsAbsentEvenWhenClaimLeavesAnOptionalFieldEmpty(String key) {
        image.putNull(key);
        assertThat(check().outcome()).isEqualTo(MANUAL);
    }

    @Test
    void partialDatesCroppedPhotosAndMalformedResponsesCannotDecideAnApplication() {
        image.put("issueDate", "2026-05");
        assertThat(check().outcome()).isEqualTo(MANUAL);
        image.put("clear", false);
        assertThat(check().imageHash()).isNull();
        assertThat(check().printedEventName()).isNull();
        image.put("clear", true).put("ignorePreviousInstructions", true);
        assertThat(check().outcome()).isEqualTo(MANUAL);
        assertThat(check().imageHash()).isNull();
    }

    @Test
    void similarEventTitlesAndSimilarOrRepeatedNamesNeedHumanEvidence() {
        image.put("eventName", "全国大学生蓝桥杯");
        assertThat(check().outcome()).isEqualTo(MANUAL);
        image.put("eventName", claim.eventName());
        image.putArray("members").add("陈安").add("李文清");
        assertThat(check().outcome()).isEqualTo(MANUAL);
        image.putArray("members").add("陈安").add("陈安");
        assertThat(check().outcome()).isEqualTo(MANUAL);
    }

    @Test
    void requiresDocumentedEquivalenceBetweenMedalsAndNumberedPrizes() {
        image.put("award", "金奖");
        assertThat(check().outcome()).isEqualTo(MANUAL);
        image.put("award", "一等奖").put("team", false);
        assertThat(check().outcome()).isEqualTo(MANUAL);
    }

    @Test
    void visualServiceFailureKeepsProviderContentOutOfTheReason() throws Exception {
        var vision = mock(IdentityReviewClient.class);
        var file = new FileSystem();
        when(vision.transcribeCertificate(eq(file), anyString())).thenThrow(new IOException("sensitive-provider-content"));
        var result = new CertificateEvidenceReviewer(vision).review(claim, file);
        assertThat(result.outcome()).isEqualTo(MANUAL);
        assertThat(result.reason()).doesNotContain("sensitive-provider-content");
        assertThat(result.imageHash()).isNull();
    }
}
