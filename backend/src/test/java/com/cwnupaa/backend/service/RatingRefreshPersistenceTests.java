package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RatingRefreshPersistenceTests {
    @Test void refreshLocksBeforeReadingAndPreviewIsReadOnly() throws NoSuchMethodException {
        var mapper = mock(RatingCompositionMapper.class);
        var jdbc = mock(JdbcTemplate.class);
        var boards = mock(ExternalBoardService.class);
        var service = new RatingService(boards, mock(ExternalBoardRatingIdentities.class), mapper, jdbc);
        var stop = new IllegalStateException("lock unavailable");
        when(mapper.lockRatingRefresh()).thenThrow(stop);
        assertThatThrownBy(service::refreshAllRatings).isSameAs(stop);
        assertThatThrownBy(() -> service.settleContestRating(1L)).isSameAs(stop);
        verifyNoInteractions(jdbc,boards);
        for (var method : List.of(RatingService.class.getMethod("settleContestRating",Long.class), RatingService.class.getMethod("refreshAllRatings")))
            assertThat(method.getAnnotation(Transactional.class).isolation()).isEqualTo(Isolation.READ_COMMITTED);
        var tx = RatingService.class.getMethod("previewAllRatings").getAnnotation(Transactional.class);
        assertThat(tx.readOnly()).isTrue();
        assertThat(tx.isolation()).isEqualTo(Isolation.REPEATABLE_READ);
    }

    @Test
    @EnabledIfSystemProperty(named="rating.audit.url", matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres")
    void replaysAndCorrectsChronologicallyWithoutDuplicatingOrRewritingIdenticalRatings() {
        withLocalDatabase(this::verifySettlement);
    }

    static void withLocalDatabase(java.util.function.Consumer<DriverManagerDataSource> check) {
        var adminUrl = System.getProperty("rating.audit.url");
        var cluster = new JdbcTemplate(new DriverManagerDataSource(adminUrl, "rating_audit", ""));
        var database = "contest_rating_test_" + java.util.UUID.randomUUID().toString().replace("-", "");
        cluster.execute("CREATE DATABASE " + database);
        try {
            check.accept(new DriverManagerDataSource(adminUrl.substring(0,adminUrl.lastIndexOf('/') + 1) + database, "rating_audit", ""));
        } finally {
            cluster.execute("DROP DATABASE " + database);
        }
    }

    static JdbcTemplate schema(DriverManagerDataSource source) {
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE users (user_id bigint PRIMARY KEY,major_id bigint,number_id text,real_name text)");
        jdbc.execute("CREATE TABLE event(event_id bigint PRIMARY KEY,status int,name text,event_start timestamp,event_end timestamp)");
        jdbc.execute("CREATE TABLE external_board(board_id bigint PRIMARY KEY,event_id bigint,name text,rating_enabled boolean,is_external_open boolean,actual_start_time timestamp,actual_end_time timestamp)");
        jdbc.execute("CREATE TABLE external_board_rating_staff(board_id bigint,user_id bigint,role text)");
        jdbc.execute("CREATE TABLE rating_composition(user_id bigint PRIMARY KEY,rating_all int,rating_contest int,rating_certificate int,rating_practice int)");
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_contest_rating.sql")).execute(source);
        return jdbc;
    }

    private void verifySettlement(DriverManagerDataSource source) {
        var jdbc = schema(source);
        jdbc.update("INSERT INTO users(user_id) SELECT generate_series(1,8)");
        jdbc.update("INSERT INTO rating_composition(user_id,rating_all,rating_certificate,rating_practice) VALUES (8,501,500,1)");
        jdbc.update("INSERT INTO event VALUES(1,1,'校赛',now()-interval '4 days',now()-interval '3 days')");
        jdbc.update("""
            INSERT INTO external_board VALUES
            (1,1,'正式赛A',null,true,null,null),(2,1,'热身赛',null,true,null,null),
            (3,null,'正式赛B',null,true,now()-interval '2 days',now()-interval '1 day'),
            (4,1,'未公开',true,false,null,null),(5,1,'未结束',true,true,now(),now()+interval '1 day')
            """);
        jdbc.update("INSERT INTO external_board_rating_staff VALUES (1,7,'setter'),(1,7,'tester')");
        var event = new Event(); event.setType("XCPC"); event.setIsTeam(0);
        var boards = mock(ExternalBoardService.class);
        when(boards.boardEvent(anyLong())).thenReturn(event);
        var first = new ArrayList<RankItemVO>();
        var second = new ArrayList<RankItemVO>();
        for (long id=1; id<=6; id++) {
            first.add(entrant(id, (int)id));
            second.add(entrant(id, 7-(int)id));
        }
        when(boards.ratingRows(1L,event)).thenReturn(first);
        when(boards.ratingRows(3L,event)).thenReturn(second);
        var mapper=mock(RatingCompositionMapper.class);
        var service = new RatingService(boards,new ExternalBoardRatingIdentities(jdbc),mapper,jdbc);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        Runnable rebuild = () -> transaction.executeWithoutResult(status -> service.refreshAllRatings());
        assertThat(service.previewAllRatings().userEntries()).isEqualTo(13);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rating_board_result",Integer.class)).isZero();
        rebuild.run();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rating_board_result",Integer.class)).isEqualTo(13);
        assertThat(jdbc.queryForObject("SELECT sum(abs(rating_certificate)+abs(rating_practice)) FROM rating_composition",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT rated_count FROM rating_composition WHERE user_id=8",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rating_board_result a JOIN rating_board_result b USING(user_id) WHERE a.board_id=1 AND b.board_id=3 AND a.new_rating=b.old_rating AND b.rated_count=2",Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT contest_rank FROM rating_board_result WHERE board_id=1 AND user_id=7",Integer.class)).isOne();
        var previousVersions = jdbc.queryForList("SELECT xmin::text FROM rating_board_result ORDER BY board_id,user_id",String.class);
        rebuild.run();
        assertThat(jdbc.queryForList("SELECT xmin::text FROM rating_board_result ORDER BY board_id,user_id",String.class)).isEqualTo(previousVersions);
        when(boards.ratingRows(1L,event)).thenReturn(null);
        assertThatThrownBy(rebuild::run).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForList("SELECT xmin::text FROM rating_board_result ORDER BY board_id,user_id",String.class)).isEqualTo(previousVersions);
        jdbc.update("UPDATE external_board SET rating_enabled=false WHERE board_id=1");
        rebuild.run();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rating_board_result",Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rating_board_result WHERE board_id=3 AND old_rating=0 AND rated_count=1",Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT rating_all FROM rating_composition WHERE user_id=7",Integer.class)).isZero();
        jdbc.execute("CREATE TABLE university(university_id int,university_name text)");
        jdbc.execute("CREATE TABLE school(school_id int,university_id int,school_name text)");
        jdbc.execute("CREATE TABLE major(major_id int,school_id int)");
        jdbc.execute("CREATE TABLE external_board_participant(participant_id int,board_id bigint,organization text,participant_type text)");
        jdbc.execute("CREATE TABLE external_board_participant_member(member_id int,participant_id int,number_id text,name text)");
        jdbc.update("INSERT INTO university VALUES(1,'甲大学'),(2,'乙大学')");
        jdbc.update("INSERT INTO school VALUES(11,1,'甲学院'),(22,2,'乙学院')");
        jdbc.update("INSERT INTO major VALUES(111,11),(222,22)");
        jdbc.update("UPDATE users SET major_id=111,number_id='00A1',real_name='甲同学' WHERE user_id=1");
        jdbc.update("UPDATE users SET major_id=222,number_id='00A1',real_name='甲同学' WHERE user_id IN (2,3)");
        jdbc.update("INSERT INTO external_board_participant VALUES(1,1,'甲大学','星芒初绽'),(2,1,'乙大学','长风破浪'),(3,1,'','凌霄问鼎'),(4,1,'甲学院','组')");
        jdbc.update("""
                INSERT INTO external_board_participant_member VALUES
                (101,1,'００Ａ１','　甲同学 '),(102,2,'00A1','甲同学'),(103,3,'00A1','甲同学'),
                (104,4,'00A1','甲同学'),(105,1,'00A1','乙同学'),(106,1,'A1','甲同学'),
                (107,1,'00A1',NULL),(108,1,'00A1','　'),(109,1,'00a1','甲同学'),(110,1,NULL,'甲同学')
                """);
        var identities = new ExternalBoardRatingIdentities(jdbc);
        assertThat(identities.matches(1)).containsOnly(entry(-101L, new ExternalBoardRatingIdentities.Match(1,"星芒初绽")),entry(-104L,new ExternalBoardRatingIdentities.Match(1,"组")));
        jdbc.update("INSERT INTO school VALUES(33,2,'甲学院')");
        assertThat(identities.matches(1)).containsOnly(entry(-101L,new ExternalBoardRatingIdentities.Match(1,"星芒初绽")));
        jdbc.update("UPDATE users SET real_name='乙同学' WHERE user_id=3");
        assertThat(identities.matches(1)).containsEntry(-102L, new ExternalBoardRatingIdentities.Match(2,"长风破浪"));

        // Correcting a historical roster must affect a targeted replay in exactly the same way as a full replay.
        jdbc.update("INSERT INTO external_board_participant VALUES (5,3,'甲大学','')");
        jdbc.update("INSERT INTO external_board_participant_member VALUES (301,5,'００Ａ１','其他同学')");
        var teamEvent = new Event(); teamEvent.setType("XCPC"); teamEvent.setIsTeam(1);
        when(boards.boardEvent(3L)).thenReturn(teamEvent);
        var teamRows = new ArrayList<RankItemVO>();
        for (long user=2; user<=6; user++) teamRows.add(entrant(user,(int)user));
        var historicalRow = entrant(-5,10);
        historicalRow.setMemberIds(List.of(-301L));
        teamRows.add(historicalRow);
        when(boards.ratingRows(3L,teamEvent)).thenReturn(teamRows);
        var singleBoard = new BoardRatingRecalculation(jdbc,service,mapper);
        Runnable replayBoard = () -> transaction.executeWithoutResult(status -> assertThat(singleBoard.recalculate(3L).processed()).isTrue());
        replayBoard.run();
        assertThat(jdbc.queryForObject("SELECT rated_count FROM rating_composition WHERE user_id=1",Integer.class)).isZero();
        jdbc.update("UPDATE external_board_participant_member SET name='甲同学' WHERE member_id=301");
        replayBoard.run();
        assertThat(jdbc.queryForObject("SELECT contest_rank FROM rating_board_result WHERE board_id=3 AND user_id=1",Integer.class)).isOne();
        teamRows.add(entrant(1,3)); // A real signup with activity takes precedence over the same user's imported entry.
        rebuild.run();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rating_board_result WHERE board_id=3 AND user_id=1",Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT contest_rank FROM rating_board_result WHERE board_id=3 AND user_id=1",Double.class)).isEqualTo(4.5);
        jdbc.execute("CREATE TABLE external_board_award_group(group_id int,board_id bigint,name text)");
        jdbc.execute("CREATE TABLE external_board_award_group_member(group_id int,participant_id bigint)");
        jdbc.update("INSERT INTO external_board_award_group VALUES(1,7,'Python赛道'),(2,7,'C/C++程序设计'),(3,7,'计算机学院')");
        jdbc.update("INSERT INTO external_board_award_group_member VALUES(1,12),(2,13),(3,13)");
        assertThat(identities.languageAwardTracks(7,java.util.Set.of(12L,13L))).containsOnly(entry(12L,"Python赛道"),entry(13L,"C/C++程序设计"));
        assertThat(identities.languageAwardTracks(7,java.util.Set.of(12L,13L,14L))).isEmpty();
        jdbc.update("INSERT INTO external_board_award_group_member VALUES(1,13)");
        assertThat(identities.languageAwardTracks(7,java.util.Set.of(12L,13L))).isEmpty();
    }
    private static RankItemVO entrant(long id,int score) {
        var row = new RankItemVO();
        row.setItemId(id); row.setMemberIds(List.of(id)); row.setHasSubmission(true); row.setSolved(score);
        return row;
    }
}
