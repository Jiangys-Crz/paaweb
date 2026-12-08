package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The production PostgreSQL projections use LATERAL and DISTINCT ON. All fixture tables are connection-local. */
@EnabledIfSystemProperty(named = "balloon.test.jdbc", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres")
class BoardBalloonDeliveryTests {
    private SingleConnectionDataSource source;
    private JdbcTemplate db;
    private BoardBalloonService balloons;

    @BeforeEach void setUp() {
        source = new SingleConnectionDataSource(System.getProperty("balloon.test.jdbc"),
                System.getProperty("balloon.test.user", "postgres"), System.getProperty("balloon.test.password", ""), true);
        db = new JdbcTemplate(source);
        db.execute("""
                CREATE TEMP TABLE event (event_id bigint primary key, is_team int, event_start timestamp, event_end timestamp);
                CREATE TEMP TABLE external_board (board_id bigint primary key, event_id bigint, actual_start_time timestamp, actual_end_time timestamp);
                CREATE TEMP TABLE event_problem (relation_id bigint primary key, board_id bigint, active boolean, display_id text, problem text, source_color text);
                CREATE TEMP TABLE submit_record (submit_record_id bigint primary key, board_id bigint, event_id bigint,
                    signup_team_id bigint, user_id bigint, external_participant_id bigint, external_member_id bigint,
                    problem_relation_id bigint, problem_id text, result text, submit_time timestamp default '2026-12-01 12:00:00');
                CREATE TEMP TABLE signup_team (signup_id bigint primary key, event_id bigint, status text, team_name text, seat_number text);
                CREATE TEMP TABLE signup_team_detail (detail_id bigint primary key, signup_team_id bigint, user_id bigint, member_order int, seat_number text);
                CREATE TEMP TABLE signup_personal (signup_id bigint primary key, event_id bigint, status text, user_id bigint, seat_number text);
                CREATE TEMP TABLE users (user_id bigint primary key, real_name text, major_id bigint);
                CREATE TEMP TABLE major (major_id bigint primary key, school_id bigint);
                CREATE TEMP TABLE school (school_id bigint primary key, university_id bigint, school_name text);
                CREATE TEMP TABLE university (university_id bigint primary key, university_name text);
                CREATE TEMP TABLE external_board_admission_credential (board_id bigint, personal_signup_id bigint,
                    team_signup_id bigint, team_detail_id bigint, seat_number text not null);
                CREATE TEMP TABLE external_board_participant (participant_id bigint primary key, board_id bigint, name text, organization text);
                CREATE TEMP TABLE external_board_participant_member (member_id bigint primary key, participant_id bigint, name text, position int);
                CREATE TEMP TABLE external_board_balloon_runner (runner_id bigint primary key, board_id bigint, username text, display_name text, deleted_at timestamp);
                CREATE TEMP TABLE external_board_balloon_session (board_id bigint, runner_id bigint, token_hash text, expires_at timestamptz);
                CREATE TEMP TABLE external_board_balloon_color (board_id bigint, problem_relation_id bigint, color text);
                CREATE TEMP TABLE external_board_balloon_delivery (board_id bigint, submission_id bigint, problem_relation_id bigint,
                    participant_id bigint, runner_id bigint, completed_at timestamp);
                INSERT INTO event VALUES (1,1,NULL,NULL),(2,0,NULL,NULL);
                INSERT INTO external_board VALUES (7,1,NULL,NULL),(8,1,NULL,NULL),(9,2,NULL,NULL),(10,NULL,NULL,NULL),(11,2,NULL,NULL);
                INSERT INTO event_problem
                    SELECT board_id * 10 + n, board_id, TRUE, chr(64+n), '题目' || n, '#123456'
                    FROM external_board CROSS JOIN generate_series(1,2) n;
                """);
        var boards = mock(ExternalBoardMapper.class);
        when(boards.selectById(anyLong())).thenAnswer(call -> {
            var board = new ExternalBoard();
            board.setBoardId(call.getArgument(0));
            board.setName("气球分发测试");
            return board;
        });
        balloons = new BoardBalloonService(new NamedParameterJdbcTemplate(db), boards);
    }

    @AfterEach void close() { source.destroy(); }

    @Test void registeredTeamKeepsBoardScopedSeatsNamesAndColorsForAssignedRunner() throws Exception {
        db.execute("""
                INSERT INTO signup_team VALUES (20,1,'approved','算法队','旧队座');
                INSERT INTO users VALUES (31,'陈甲',NULL),(32,'李乙',NULL);
                INSERT INTO signup_team_detail VALUES (42,20,32,2,'旧乙座'),(41,20,31,1,'旧甲座');
                INSERT INTO external_board_admission_credential VALUES
                    (7,NULL,20,42,'乙座'),(7,NULL,20,41,'甲座'),(7,NULL,20,NULL,'队座'),(8,NULL,20,42,'另场座');
                INSERT INTO external_board_balloon_color VALUES (7,71,'#A020F0'),(8,81,'#FF0000');
                INSERT INTO submit_record (submit_record_id,board_id,event_id,signup_team_id,user_id,problem_relation_id,result)
                    VALUES (501,7,1,20,32,71,'AC'),(502,7,1,20,NULL,72,'AC');
                INSERT INTO external_board_balloon_runner VALUES (1,7,'runner1','分发一',NULL),(2,7,'runner2','分发二',NULL);
                INSERT INTO external_board_balloon_delivery VALUES (7,501,71,20,1,NULL),(7,502,72,20,2,NULL);
                """);
        var tasks = balloons.adminSnapshot(7, null).tasks();
        assertThat(tasks).extracting("participant", "recipientName", "seatNumber", "color")
                .containsExactly(tuple("算法队", "李乙", "乙座", "#A020F0"), tuple("算法队", "陈甲、李乙", "队座", "#123456"));
        String token = "a".repeat(43);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        db.update("INSERT INTO external_board_balloon_session VALUES (7,1,?,CURRENT_TIMESTAMP + interval '1 hour')", digest);
        assertThat(balloons.runnerSnapshot(7, token).tasks()).containsExactly(tasks.getFirst());

        db.update("DELETE FROM external_board_admission_credential WHERE board_id=7 AND team_detail_id=42");
        assertThat(balloons.adminSnapshot(7, null).tasks().getFirst().seatNumber()).isEqualTo("队座");
        db.update("DELETE FROM external_board_admission_credential WHERE board_id=7 AND team_detail_id IS NULL");
        assertThat(balloons.adminSnapshot(7, null).tasks()).extracting("seatNumber").containsExactly("旧乙座", "旧队座");
        db.update("UPDATE signup_team_detail SET seat_number='  ' WHERE detail_id=42");
        assertThat(balloons.adminSnapshot(7, null).tasks().getFirst().seatNumber()).isEqualTo("旧队座");
    }

    @Test void personalSeatUsesItsOwnSignupAndMissingRealNamesStayMissing() {
        db.execute("""
                INSERT INTO signup_personal VALUES (21,2,'approved',31,'旧个人座');
                INSERT INTO users VALUES (31,'  黄甲  ',NULL);
                INSERT INTO external_board_admission_credential VALUES (9,21,NULL,NULL,'个人座'),(11,21,NULL,NULL,'另一场个人座');
                INSERT INTO submit_record (submit_record_id,board_id,event_id,user_id,problem_relation_id,result)
                    VALUES (503,9,2,31,91,'Accepted');
                """);
        var task = balloons.adminSnapshot(9, null).tasks().getFirst();
        assertThat(task.recipientName()).isEqualTo("黄甲");
        assertThat(task.seatNumber()).isEqualTo("个人座");
        db.update("DELETE FROM external_board_admission_credential WHERE board_id=9");
        db.update("UPDATE users SET real_name=' ' WHERE user_id=31");
        task = balloons.adminSnapshot(9, null).tasks().getFirst();
        assertThat(task.recipientName()).isNull();
        assertThat(task.seatNumber()).isEqualTo("旧个人座");
    }

    @Test void importedMemberAndSharedAccountUseRosterNamesInOrderWithoutInventingSeats() {
        db.execute("""
                INSERT INTO external_board_participant VALUES (70,10,'导入队','协会');
                INSERT INTO external_board_participant_member VALUES (92,70,'唐乙',2),(91,70,'王甲',1);
                INSERT INTO submit_record (submit_record_id,board_id,external_participant_id,external_member_id,problem_relation_id,result)
                    VALUES (504,10,70,92,101,'AC'),(505,10,70,NULL,102,'AC');
                UPDATE event_problem SET source_color=NULL WHERE board_id=10;
                """);
        assertThat(balloons.adminSnapshot(10, null).tasks()).extracting("participant", "recipientName", "seatNumber", "color")
                .containsExactly(tuple("导入队", "唐乙", null, null), tuple("导入队", "王甲、唐乙", null, null));
    }
}
