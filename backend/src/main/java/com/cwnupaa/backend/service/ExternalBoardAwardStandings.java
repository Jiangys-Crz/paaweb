package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.BoardVO.AwardStanding;
import com.cwnupaa.backend.vo.RankItemVO;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

final class ExternalBoardAwardStandings {
    private ExternalBoardAwardStandings() {}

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
        List<AwardStanding> standings = new ArrayList<>();
        int officialCount = 0, rank = 0;
        RankItemVO previous = null;
        for (RankItemVO row : rows) {
            if (!members.contains(row.getItemId())) continue;
            if (!rankingMembers.contains(row.getItemId())) {
                standings.add(new AwardStanding(row.getItemId(), -1, null));
                continue;
            }
            officialCount++;
            if (previous == null || !sameStanding(row, previous, xcpc)) rank = officialCount;
            previous = row;
            String medal = officialCount <= gold ? "Gold" : officialCount <= gold + silver ? "Silver"
                    : officialCount <= gold + silver + bronze ? "Bronze" : null;
            standings.add(new AwardStanding(row.getItemId(), rank, medal));
        }
        return standings;
    }

    static boolean sameStanding(RankItemVO a, RankItemVO b, boolean xcpc) {
        return Objects.equals(xcpc ? a.getSolved() : a.getTotalScore(), xcpc ? b.getSolved() : b.getTotalScore())
                && penaltyMillis(a, xcpc) == penaltyMillis(b, xcpc);
    }

    private static long penaltyMillis(RankItemVO row, boolean xcpc) {
        if (row.getPenaltyMillis() != null) return row.getPenaltyMillis();
        return xcpc && row.getPenalty() != null ? row.getPenalty() * 60_000 : 0L;
    }
}
