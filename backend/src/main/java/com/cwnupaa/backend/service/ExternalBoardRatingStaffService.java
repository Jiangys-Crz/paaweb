package com.cwnupaa.backend.service;

import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class ExternalBoardRatingStaffService {
    public record StaffUser(long userId, String userName, String realName, String role) {}
    public record Settings(List<StaffUser> staff, Boolean ratingEnabled, boolean defaultEnabled) {}
    public record Assignments(List<Long> setterIds, List<Long> testerIds, Boolean ratingEnabled) {}
    private record Assignment(long userId, String role) {}
    private record BoardSettings(Boolean override, boolean automatic) {}
    private static final Pattern PRACTICE = Pattern.compile("热身|练习|\\bwarm[\\s_-]*up\\b|\\bpractice\\b", Pattern.CASE_INSENSITIVE);

    public static boolean ratingEnabled(Boolean override, String boardName, String eventName) {
        if (override != null) return override;
        return !PRACTICE.matcher(Objects.toString(boardName, "") + " " + Objects.toString(eventName, "")).find();
    }

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final RatingService ratings;
    private final RatingCompositionMapper compositions;

    public ExternalBoardRatingStaffService(JdbcTemplate jdbc, RatingService ratings, RatingCompositionMapper compositions) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.ratings = ratings;
        this.compositions = compositions;
    }

    private BoardSettings requireBoard(long boardId, boolean lock) {
        if (lock) jdbc.queryForList("SELECT board_id FROM external_board WHERE board_id=? FOR UPDATE", Long.class, boardId);
        var boards = jdbc.query("""
                SELECT b.rating_enabled, b.name, e.name FROM external_board b LEFT JOIN event e USING(event_id)
                WHERE b.board_id=?
                """, (rs, n) -> new BoardSettings((Boolean) rs.getObject(1), ratingEnabled(null, rs.getString(2), rs.getString(3))), boardId);
        if (boards.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在");
        return boards.getFirst();
    }

    @Transactional(readOnly = true)
    public Settings get(long boardId) {
        var board = requireBoard(boardId, false);
        return new Settings(readStaff(boardId), board.override, board.automatic);
    }

    private List<StaffUser> readStaff(long boardId) {
        return jdbc.query("""
                SELECT u.user_id, u.user_name, u.real_name, s.role
                FROM external_board_rating_staff s JOIN users u ON u.user_id = s.user_id
                WHERE s.board_id = ? ORDER BY s.role, u.real_name, u.user_id
                """, (rs, n) -> new StaffUser(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)), boardId);
    }

    @Transactional
    public Settings update(long boardId, Assignments request) {
        if (request == null || request.setterIds() == null || request.testerIds() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提交完整的出题人和验题人名单");
        Set<Assignment> wanted = new LinkedHashSet<>();
        addAssignments(wanted, request.setterIds(), "setter");
        addAssignments(wanted, request.testerIds(), "tester");
        // A replay writes child rows referencing every eligible board. Acquire its lock before a board row lock.
        compositions.lockRatingRefresh();
        var board = requireBoard(boardId, true);
        var users = readStaff(boardId);
        var current = users.stream().map(user -> new Assignment(user.userId(), user.role())).collect(Collectors.toSet());
        boolean changedPolicy = !Objects.equals(board.override, request.ratingEnabled());
        if (!changedPolicy && current.equals(wanted)) return new Settings(users, board.override, board.automatic);

        var addedUsers = wanted.stream().map(Assignment::userId).collect(Collectors.toSet());
        addedUsers.removeAll(current.stream().map(Assignment::userId).collect(Collectors.toSet()));
        if (!addedUsers.isEmpty()) {
            Integer count = named.queryForObject("SELECT COUNT(*) FROM users WHERE user_id IN (:ids) AND account_status='normal'",
                    Map.of("ids", addedUsers), Integer.class);
            if (count == null || count != addedUsers.size())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "名单中有不存在或不可选的站内用户，请重新选择");
        }
        var removed = new HashSet<>(current);
        removed.removeAll(wanted);
        jdbc.batchUpdate("DELETE FROM external_board_rating_staff WHERE board_id=? AND user_id=? AND role=?",
                removed.stream().map(row -> new Object[]{boardId, row.userId(), row.role()}).toList());
        wanted.removeAll(current);
        jdbc.batchUpdate("INSERT INTO external_board_rating_staff (board_id,user_id,role) VALUES (?,?,?)",
                wanted.stream().map(row -> new Object[]{boardId, row.userId(), row.role()}).toList());
        if (changedPolicy) jdbc.update("UPDATE external_board SET rating_enabled=? WHERE board_id=?", request.ratingEnabled(), boardId);
        ratings.refreshAllRatings();
        return new Settings(readStaff(boardId), request.ratingEnabled(), board.automatic);
    }

    private static void addAssignments(Set<Assignment> into, List<Long> ids, String role) {
        for (Long id : ids) {
            if (id == null || id <= 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "名单中存在无效用户");
            into.add(new Assignment(id, role));
        }
    }
}
