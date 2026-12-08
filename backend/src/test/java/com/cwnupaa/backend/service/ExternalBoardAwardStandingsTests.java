package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.BoardVO.AwardStanding;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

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
    void groupTiesUseWholePenaltyMinutesAndOnlyGroupParticipants() {
        var outside = row(1L, false, 5, 0L);
        var excluded = row(2L, false, 4, 0L);
        var tiedStar = row(3L, true, 3, 1L);
        var tiedOfficial = row(4L, false, 3, 1L);
        tiedOfficial.setPenaltyMillis(119_999L);
        var slower = row(5L, false, 3, 2L);
        assertThat(ExternalBoardAwardStandings.project(List.of(outside, excluded, tiedStar, tiedOfficial, slower),
                Set.of(2L, 3L, 4L, 5L), Set.of(3L, 4L, 5L), true, 1, 1, 1))
                .containsExactly(new AwardStanding(2L, -1, null), new AwardStanding(3L, 1, "Gold"),
                        new AwardStanding(4L, 1, "Gold"), new AwardStanding(5L, 3, "Silver"));
    }

    @Test
    void fixedTiesExpandAllThreeTiersWithoutTakingPlacesFromTheNextTier() {
        var rows = LongStream.rangeClosed(1, 7).mapToObj(id -> row(id, false, 9 - (int) ((id + 1) / 2), 1000L)).toList();
        var counts = new ExternalBoardAwardStandings.MedalCounts(1, 1, 1);
        var medals = ExternalBoardAwardStandings.allocateMedals(rows, true, counts);
        assertThat(rows.stream().map(r -> medals.get(r.getItemId())).toList())
                .containsExactly("Gold", "Gold", "Silver", "Silver", "Bronze", "Bronze", null);
    }

    @Test
    void tiedExpansionRequiresASubmissionEvenWhenNobodyAtTheBoundarySolvedAProblem() {
        var neverSubmitted = row(5L, false, 0, 0L);
        neverSubmitted.setHasSubmission(false);
        var rows = List.of(row(1L, false, 2, 1_000L), row(2L, false, 1, 1_000L),
                row(3L, false, 0, 0L), row(4L, false, 0, 0L), neverSubmitted);
        var members = Set.of(1L, 2L, 3L, 4L, 5L);

        assertThat(ExternalBoardAwardStandings.project(rows, members, members, true, 1, 1, 1, false))
                .containsExactly(new AwardStanding(1L, 1, "Gold"), new AwardStanding(2L, 2, "Silver"),
                        new AwardStanding(3L, 3, "Bronze"), new AwardStanding(4L, 3, "Bronze"),
                        new AwardStanding(5L, 3, null));
    }

    @Test
    void dynamicQuotasCountOnlySubmittedEligibleTeamsAndUseCeil() {
        var rows = LongStream.rangeClosed(1, 112).mapToObj(id -> {
            var row = row(id, id == 112, Math.max(0, 91 - (int) id), 1000L * id);
            row.setHasSubmission(id <= 91 || id == 112);
            return row;
        }).toList();
        var all = rows.stream().map(RankItemVO::getItemId).collect(Collectors.toSet());
        var eligible = rows.stream().filter(r -> !r.getIsStar()).map(RankItemVO::getItemId).collect(Collectors.toSet());
        var standings = ExternalBoardAwardStandings.project(rows, all, eligible, true, 0, 0, 0, true);
        assertThat(standings).filteredOn(s -> "Gold".equals(s.medal())).hasSize(10);
        assertThat(standings).filteredOn(s -> "Silver".equals(s.medal())).hasSize(20);
        assertThat(standings).filteredOn(s -> "Bronze".equals(s.medal())).hasSize(30);
        assertThat(standings).filteredOn(s -> s.itemId() == 112L).singleElement()
                .isEqualTo(new AwardStanding(112L, -1, null));
        var onlyWrongAnswer = rows.get(90);
        var neverSubmitted = rows.get(91);
        assertThat(ExternalBoardAwardStandings.project(List.of(onlyWrongAnswer, neverSubmitted),
                Set.of(91L, 92L), Set.of(91L, 92L), true, 0, 0, 0, true))
                .extracting(AwardStanding::medal).containsExactly("Gold", null);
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

    @Test
    void scoredCohortCountsSubmittedEligibleRowsAndExtendsMedalsToTies() {
        var rows = LongStream.rangeClosed(1, 16).mapToObj(id -> {
            var row = row(id, id == 1, 0, 0L);
            row.setTotalScore(id <= 4 ? 10 : Math.max(0, 13 - (int) id));
            row.setHasSubmission(id <= 12);
            return row;
        }).toList();
        var standings = ExternalBoardAwardStandings.scoredCohort(rows);
        assertThat(standings.getFirst()).isEqualTo(new AwardStanding(1L, -1, null));
        assertThat(standings.subList(1, 4)).extracting(AwardStanding::medal).containsOnly("Gold");
        assertThat(standings.subList(4, 8)).extracting(AwardStanding::medal).containsOnly("Silver");
        assertThat(standings.subList(8, 12)).extracting(AwardStanding::medal).containsOnly("Bronze");
        assertThat(standings.subList(12, 16)).extracting(AwardStanding::medal).containsOnlyNulls();
        assertThat(standings.subList(1, 4)).extracting(AwardStanding::rank).containsOnly(1);
    }

    @Test
    void scoredCustomGroupKeepsRankingEligibilityAndExpandsMedalsOnlyForSubmittedTies() {
        var starEligibleInGroup = row(1L, true, 0, 0L);
        var groupExcluded = row(2L, false, 0, 0L);
        var groupSecond = row(3L, false, 0, 0L);
        var groupInactive = row(4L, false, 0, 0L);
        groupInactive.setHasSubmission(false);
        var rows = List.of(starEligibleInGroup, groupExcluded, groupSecond, groupInactive);
        var group = Set.of(1L, 2L, 3L, 4L);
        var ranked = Set.of(1L, 3L, 4L);
        assertThat(ExternalBoardAwardStandings.scoredAwardGroup(rows, group, ranked, true))
                .containsExactly(new AwardStanding(1L, 1, "Gold"), new AwardStanding(2L, -1, null),
                        new AwardStanding(3L, 1, "Gold"), new AwardStanding(4L, 1, null));
        assertThat(ExternalBoardAwardStandings.scoredAwardGroup(rows, group, ranked, false))
                .extracting(AwardStanding::medal).containsOnlyNulls();
    }

    private static RankItemVO row(long id, boolean star, int solved, long penaltyMinutes) {
        var row = new RankItemVO();
        row.setItemId(id);
        row.setIsStar(star);
        row.setRank(star ? -1 : 1);
        row.setSolved(solved);
        row.setPenalty(penaltyMinutes);
        row.setPenaltyMillis(penaltyMinutes * 60_000L);
        row.setHasSubmission(true);
        return row;
    }
}
