package com.cwnupaa.backend.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class ExternalBoardRatingIdentities {
    private final JdbcTemplate jdbc;

    public ExternalBoardRatingIdentities(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record Match(long user, String group) {}

    // Preserve leading zeroes, internal spaces, and case. Only fold full-width ASCII student ID characters.
    private static final String FULLWIDTH_ID = "０１２３４５６７８９ＡＢＣＤＥＦＧＨＩＪＫＬＭＮＯＰＱＲＳＴＵＶＷＸＹＺａｂｃｄｅｆｇｈｉｊｋｌｍｎｏｐｑｒｓｔｕｖｗｘｙｚ";
    private static final String ASCII_ID = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final String EDGE_SPACES = " \t\r\n\u00a0\u3000";

    Map<Long, Match> matches(long boardId) {
        Map<Long, Match> result = new HashMap<>();
        var parameters = Map.of("board", boardId, "padding", EDGE_SPACES, "wide", FULLWIDTH_ID, "ascii", ASCII_ID);
        new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT m.member_id, MIN(u.user_id), p.participant_type
                FROM external_board_participant p
                JOIN external_board_participant_member m USING(participant_id)
                JOIN users u ON translate(btrim(u.number_id, :padding), :wide, :ascii)
                              = translate(btrim(m.number_id, :padding), :wide, :ascii)
                            AND btrim(u.real_name, :padding) = btrim(m.name, :padding)
                JOIN major a ON a.major_id = u.major_id
                JOIN school s ON s.school_id = a.school_id
                JOIN university v ON v.university_id = s.university_id
                WHERE p.board_id = :board AND btrim(m.number_id, :padding) <> ''
                  AND btrim(m.name, :padding) <> '' AND btrim(p.organization, :padding) <> ''
                  AND (btrim(p.organization, :padding) = btrim(v.university_name, :padding)
                       OR (btrim(p.organization, :padding) = btrim(s.school_name, :padding)
                           AND NOT EXISTS (SELECT 1 FROM school other
                                           WHERE btrim(other.school_name, :padding) = btrim(s.school_name, :padding)
                                             AND other.university_id <> s.university_id)
                           AND NOT EXISTS (SELECT 1 FROM university other
                                           WHERE btrim(other.university_name, :padding) = btrim(s.school_name, :padding)
                                             AND other.university_id <> s.university_id)))
                GROUP BY m.member_id, p.participant_type HAVING COUNT(DISTINCT u.user_id) = 1
                """, parameters, (RowCallbackHandler) rs ->
                    result.put(-rs.getLong(1), new Match(rs.getLong(2), rs.getString(3))));
        return result;
    }

    Map<Long, String> signupGroups(Long eventId) {
        if (eventId == null) return Map.of();
        // Older imported rosters could omit the division. Recover it only from a unique approved signup.
        var groups = new HashMap<Long, String>();
        var ambiguous = new HashSet<Long>();
        jdbc.query("""
            SELECT user_id,btrim(type) FROM signup_personal WHERE event_id=? AND status='approved'
            UNION
            SELECT d.user_id,btrim(t.type) FROM signup_team t JOIN signup_team_detail d ON d.signup_team_id=t.signup_id
            WHERE t.event_id=? AND t.status='approved'
            """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                long user = r.getLong(1);
                String division = r.getString(2);
                if (ContestRatingRound.actualDivision(division) && groups.putIfAbsent(user, division) != null) ambiguous.add(user);
            }, eventId, eventId);
        groups.keySet().removeAll(ambiguous);
        return groups;
    }

    private static final Pattern LANGUAGE_TRACK = Pattern.compile(
            "(?:C(?:/C)?[+][+]|C语言|Java|Python)(?:程序设计|软件开发|语言)?(?:[ ·_-]*(?:大学)?[ABC]组|[ ·_-]*(?:组|赛道|类))?",
            Pattern.CASE_INSENSITIVE);

    Map<Long,String> languageAwardTracks(long boardId, Set<Long> rowIds) {
        var tracks = new HashMap<Long,String>();
        var overlaps = new HashSet<Long>();
        jdbc.query("""
            SELECT m.participant_id,g.name FROM external_board_award_group g
            JOIN external_board_award_group_member m USING(group_id) WHERE g.board_id=?
            """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                long id = rs.getLong(1);
                String name = rs.getString(2).strip();
                if (LANGUAGE_TRACK.matcher(name).matches() && tracks.putIfAbsent(id, name) != null) overlaps.add(id);
            }, boardId);
        return tracks.keySet().containsAll(rowIds) && java.util.Collections.disjoint(overlaps, rowIds) ? tracks : Map.of();
    }

    public Map<Long, Long> importedUsers(long boardId) {
        Map<Long, Long> ids = new HashMap<>();
        matches(boardId).forEach((member, match) -> ids.put(member, match.user()));
        return ids;
    }
}
