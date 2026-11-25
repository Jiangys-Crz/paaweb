package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.ContestCategory;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.entity.RatingComposition;
import com.cwnupaa.backend.vo.BoardVO;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RatingServiceContestTests {
    @Test
    void importedOutsiderDoesNotChangeSemesterRatingForRegisteredParticipants() {
        var event = new Event();
        event.setCategoryId(1L);
        event.setType("XCPC");
        event.setIsTeam(0);
        var category = new ContestCategory();
        category.setLevel("school");
        var board = new BoardVO();
        board.setRows(List.of(rank(-1L, 4), rank(2L, 3), rank(3L, 2)));
        var boards = mock(ExternalBoardService.class);
        when(boards.getBoardDetail(7L, null, "all", "all", null)).thenReturn(board);
        var service = new RatingService();
        ReflectionTestUtils.setField(service, "externalBoardService", boards);
        var first = new RatingComposition();
        var second = new RatingComposition();
        first.setRatingContest(0);
        second.setRatingContest(0);

        ReflectionTestUtils.invokeMethod(service, "calculateEventScoresAndAdd", event, 7L,
                Map.of(2L, first, 3L, second), Map.of(1L, category));

        assertThat(first.getRatingContest()).isEqualTo(700);
        assertThat(second.getRatingContest()).isEqualTo(360);
    }

    private static RankItemVO rank(long id, int solved) {
        var row = new RankItemVO();
        row.setItemId(id);
        row.setSolved(solved);
        row.setPenalty(0L);
        return row;
    }
}
