package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.CertificateIdentityService;
import com.cwnupaa.backend.vo.HonorWallVO;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ProfileHonorWallTests {
    @Test void approvedPersonalAndTeamClaimsUseVerifiedIdentities() throws Exception {
        var datasource = new DriverManagerDataSource("jdbc:h2:mem:profile_honor;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("""
            CREATE TABLE certificate_verify(certificate_verify_id bigint,user_id bigint,status text,create_time timestamp);
            CREATE TABLE certificate_member(certificate_verify_id bigint,user_id bigint,school_name text,student_id text,name text);
            CREATE TABLE users(user_id bigint,account_status text,major_id bigint,real_name text, number_id text);
            CREATE TABLE major(major_id bigint,school_id bigint);
            CREATE TABLE school(school_id bigint,university_id bigint);
            CREATE TABLE university(university_id bigint,university_name text);
            INSERT INTO users VALUES(1,'normal',10,'甲','001'),(2,'normal',10,'乙','002');
            INSERT INTO major VALUES(10,11); INSERT INTO school VALUES(11,12); INSERT INTO university VALUES(12,'测试大学');
            INSERT INTO certificate_verify VALUES(1,1,'approved',null),(2,2,'approved',null),(3,2,'approved',null),(4,2,'pending',null),(5,1,'rejected',null);
            INSERT INTO certificate_member VALUES(1,1,'测试大学','001','甲'),(2,1,'测试大学','001','甲'),(3,1,'其他大学','001','甲'),(4,1,'测试大学','001','甲');
            """);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(datasource);
        var sessionFactory = factory.getObject();
        sessionFactory.getConfiguration().addMapper(CertificateVerifyMapper.class);
        var verify = new SqlSessionTemplate(sessionFactory).getMapper(CertificateVerifyMapper.class);
        assertThat(verify.selectMyHonorWall(1L)).extracting(CertificateVerify::getCertificateVerifyId).containsExactlyInAnyOrder(1L,2L);
    }

    @Test void publishedHonorsFollowCalendarThenConfiguredWeightsDatesAndIdsAcrossAllSources() {
        var controller = new CertificateController();
        var verify = mock(CertificateVerifyMapper.class);
        var grants = mock(CertificateGrantMapper.class);
        var types = mock(CertificateTypeMapper.class);
        var issues = mock(CertificateIssueMapper.class);
        var levels = mock(CertificateLevelMapper.class);
        var terms = mock(TermMapper.class);
        var identities = mock(CertificateIdentityService.class);
        ReflectionTestUtils.setField(controller,"certificateVerifyMapper",verify);
        ReflectionTestUtils.setField(controller,"certificateGrantMapper",grants);
        ReflectionTestUtils.setField(controller,"certificateTypeMapper",types);
        ReflectionTestUtils.setField(controller,"certificateIssueMapper",issues);
        ReflectionTestUtils.setField(controller,"certificateLevelMapper",levels);
        ReflectionTestUtils.setField(controller,"termMapper",terms);
        ReflectionTestUtils.setField(controller,"certificateIdentityService",identities);
        var owner = new Users(); owner.setUserId(1L); owner.setAccountStatus("normal"); owner.setNumberId("001"); owner.setRealName("甲");
        when(identities.verifiedUser(1L)).thenReturn(owner);
        when(identities.schoolName(owner)).thenReturn("测试大学");
        var gold = level(1,"一等奖","一等奖（金奖）",0);
        var other = level(2,"其他奖","其他奖项",70);
        when(levels.selectList(any())).thenReturn(List.of(other,gold));
        var date = LocalDate.of(2026,2,1);
        var older = term(90, "2025-2026-1", date.minusMonths(5), date);
        var latest = term(2, "2025-2026-2", date.plusDays(1), null);
        when(terms.selectList(any())).thenReturn(List.of(latest, older));
        var undated = claim(11,2,null); undated.setTerm(90L);
        var sameWeightAndDate = claim(13,2,null); sameWeightAndDate.setTerm(90L);
        var latestStart = claim(14,1,latest.getStartTime()); latestStart.setTerm(999L);
        var unknown = claim(15,2,null); unknown.setCreateTime(latest.getStartTime().atStartOfDay());
        var beforeCalendar = claim(16,2,older.getStartTime().minusDays(1));
        when(verify.selectMyHonorWall(1L)).thenReturn(List.of(undated, claim(12,2,date), sameWeightAndDate, latestStart, unknown, beforeCalendar));
        var modern = grant(11,1000L,10L);
        var legacy = grant(12,null,10L);
        var revoked = grant(13,1001L,10L);
        var missing = grant(14,1002L,10L);
        var wrong = grant(15,null,10L); wrong.setSchoolName("其他大学");
        when(grants.selectList(any())).thenReturn(List.of(modern,revoked,wrong,missing,legacy));
        var type = new CertificateType(); type.setCertificateTypeId(10L); type.setTypeId(2L); type.setTypeName("程序设计竞赛"); type.setLevelScope("省级"); type.setTime(date.minusDays(1)); type.setTerm(90L);
        when(types.selectBatchIds(any())).thenReturn(List.of(type));
        var issue = new CertificateIssue(); issue.setIssueId(1000L); issue.setAwardName("金奖"); issue.setLevelScope("省级"); issue.setStatus("active"); issue.setIssueDate(date.plusDays(1));
        var withdrawn = new CertificateIssue(); withdrawn.setIssueId(1001L); withdrawn.setStatus("revoked");
        when(issues.selectBatchIds(any())).thenReturn(List.of(issue,withdrawn));
        var wall = controller.getHonorWall(1L).getData();
        assertThat(wall).extracting(HonorWallVO::getId).containsExactly("V-14","V-12","G-12","V-11","V-13","G-11","V-16","V-15");
        assertThat(wall).extracting(HonorWallVO::getTermId).containsExactly(2L,90L,90L,90L,90L,90L,null,null);
        assertThat(wall.getFirst().getTermName()).isEqualTo("2025-2026-2");
        assertThat(wall.getLast().getAwardDate()).isNull();
        var issuedHonor = wall.get(5);
        assertThat(issuedHonor.getSource()).isEqualTo("official");
        assertThat(issuedHonor.getAwardName()).isEqualTo("金奖");
        assertThat(issuedHonor.getLevelType()).isEqualTo("省级");
        assertThat(issuedHonor.getSortWeight()).isZero();
        gold.setSortWeight(100);
        assertThat(controller.getHonorWall(1L).getData()).extracting(HonorWallVO::getId).startsWith("V-14","G-11");
    }

    private static Term term(long id,String name,LocalDate start,LocalDate end) {
        var value = new Term();
        value.setTermId(id); value.setTermName(name); value.setStartTime(start); value.setEndTime(end);
        return value;
    }

    private static CertificateLevel level(long id,String name,String award,int weight) {
        var value = new CertificateLevel();
        value.setLevelId(id); value.setLevelType("省级"); value.setName(name); value.setRankType(award); value.setSortWeight(weight);
        return value;
    }
    private static CertificateVerify claim(long id,long level,LocalDate date) {
        var value = new CertificateVerify();
        value.setCertificateVerifyId(id); value.setLevelId(level); value.setTime(date); value.setEventName("认证比赛");
        return value;
    }
    private static CertificateGrant grant(long id,Long issue,long type) {
        var value = new CertificateGrant();
        value.setCertificateDownloadId(id); value.setIssueId(issue); value.setCertificateTypeId(type); value.setUserId(1L);
        value.setRealName("甲"); value.setSchoolName("测试大学"); value.setUserAccount("001");
        return value;
    }
}
