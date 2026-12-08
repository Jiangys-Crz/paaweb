package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.BoardVO.AwardStanding;
import com.cwnupaa.backend.vo.RankItemVO;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

final class ExternalBoardAwardStandings {
    private ExternalBoardAwardStandings() {}
    private static final List<String> MEDALS = List.of("Gold", "Silver", "Bronze");

    record MedalCounts(int gold, int silver, int bronze) {}

    static MedalCounts medalCounts(boolean proportional, long submittedCount, Integer gold, Integer silver, Integer bronze) {
        if (proportional) {
            int first = (int) ((submittedCount + 9) / 10);
            return new MedalCounts(first, first * 2, first * 3);
        }
        return new MedalCounts(Objects.requireNonNullElse(gold, 0), Objects.requireNonNullElse(silver, 0),
                Objects.requireNonNullElse(bronze, 0));
    }

    /** Allocate each tier independently and extend its boundary to tied teams with a submission. */
    static Map<Long, String> allocateMedals(List<RankItemVO> eligible, boolean xcpc, MedalCounts counts) {
        int[] quotas = {counts.gold(), counts.silver(), counts.bronze()};
        Map<Long, String> medals = new HashMap<>();
        RankItemVO previous = null;
        int tier = 0;
        for (RankItemVO row : eligible) {
            if (previous == null || !sameStanding(row, previous, xcpc)) {
                while (tier < quotas.length && quotas[tier] <= 0) tier++;
                if (tier == quotas.length) break;
            }
            if (quotas[tier] == 0 && !row.getHasSubmission()) continue;
            medals.put(row.getItemId(), MEDALS.get(tier));
            if (quotas[tier] > 0) quotas[tier]--;
            previous = row;
        }
        return medals;
    }

    /** Use the order and scores of this snapshot, including its freeze and time point. */
    static List<AwardStanding> project(List<RankItemVO> rows, Set<Long> members,
                                       boolean xcpc, int gold, int silver, int bronze) {
        Set<Long> rankingMembers = rows.stream()
                .filter(row -> !Boolean.TRUE.equals(row.getIsStar()) && !Objects.equals(row.getRank(), -1))
                .map(RankItemVO::getItemId).collect(Collectors.toSet());
        return project(rows, members, rankingMembers, xcpc, gold, silver, bronze);
    }

    static List<AwardStanding> project(List<RankItemVO> rows, Set<Long> members, Set<Long> rankingMembers,
                                       boolean xcpc, int gold, int silver, int bronze) {
        return project(rows, members, rankingMembers, xcpc, gold, silver, bronze, false);
    }

    static List<AwardStanding> project(List<RankItemVO> rows, Set<Long> members, Set<Long> rankingMembers,
                                       boolean xcpc, int gold, int silver, int bronze, boolean proportional) {
        List<RankItemVO> group = rows.stream().filter(row -> members.contains(row.getItemId())).toList();
        Predicate<RankItemVO> canRank = row -> rankingMembers.contains(row.getItemId());
        List<RankItemVO> eligible = group.stream().filter(canRank)
                .filter(row -> !proportional || Boolean.TRUE.equals(row.getHasSubmission())).toList();
        Map<Long, String> medals = allocateMedals(eligible, xcpc, medalCounts(proportional, eligible.size(), gold, silver, bronze));
        return rankCohort(group, canRank, xcpc, medals);
    }

    static List<AwardStanding> scoredCohort(List<RankItemVO> rows) {
        Predicate<RankItemVO> canRank = row -> !Boolean.TRUE.equals(row.getIsStar());
        List<RankItemVO> eligible = rows.stream().filter(canRank).filter(RankItemVO::getHasSubmission).toList();
        var medals = allocateMedals(eligible, false, medalCounts(true, eligible.size(), null, null, null));
        return rankCohort(rows, canRank, false, medals);
    }

    static List<AwardStanding> scoredAwardGroup(List<RankItemVO> rows, Set<Long> members, Set<Long> rankingMembers,
                                               boolean showMedals) {
        return project(rows, members, rankingMembers, false, 0, 0, 0, showMedals);
    }

    private static List<AwardStanding> rankCohort(List<RankItemVO> rows, Predicate<RankItemVO> canRank,
                                                 boolean xcpc, Map<Long, String> medals) {
        List<AwardStanding> standings = new ArrayList<>();
        int officialCount = 0, rank = 0;
        RankItemVO previous = null;
        for (RankItemVO row : rows) {
            if (!canRank.test(row)) {
                standings.add(new AwardStanding(row.getItemId(), -1, null));
                continue;
            }
            officialCount++;
            if (previous == null || !sameStanding(row, previous, xcpc)) rank = officialCount;
            previous = row;
            standings.add(new AwardStanding(row.getItemId(), rank, medals.get(row.getItemId())));
        }
        return standings;
    }

    static boolean sameStanding(RankItemVO a, RankItemVO b, boolean xcpc) {
        if (xcpc) {
            return Objects.equals(a.getSolved(), b.getSolved())
                    && Objects.requireNonNullElse(a.getPenalty(), 0L).equals(Objects.requireNonNullElse(b.getPenalty(), 0L));
        }
        return Objects.requireNonNullElse(a.getTotalScore(), BigDecimal.ZERO)
                .compareTo(Objects.requireNonNullElse(b.getTotalScore(), BigDecimal.ZERO)) == 0
                && Objects.requireNonNullElse(a.getPenaltyMillis(), 0L).equals(Objects.requireNonNullElse(b.getPenaltyMillis(), 0L));
    }
}
