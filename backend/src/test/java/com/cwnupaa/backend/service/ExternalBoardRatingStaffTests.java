package com.cwnupaa.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalBoardRatingStaffTests {
    private final RatingService rating = mock(RatingService.class);
    private ExternalBoardRatingStaffService staff;
    private TransactionTemplate transaction;

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("""
            CREATE TABLE event(event_id BIGINT PRIMARY KEY, name TEXT);
            CREATE TABLE external_board(board_id BIGINT PRIMARY KEY, event_id BIGINT REFERENCES event, name TEXT);
            CREATE TABLE users(user_id BIGINT PRIMARY KEY, user_name TEXT, real_name TEXT, account_status TEXT);
            INSERT INTO event VALUES (7,'校赛');
            INSERT INTO external_board VALUES (8,7,'热身赛'),(9,7,'正式赛');
            INSERT INTO users VALUES (1,'aa','同名','normal'),(2,'bb','同名','normal'),(3,'cc','禁用','banned');
            """);
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_rating_staff.sql")).execute(source);
        staff = new ExternalBoardRatingStaffService(jdbc, rating, mock(com.cwnupaa.backend.mapper.RatingCompositionMapper.class));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @Test void defaultsFollowBoardAndEventTitlesWithoutExcludingFormalMockContests() {
        assertThat(staff.get(8).defaultEnabled()).isFalse();
        assertThat(staff.get(9).defaultEnabled()).isTrue();
        assertThat(staff.get(8).ratingEnabled()).isNull();
        for (String title : List.of("校内练习赛", "Warm up round", "Contest WARM-UP", "Practice"))
            assertThat(ExternalBoardRatingStaffService.ratingEnabled(null, "总榜", title)).isFalse();
        assertThat(ExternalBoardRatingStaffService.ratingEnabled(null,"蓝桥杯模拟赛",null)).isTrue();
        assertThat(ExternalBoardRatingStaffService.ratingEnabled(true,"练习",null)).isTrue();
        assertThat(ExternalBoardRatingStaffService.ratingEnabled(false,"正式",null)).isFalse();
    }

    @Test void changesPersistPerBoardAndRetriesDoNotSettleTwice() {
        var edits = new ExternalBoardRatingStaffService.Assignments(List.of(1L, 1L), List.of(1L,2L), true);
        var result = transaction.execute(tx -> staff.update(8, edits));
        assertThat(result.staff()).hasSize(3);
        assertThat(result.ratingEnabled()).isTrue();
        assertThat(staff.get(9).staff()).isEmpty();
        transaction.execute(tx -> staff.update(8, edits));
        verify(rating).refreshAllRatings();
        var empty = new ExternalBoardRatingStaffService.Assignments(List.of(), List.of(), null);
        transaction.execute(tx -> staff.update(8, empty));
        assertThat(staff.get(8).staff()).isEmpty();
        assertThat(staff.get(8).ratingEnabled()).isNull();
        verify(rating,times(2)).refreshAllRatings();
    }

    @Test void invalidStaffAndFailedRecalculationKeepPreviousConfiguration() {
        var original = new ExternalBoardRatingStaffService.Assignments(List.of(2L), List.of(), false);
        transaction.execute(tx -> staff.update(9, original));
        for (long invalid : List.of(3L, 42L, -1L)) {
            var change = new ExternalBoardRatingStaffService.Assignments(List.of(invalid), List.of(), true);
            assertThatThrownBy(() -> transaction.execute(tx -> staff.update(9, change))).isInstanceOf(ResponseStatusException.class);
        }
        doThrow(new IllegalStateException("rating unavailable")).when(rating).refreshAllRatings();
        var change = new ExternalBoardRatingStaffService.Assignments(List.of(1L), List.of(), true);
        assertThatThrownBy(() -> transaction.execute(tx -> staff.update(9, change))).isInstanceOf(IllegalStateException.class);
        assertThat(staff.get(9).staff()).extracting(ExternalBoardRatingStaffService.StaffUser::userId).containsExactly(2L);
        assertThat(staff.get(9).ratingEnabled()).isFalse();
    }
}
