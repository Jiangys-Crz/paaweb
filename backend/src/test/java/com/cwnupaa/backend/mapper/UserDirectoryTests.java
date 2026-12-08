package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.utils.UserDirectory;
import com.cwnupaa.backend.vo.UserSearchVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserDirectoryTests {
    @Test void usesLiteralFragmentsOfNameOrNumberAndPrioritizesExactMatches() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("""
                CREATE TABLE users(user_id bigint primary key, real_name varchar, user_name varchar, number_id varchar,
                                   account_status varchar, avatar_file_id bigint, avatar_source varchar)
                """);
        db.execute("""
                INSERT INTO users VALUES
                 (1,'陈明','小光','XC202612','normal',9,'upload'), (2,'陈明','小江','2026','normal',null,'qq'),
                 (3,'张明','小陈','202689','normal',null,null), (4,'陈名','保留','2026','banned',null,null),
                 (5,'A_50%!','别名','123','normal',null,null)
                """);
        var config = new MybatisConfiguration();
        config.addMapper(UserMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(true)) {
            var mapper = session.getMapper(UserMapper.class);
            assertThat(UserDirectory.search(mapper, "  陈  ", 20)).extracting(UserSearchVO::getUserId).containsExactly(1L, 2L);
            var exactFirst = UserDirectory.search(mapper, "2026", 2);
            assertThat(exactFirst).extracting(UserSearchVO::getUserId).containsExactly(2L, 3L);
            assertThat(exactFirst.getFirst().getRealName()).isEqualTo("陈明");
            assertThat(exactFirst.getFirst().getAvatarUrl()).isEqualTo("/api/user/qq-avatar/2");
            var json = new ObjectMapper().valueToTree(exactFirst.getFirst());
            assertThat(json.has("numberId")).isFalse();
            assertThat(UserDirectory.search(mapper, "小光", 20)).isEmpty();
            assertThat(UserDirectory.search(mapper, " ", 20)).isEmpty();
            for (String fragment : new String[]{"a_", "%", "!"}) {
                assertThat(UserDirectory.search(mapper, fragment, 20)).extracting(UserSearchVO::getUserId).containsExactly(5L);
                QueryWrapper<Users> restricted = new QueryWrapper<Users>().select("user_id").eq("account_status", "normal");
                UserDirectory.match(restricted, fragment);
                assertThat(mapper.selectList(restricted)).extracting(Users::getUserId).containsExactly(5L);
            }
        }
    }
}
