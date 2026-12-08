package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.SubmitRecord;
import com.cwnupaa.backend.vo.RankItemVO;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Staff, user and imported member IDs are resolved in the same scope as the board's standings. */
record ExternalBoardStaffVisibility(Set<Long> siteUsers, Set<Long> importedMembers, Set<Long> hiddenTeams,
                                   Set<Long> hiddenImports, Map<Long, String> memberNames) {
    static final ExternalBoardStaffVisibility EMPTY = new ExternalBoardStaffVisibility(Set.of(), Set.of(), Set.of(), Set.of(), Map.of());

    static ExternalBoardStaffVisibility load(JdbcTemplate jdbc, long boardId, Long eventId, Set<Long> staff) {
        var imported = new HashSet<Long>();
        new ExternalBoardRatingIdentities(jdbc).importedUsers(boardId).forEach((member, user) -> {
            if (staff.contains(user)) imported.add(-member);
        });
        record Member(long team, long member, String name) {}
        List<Member> members = jdbc.query("""
                SELECT -p.participant_id, -m.member_id, m.name FROM external_board_participant p
                JOIN external_board_participant_member m USING (participant_id) WHERE p.board_id=?
                UNION ALL
                SELECT s.signup_id, d.user_id, u.real_name FROM signup_team s
                JOIN signup_team_detail d ON d.signup_team_id=s.signup_id JOIN users u ON u.user_id=d.user_id WHERE s.event_id=?
                """, (rs,n) -> new Member(rs.getLong(1), rs.getLong(2), rs.getString(3)), boardId, eventId);
        var names = new HashMap<Long,String>();
        var allStaff = new HashMap<Long,Boolean>();
        for (var m : members) {
            names.put(m.member, m.name == null ? "" : m.name);
            allStaff.merge(m.team, m.member > 0 ? staff.contains(m.member) : imported.contains(-m.member), Boolean::logicalAnd);
        }
        var teams = new HashSet<Long>();
        var participants = new HashSet<Long>();
        allStaff.forEach((id, hidden) -> {
            if (hidden) {
                if (id > 0) teams.add(id);
                else participants.add(-id);
            }
        });
        return new ExternalBoardStaffVisibility(staff, imported, teams, participants, names);
    }

    boolean staffMember(Long member) {
        return member != null && (member > 0 ? siteUsers.contains(member) : importedMembers.contains(-member));
    }

    List<RankItemVO> visibleRows(List<RankItemVO> rows) {
        if (siteUsers.isEmpty()) return rows;
        var visible = new ArrayList<RankItemVO>(rows.size());
        for (var row : rows) {
            List<Long> members = row.getMemberIds();
            if (members != null && members.stream().anyMatch(this::staffMember)) {
                var remaining = members.stream().filter(id -> !staffMember(id)).toList();
                if (remaining.isEmpty()) continue;
                if (staffMember(members.getFirst())) row.setAvatar(null);
                if (row.getMemberInfos() != null) {
                    var infos = new ArrayList<RankItemVO.MemberInfo>();
                    for (int i = 0; i < Math.min(members.size(), row.getMemberInfos().size()); i++) {
                        if (!staffMember(members.get(i))) infos.add(row.getMemberInfos().get(i));
                    }
                    row.setMemberInfos(infos);
                }
                // GPLT team cells carry a per-member maximum multiplied by the original roster size.
                if (row.getProblemStatus() != null) row.getProblemStatus().values().forEach(cell -> {
                    if (cell.getMaxScore() != null) cell.setMaxScore(cell.getMaxScore() / members.size() * remaining.size());
                });
                row.setMemberIds(remaining);
                row.setMembers(remaining.stream().map(id -> memberNames.getOrDefault(id, "")).collect(Collectors.joining(", ")));
            }
            visible.add(row);
        }
        return visible;
    }

    boolean isStaffAuthor(SubmitRecord r) {
        return (r.getUserId() != null && siteUsers.contains(r.getUserId()))
                || (r.getExternalMemberId() != null && importedMembers.contains(r.getExternalMemberId()));
    }

    boolean hidesSubmission(SubmitRecord r, boolean team, boolean personalScores) {
        return ((!team || personalScores) && isStaffAuthor(r))
                || (r.getSignupTeamId() != null && hiddenTeams.contains(r.getSignupTeamId()))
                || (r.getExternalParticipantId() != null && hiddenImports.contains(r.getExternalParticipantId()));
    }

    void constrainSubmissions(QueryWrapper<SubmitRecord> query, boolean team, boolean personalScores) {
        // A mixed team's shared account remains part of the team result. GPLT has individual scores.
        if (!team || personalScores) {
            exclude(query, "user_id", siteUsers);
            exclude(query, "external_member_id", importedMembers);
        }
        exclude(query, "external_participant_id", hiddenImports);
        exclude(query, "signup_team_id", hiddenTeams);
    }

    private static void exclude(QueryWrapper<SubmitRecord> query, String field, Set<Long> ids) {
        if (!ids.isEmpty()) query.and(part -> part.isNull(field).or().notIn(field, ids));
    }
}
