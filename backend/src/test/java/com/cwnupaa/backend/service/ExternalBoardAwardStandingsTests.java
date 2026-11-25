package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.BoardVO.AwardStanding;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalBoardAwardStandingsTests {
    @Test
    void groupEligibilityOverridesOverallStarsAndRetainsExcludedMembersWithoutAwards() {
        var overallStar = row(1L, true, 4, 10_000L);
        var groupExcluded = row(2L, false, 3, 20_000L);
        var groupSecond = row(3L, false, 2, 30_000L);
        List<RankItemVO> rows = List.of(overallStar, groupExcluded, groupSecond);

        assertThat(ExternalBoardAwardStandings.project(rows, Set.of(1L, 2L, 3L), Set.of(1L, 3L), true, 1, 1, 0))
                .containsExactly(new AwardStanding(1L, 1, "Gold"), new AwardStanding(2L, -1, null),
                        new AwardStanding(3L, 2, "Silver"));
        assertThat(overallStar.getIsStar()).isTrue();
        assertThat(overallStar.getRank()).isEqualTo(-1);
        assertThat(groupExcluded.getIsStar()).isFalse();
    }

    @Test
    void eligibleTiesAndMillisecondOrderingUseOnlyGroupParticipants() {
        var outside = row(1L, false, 5, 10_000L);
        var excluded = row(2L, false, 4, 10_000L);
        var tiedStar = row(3L, true, 3, 60_001L);
        var tiedOfficial = row(4L, false, 3, 60_001L);
        var slower = row(5L, false, 3, 60_002L);
        assertThat(ExternalBoardAwardStandings.project(List.of(outside, excluded, tiedStar, tiedOfficial, slower),
                Set.of(2L, 3L, 4L, 5L), Set.of(3L, 4L, 5L), true, 1, 1, 1))
                .containsExactly(new AwardStanding(2L, -1, null), new AwardStanding(3L, 1, "Gold"),
                        new AwardStanding(4L, 1, "Silver"), new AwardStanding(5L, 3, "Bronze"));
    }

    @Test
    void scoredGroupsUseScoresAndGroupEligibilityWhileLegacyProjectionPreservesOverallEligibility() {
        var star = row(1L, true, 0, 20_000L);
        var formal = row(2L, false, 0, 20_000L);
        star.setTotalScore(300);
        formal.setTotalScore(200);
        assertThat(ExternalBoardAwardStandings.project(List.of(star, formal), Set.of(1L, 2L), Set.of(1L, 2L),
                false, 1, 1, 0)).containsExactly(new AwardStanding(1L, 1, "Gold"), new AwardStanding(2L, 2, "Silver"));
        assertThat(ExternalBoardAwardStandings.project(List.of(star, formal), Set.of(1L, 2L), false, 1, 1, 0))
                .containsExactly(new AwardStanding(1L, -1, null), new AwardStanding(2L, 1, "Gold"));
    }

    private static RankItemVO row(long id, boolean star, int solved, long penaltyMillis) {
        var row = new RankItemVO();
        row.setItemId(id);
        row.setIsStar(star);
        row.setRank(star ? -1 : 1);
        row.setSolved(solved);
        row.setPenaltyMillis(penaltyMillis);
        return row;
    }
}
