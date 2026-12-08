package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.SchoolAdminApplication;
import com.cwnupaa.backend.mapper.MajorMapper;
import com.cwnupaa.backend.mapper.SchoolAdminApplicationMapper;
import com.cwnupaa.backend.mapper.SchoolCertificateMapper;
import com.cwnupaa.backend.mapper.SchoolMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.SchoolAdminScope;
import com.cwnupaa.backend.vo.SchoolCertificateRow;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(SchoolCertificateAuthorizationTests.Config.class)
class SchoolCertificateAuthorizationTests {
    @Autowired private SchoolCertificateMapper certificates;
    @Autowired private DataSource dataSource;
    private SchoolCertificateController controller;
    private SchoolAdminApplicationMapper applications;

    @BeforeEach
    void setUp() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
                CREATE TABLE certificate_issue (issue_id BIGINT, certificate_type_id BIGINT, award_name VARCHAR,
                    award_name_en VARCHAR, issue_date DATE, certificate_no VARCHAR, status VARCHAR);
                CREATE TABLE certificate_issue_member (issue_member_id BIGINT, issue_id BIGINT, member_name VARCHAR,
                    student_id VARCHAR, school_name VARCHAR);
                CREATE TABLE certificate_type (certificate_type_id BIGINT, type_name VARCHAR, type_id BIGINT, time TIMESTAMP);
                CREATE TABLE certificate_level (level_id BIGINT, name VARCHAR, rank_type VARCHAR);
                CREATE TABLE certificate_grant (certificate_download_id BIGINT, certificate_type_id BIGINT, user_id BIGINT,
                    real_name VARCHAR, user_account VARCHAR, create_time TIMESTAMP, issue_id BIGINT, school_name VARCHAR);
                CREATE TABLE users (user_id BIGINT, real_name VARCHAR, number_id VARCHAR);
                CREATE TABLE certificate_verify (certificate_verify_id BIGINT, level_id BIGINT, event_name VARCHAR,
                    time DATE, create_time TIMESTAMP, status VARCHAR);
                CREATE TABLE certificate_member (member_id BIGINT, certificate_verify_id BIGINT, name VARCHAR,
                    student_id VARCHAR, school_name VARCHAR);
                CREATE TABLE university (university_id BIGINT, university_name VARCHAR, certificate_scope_name VARCHAR);
                """);
        jdbc.execute("""
                INSERT INTO university VALUES (2, '他校', '本校');
                INSERT INTO certificate_level VALUES (1, '省级一等奖', '一等奖');
                INSERT INTO certificate_type VALUES (1, '程序设计赛', 1, TIMESTAMP '2026-10-01 00:00:00');
                INSERT INTO certificate_issue VALUES
                    (1, 1, '一等奖', 'First Prize', DATE '2026-10-01', 'A-123', 'active'),
                    (2, 1, '二等奖', NULL, DATE '2026-09-01', 'A-124', 'revoked');
                INSERT INTO certificate_issue_member VALUES
                    (1, 1, '校内张三', '001', '本校'), (2, 1, '校外李四', '001', '他校'),
                    (3, 2, '已撤回', '002', '本校');
                INSERT INTO certificate_grant VALUES
                    (1, 1, NULL, '历史赵六', '004', CURRENT_TIMESTAMP, NULL, '本校'),
                    (2, 1, NULL, '归属不明', '005', CURRENT_TIMESTAMP, NULL, NULL),
                    (3, 1, NULL, '重复新证', '001', CURRENT_TIMESTAMP, 1, '本校');
                INSERT INTO certificate_verify VALUES
                    (1, 1, '算法赛事', DATE '2026-08-01', CURRENT_TIMESTAMP, 'approved'),
                    (2, 1, '待审赛事', DATE '2026-08-02', CURRENT_TIMESTAMP, 'pending');
                INSERT INTO certificate_member VALUES
                    (1, 1, '认证王五', '003', ' 本校 '), (2, 1, '校外周七', '003', '他校'),
                    (3, 2, '待审用户', '006', '本校');
                """);

        applications = mock(SchoolAdminApplicationMapper.class);
        var approved = new SchoolAdminApplication();
        approved.setUniversityId(2L);
        when(applications.selectOne(any())).thenReturn(approved);
        var scope = new SchoolAdminScope(applications, mock(UserMapper.class), mock(MajorMapper.class), mock(SchoolMapper.class));
        controller = new SchoolCertificateController(scope, certificates);
    }

    @Test
    void onlyProjectsApprovedAndActiveRecipientsFromAssignedSchool() {
        var request = request("school_admin", "normal");
        var data = controller.list(1, 2, null, request).getData();
        assertThat(data.getTotal()).isEqualTo(3);
        assertThat(data.getRecords()).extracting(SchoolCertificateRow::source).containsExactly("issued", "legacy");
        assertThat(data.getRecords()).extracting(SchoolCertificateRow::memberName).containsExactly("校内张三", "历史赵六");
        assertThat(controller.list(2, 2, null, request).getData().getRecords())
                .extracting(SchoolCertificateRow::memberName).containsExactly("认证王五");
        assertThat(controller.list(1, 15, "first prize", request).getData().getRecords())
                .extracting(SchoolCertificateRow::certificateNo).containsExactly("A-123");
        assertThat(controller.list(1, 15, "校外", request).getData().getTotal()).isZero();
    }

    @Test
    void blocksWebsiteAdminsAndAbnormalSchoolAccountsBeforeSchoolLookup() {
        assertThat(controller.list(1, 15, null, request("stu_admin", "normal")).getCode()).isEqualTo(403);
        assertThat(controller.list(1, 15, null, request("school_admin", "banned")).getCode()).isEqualTo(403);
        verifyNoInteractions(applications);
    }

    private MockHttpServletRequest request(String role, String status) {
        var user = new UserProfileVO();
        user.setUserId(20L);
        user.setRole(role);
        user.setAccountStatus(status);
        var request = new MockHttpServletRequest();
        request.setAttribute("user", user);
        return request;
    }

    @Configuration
    @MapperScan(basePackageClasses = SchoolCertificateMapper.class)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(
                    "jdbc:h2:mem:school_certificate_scope;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            var interceptor = new MybatisPlusInterceptor();
            interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.H2));
            factory.setPlugins(interceptor);
            return factory.getObject();
        }
    }
}
