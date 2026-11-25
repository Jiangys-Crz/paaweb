package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.mapper.ExternalAppMapper;
import com.cwnupaa.backend.mapper.OjPlatformMapper;
import com.cwnupaa.backend.mapper.OjPracticeRecordMapper;
import com.cwnupaa.backend.mapper.OjRecentContestMapper;
import com.cwnupaa.backend.mapper.OjUserAccountMapper;
import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import com.cwnupaa.backend.mapper.RatingLogMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.ExternalTrackerService;
import com.cwnupaa.backend.service.TrackerService;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig(ExternalTrackerIntegrationTests.Config.class)
class ExternalTrackerIntegrationTests {
    private static final String BASE = "/external/tracker";

    @Autowired private ExternalAppMapper keys;
    @Autowired private UserMapper users;
    @Autowired private OjPracticeRecordMapper records;
    @Autowired private OjPlatformMapper platforms;
    @Autowired private OjUserAccountMapper ojAccounts;
    @Autowired private OjRecentContestMapper contests;
    @Autowired private RatingCompositionMapper ratingComposition;
    @Autowired private RatingLogMapper ratingLog;
    @Autowired private ExternalTrackerService externalTracker;
    @Autowired private JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var tracker = new TrackerService(ojAccounts, records, platforms, ratingComposition, ratingLog, contests, new RestTemplate());
        mvc = MockMvcBuilders.standaloneSetup(new ExternalTrackerController(keys, users, tracker, externalTracker)).build();
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
                CREATE TABLE external_app (app_id BIGINT PRIMARY KEY, app_key VARCHAR(64), status INTEGER,
                    external_login_enabled BOOLEAN, external_board_enabled BOOLEAN,
                    cp_tracker_read_enabled BOOLEAN DEFAULT FALSE NOT NULL,
                    certificate_read_enabled BOOLEAN DEFAULT FALSE NOT NULL)
                """);
        jdbc.execute("CREATE TABLE users (user_id BIGINT PRIMARY KEY)");
        jdbc.execute("""
                CREATE TABLE oj_user_account (user_id BIGINT PRIMARY KEY REFERENCES users, codeforces_id VARCHAR(100),
                    atcoder_id VARCHAR(100), newcoder_id VARCHAR(100), luogu_id VARCHAR(100), cwnuoj_id VARCHAR(100),
                    luogu_client_id VARCHAR(255))
                """);
        jdbc.execute("CREATE TABLE oj_platform (oj_id BIGINT PRIMARY KEY, oj_name VARCHAR(64), oj_url VARCHAR(255))");
        jdbc.execute("""
                CREATE TABLE oj_practice_record (practice_problem_id BIGINT PRIMARY KEY, user_id BIGINT REFERENCES users,
                    source_id BIGINT REFERENCES oj_platform, problem_id VARCHAR(100), problem_name VARCHAR(200),
                    problem_difficulty VARCHAR(50), problem_tag TEXT, ac_time TIMESTAMP,
                    UNIQUE(user_id, source_id, problem_id))
                """);
        jdbc.execute("""
                INSERT INTO external_app(app_id,app_key,status,external_login_enabled,external_board_enabled,cp_tracker_read_enabled)
                VALUES (1,'tracker-key',1,false,false,true),
                    (2,'other-key',1,true,true,false), (3,'disabled-key',0,false,false,true)
                """);
        jdbc.execute("INSERT INTO users VALUES (7), (8), (10)");
        jdbc.execute("INSERT INTO oj_platform(oj_id,oj_name) VALUES (1,'CodeForces'), (5,'CWNU')");
        jdbc.execute("""
                INSERT INTO oj_practice_record VALUES
                    (1,7,1,'CF123A','Odd % Title','1200','math','2026-09-01 00:00:00'),
                    (2,7,1,'CF123B','Odd Title','N/A','greedy','2026-09-01 12:00:00'),
                    (3,7,5,'P111','School','800','math','2026-09-01 23:59:59.123'),
                    (4,7,5,'P112','Next Day','1800','math','2026-09-02 00:00:00'),
                    (5,10,1,'CF123A','Odd % Title','1200','math','2026-09-01 00:00:00')
                """);
    }

    @Test
    void credentialsMustBeEnabledAndExplicitlyAuthorized() throws Exception {
        mvc.perform(get(BASE + "/7/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/7/dashboard").header("X-API-Key", "unknown-key"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/7/dashboard").header("X-API-Key", "disabled-key"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/7/dashboard").header("X-API-Key", "other-key"))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/7/dashboard").header("X-API-Key", "tracker-key"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.totalSolved").value(4));
        mvc.perform(get(BASE + "/9/dashboard").header("X-API-Key", "tracker-key"))
                .andExpect(status().isNotFound());
        jdbc.update("UPDATE external_app SET cp_tracker_read_enabled=false WHERE app_id=1");
        mvc.perform(get(BASE + "/7/dashboard").header("X-API-Key", "tracker-key"))
                .andExpect(status().isForbidden());
    }

    @Test
    void dashboardIncludesCalendarYearAndAlignedDifficultySeries() throws Exception {
        LocalDateTime recent = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).toLocalDate().atStartOfDay();
        jdbc.update("INSERT INTO oj_practice_record VALUES (6,8,1,'CF321B','New','1200','math',?)", recent);
        jdbc.update("INSERT INTO oj_practice_record VALUES (7,8,1,'CF321C','Old','1200','math',?)", recent.minusYears(2));
        mvc.perform(get(BASE + "/8/dashboard").header("X-API-Key", "tracker-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalSolved").value(2))
                .andExpect(jsonPath("$.data.thisYearSolved").value(1))
                .andExpect(jsonPath("$.data.scope7Days.timeLabels.length()").value(7))
                .andExpect(jsonPath("$.data.scope7Days.timeValues[6]").value(1))
                .andExpect(jsonPath("$.data.scope7Days.timeDifficultyValues[6][2]").value(1));
    }

    @Test
    void submissionSearchUsesOwnUserLiteralFiltersAndLocalDates() throws Exception {
        mvc.perform(post(BASE + "/7/submissions").header("X-API-Key", "tracker-key").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sources":["CodeForces"],"keyword":"%","minDiff":1200,"maxDiff":1200,
                                 "startTime":"2026-09-01","endTime":"2026-09-01","page":1,"size":10}
                                """))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].problemId").value("CF123A"))
                .andExpect(jsonPath("$.data.records[0].difficulty").value(1200))
                .andExpect(jsonPath("$.data.records[0].acTime").value("2026-09-01T00:00:00+08:00"))
                .andExpect(jsonPath("$.data.records[0].problemUrl").value("https://codeforces.com/problemset/problem/123/A"));
    }

    @Test
    void batchCountsAreLeftInclusiveRightExclusiveAndKeepExistingEmptyUsers() throws Exception {
        mvc.perform(post(BASE + "/practice-counts").header("X-API-Key", "tracker-key").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userIds":["7","8","9"],"startAt":"2026-08-31T16:00:00Z","endAt":"2026-09-01T16:00:00Z"}
                                """))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.byUser['7'].CodeForces").value(2))
                .andExpect(jsonPath("$.data.byUser['7'].CWNU").value(1))
                .andExpect(jsonPath("$.data.byUser['8']").isEmpty())
                .andExpect(jsonPath("$.data.byUser['9']").doesNotExist())
                .andExpect(jsonPath("$.data.byUser['10']").doesNotExist());
    }

    @Test
    void ojAccountsReturnOnlyRequestedBindingsWithExplicitNullsForUnboundPlatforms() throws Exception {
        jdbc.update("INSERT INTO users VALUES (?)", Long.MAX_VALUE);
        jdbc.update("INSERT INTO oj_user_account VALUES (?, ?, ?, ?, ?, ?, ?)",
                7L, " cf_user ", "    ", "00042", "luogu_7", "901", "private-cookie");
        jdbc.update("INSERT INTO oj_user_account VALUES (?, ?, ?, ?, ?, ?, ?)",
                Long.MAX_VALUE, "large_id", null, null, null, null, null);

        mvc.perform(post(BASE + "/oj-accounts").header("X-API-Key", "tracker-key").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userIds":["7","7","8","9","9223372036854775807"]}
                                """))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.byUser['7'].cf").value("cf_user"))
                .andExpect(jsonPath("$.data.byUser['7'].at").hasJsonPath())
                .andExpect(jsonPath("$.data.byUser['7'].at").value(nullValue()))
                .andExpect(jsonPath("$.data.byUser['7'].nc").value("00042"))
                .andExpect(jsonPath("$.data.byUser['7'].lg").value("luogu_7"))
                .andExpect(jsonPath("$.data.byUser['7'].cwnuoj").value("901"))
                .andExpect(jsonPath("$.data.byUser['7'].length()").value(5))
                .andExpect(jsonPath("$.data.byUser['8'].length()").value(5))
                .andExpect(jsonPath("$.data.byUser['8'].cf").hasJsonPath())
                .andExpect(jsonPath("$.data.byUser['8'].cf").value(nullValue()))
                .andExpect(jsonPath("$.data.byUser['9']").doesNotExist())
                .andExpect(jsonPath("$.data.byUser['10']").doesNotExist())
                .andExpect(jsonPath("$.data.byUser['9223372036854775807'].cf").value("large_id"));
    }

    @Test
    void ojAccountsRequireAnEnabledTrackerKeyAndValidUserIds() throws Exception {
        String body = "{\"userIds\":[\"7\"]}";
        mvc.perform(post(BASE + "/oj-accounts").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(BASE + "/oj-accounts").header("X-API-Key", "disabled-key")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(BASE + "/oj-accounts").header("X-API-Key", "other-key")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/oj-accounts").header("X-API-Key", "tracker-key")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userIds\":[\"9223372036854775808\"]}"))
                .andExpect(status().isBadRequest());
    }

    @Configuration
    @MapperScan(basePackageClasses = OjPracticeRecordMapper.class)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:external-tracker;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            var pagination = new MybatisPlusInterceptor();
            pagination.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
            factory.setPlugins(pagination);
            return factory.getObject();
        }

        @Bean ExternalTrackerService externalTracker(OjPracticeRecordMapper records, OjPlatformMapper platforms,
                                                       OjUserAccountMapper accounts) {
            return new ExternalTrackerService(records, platforms, accounts);
        }
    }
}
