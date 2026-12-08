package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static com.cwnupaa.backend.service.ContestRatingCalculator.State;
import static com.cwnupaa.backend.service.ContestRatingRound.*;

class RatingServiceContestTests {
    private static RankItemVO row(long id, int solved, String group, Long... members) {
        var r = new RankItemVO();
        r.setItemId(id); r.setHasSubmission(true); r.setSolved(solved); r.setTotalScore(solved);
        r.setMemberIds(List.of(members)); r.setGroup(group);
        return r;
    }

    @Test void teamsReceiveTheSameDisplayChangeWithDifferentPriorRatingsAndExperience() {
        var rows = new ArrayList<RankItemVO>();
        for (long i = 1; i <= 5; i++) rows.add(row(100L+i, (int)i, "", i, i+10));
        rows.getLast().setIsStar(true);
        var units = entrants(rows,true,false,Map.of(),Map.of(),Set.of());
        var changes = calculate(units, true, Set.of(), Map.of(15L,new State(1620,1620,6,1700)));
        assertThat(changes).hasSize(10);
        assertThat(changes.get(5L).rank()).isEqualTo(1);
        assertThat(changes.get(15L).rank()).isEqualTo(1);
        assertThat(changes.get(5L).delta()).isEqualTo(changes.get(15L).delta());
        assertThat(changes.get(5L).participants()).isEqualTo(5);
    }

    @Test void xcpcUsesTheSingleOverallBoardDespiteDifferentAwardGroupsOrStarStatus() {
        var rows = new ArrayList<RankItemVO>();
        for (long id = 1; id <= 6; id++) rows.add(row(id, (int)id, id < 4 ? "女生队伍" : "正式队伍", id));
        rows.getLast().setIsStar(true);
        var changes = calculate(entrants(rows, false, false, Map.of(), Map.of(), Set.of()), true, Set.of(), Map.of());
        assertThat(changes).hasSize(6);
        assertThat(changes.values()).allMatch(c -> c.group().isEmpty() && c.participants() == 6);
        assertThat(changes.get(6L).rank()).isEqualTo(1);
        assertThat(changes.get(1L).rank()).isEqualTo(6);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"星芒初绽,长风破浪", "C/C++程序设计,Python程序设计"})
    void eachScoredContestGroupIsIndependentAndStaffReceiveOnlyTheirBestFirstPlace(String first, String second) {
        var rows = new ArrayList<RankItemVO>();
        for (long i=1; i<=4; i++) rows.add(row(i,(int)i,first,i));
        for (long i=6; i<=13; i++) rows.add(row(i,(int)i,second,i));
        rows.add(row(14,100,"star",14L));
        rows.getFirst().setIsStar(true);
        var team = Set.of(50L);
        var previous = Map.of(8L,new State(1800,1800,7,1800));
        var all = entrants(rows,false,true,Map.of(),Map.of(14L,second),team);
        var a = calculate(all.stream().filter(u->u.group().equals(first)).toList(),false,team,previous);
        var b = calculate(all.stream().filter(u->u.group().equals(second)).toList(),false,team,previous);
        var result = calculate(all,false,team,previous);
        assertThat(result).hasSize(14).containsKeys(1L,14L);
        assertThat(result.get(4L).rank()).isEqualTo(1);
        assertThat(result.get(14L).rank()).isEqualTo(1);
        assertThat(result.get(50L).delta()).isEqualTo(Math.max(a.get(50L).delta(), b.get(50L).delta()));
        assertThat(result.get(50L).after().count()).isEqualTo(1);
    }

    @Test void rosterImportsRequireAUniqueMatchAndNeverReplaceAnExistingSignupOrStaff() {
        var rows = List.of(row(1,1,"星芒初绽",1L),row(-11,4,"star",-10L),row(-12,3,"star",-20L),
                row(-13,6,"star",-30L),row(-14,5,"star",-40L));
        var map = Map.of(-10L,new ExternalBoardRatingIdentities.Match(1,"星芒初绽"),-20L,new ExternalBoardRatingIdentities.Match(2,"长风破浪"),
                -40L,new ExternalBoardRatingIdentities.Match(3,"长风破浪"));
        var units = entrants(rows,false,true,map,Map.of(),Set.of(3L));
        assertThat(units).hasSize(2);
        assertThat(units.get(0).standing().getItemId()).isEqualTo(1L);
        assertThat(units.get(1).users()).containsExactly(2L);
        assertThat(units.get(1).group()).isEqualTo("长风破浪");
        assertThat(calculate(units,false,Set.of(),Map.of())).isEmpty();
    }

    @Test void allTiedCompetitorsDoNotSettleAndStarredCompetitorsShareTiedAverageRank() {
        var rows = new ArrayList<RankItemVO>();
        for (long id=1; id<=5; id++) rows.add(row(id,2,"",id));
        rows.getFirst().setIsStar(true);
        assertThat(calculate(entrants(rows,false,false,Map.of(),Map.of(),Set.of()),true,Set.of(),Map.of())).isEmpty();
        rows.getLast().setSolved(1);
        var changes=calculate(entrants(rows,false,false,Map.of(),Map.of(),Set.of()),true,Set.of(),Map.of());
        assertThat(changes.get(1L).rank()).isEqualTo(2.5);
        assertThat(changes.get(5L).rank()).isEqualTo(5);
    }
}
