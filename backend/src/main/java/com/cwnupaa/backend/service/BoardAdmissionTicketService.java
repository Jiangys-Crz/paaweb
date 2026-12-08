package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class BoardAdmissionTicketService {
    public record Session(Long boardId, String name, boolean downloadOpen, LocalDateTime endTime) {}
    public record Owner(Long personalSignupId, Long teamSignupId, Long teamDetailId) {}
    public record Credential(String account, String password, String seat) {}
    public record AdminRow(Owner owner, String name, String school, String studentNumber, String teamName,
                           String account, String seat, boolean passwordSet) {}

    private static final String SESSIONS = """
            SELECT b.board_id, b.name, COALESCE(s.download_open, false) AS download_open,
                   COALESCE(b.actual_end_time, e.event_end) AS end_time
            FROM external_board b JOIN event e USING (event_id)
            LEFT JOIN external_board_admission_setting s USING (board_id)
            WHERE b.event_id = ?
            """;

    private static final String ADMIN_ROWS = """
            WITH context AS (SELECT event_id, is_team, CAST(? AS bigint) AS board_id FROM event WHERE event_id = ?),
            owners AS (
                SELECT p.signup_id AS personal_id, NULL::bigint AS team_id, NULL::bigint AS detail_id,
                    p.user_id, NULL::text AS team_name
                FROM signup_personal p JOIN context x USING (event_id)
                WHERE x.is_team = 0 AND p.status IS DISTINCT FROM 'rejected' AND p.status IS DISTINCT FROM 'cancelled'
                UNION ALL
                SELECT NULL, t.signup_id, NULL, NULL, t.team_name
                FROM signup_team t JOIN context x USING (event_id)
                WHERE x.is_team = 1 AND t.status IS DISTINCT FROM 'rejected' AND t.status IS DISTINCT FROM 'cancelled'
                UNION ALL
                SELECT NULL, t.signup_id, d.detail_id, d.user_id, t.team_name
                FROM signup_team t JOIN context x USING (event_id)
                JOIN signup_team_detail d ON d.signup_team_id = t.signup_id
                WHERE x.is_team = 1 AND t.status IS DISTINCT FROM 'rejected' AND t.status IS DISTINCT FROM 'cancelled'
            )
            SELECT o.personal_id, o.team_id, o.detail_id, o.team_name, u.real_name, u.number_id, v.university_name,
                c.contest_account AS account, c.seat_number AS seat, c.contest_password IS NOT NULL AS password_set
            FROM owners o CROSS JOIN context x
            LEFT JOIN users u ON u.user_id = o.user_id
            LEFT JOIN major m ON m.major_id = u.major_id
            LEFT JOIN school s ON s.school_id = m.school_id
            LEFT JOIN university v ON v.university_id = s.university_id
            LEFT JOIN external_board_admission_credential c ON c.board_id = x.board_id
                AND c.personal_signup_id IS NOT DISTINCT FROM o.personal_id
                AND c.team_signup_id IS NOT DISTINCT FROM o.team_id
                AND c.team_detail_id IS NOT DISTINCT FROM o.detail_id
            ORDER BY o.team_name NULLS FIRST, o.team_id, o.detail_id NULLS FIRST, v.university_name, u.number_id
            """;

    private final JdbcTemplate jdbc;
    private final ExternalBoardMapper boards;

    public BoardAdmissionTicketService(JdbcTemplate jdbc, ExternalBoardMapper boards) {
        this.jdbc = jdbc;
        this.boards = boards;
    }

    public ExternalBoard board(Long eventId, Long boardId, boolean lock) {
        if (eventId == null || boardId == null) return null;
        ExternalBoard board = lock ? boards.lockById(boardId) : boards.selectById(boardId);
        return board != null && eventId.equals(board.getEventId()) ? board : null;
    }

    public List<Session> sessions(Long eventId) {
        return sessionsWhere("", eventId);
    }

    public List<Session> sessionsForOwner(Long eventId, Owner owner) {
        if (owner.personalSignupId() != null) {
            return sessionsWhere("""
                    AND EXISTS (SELECT 1 FROM external_board_admission_credential c
                        WHERE c.board_id = b.board_id AND c.personal_signup_id = ?)
                    """, eventId, owner.personalSignupId());
        }
        return sessionsWhere("""
                AND EXISTS (SELECT 1 FROM external_board_admission_credential c WHERE c.board_id = b.board_id
                    AND c.team_signup_id = ? AND (c.team_detail_id IS NULL OR c.team_detail_id = ?))
                """, eventId, owner.teamSignupId(), owner.teamDetailId());
    }

    private List<Session> sessionsWhere(String predicate, Object... args) {
        return jdbc.query(SESSIONS + predicate + " ORDER BY COALESCE(b.actual_start_time, e.event_start), b.board_id",
                (row, ix) -> new Session(row.getLong("board_id"), row.getString("name"),
                        row.getBoolean("download_open"), row.getObject("end_time", LocalDateTime.class)), args);
    }

    public boolean isOpen(Long boardId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM external_board_admission_setting WHERE board_id = ? AND download_open)
                """, Boolean.class, boardId));
    }

    public void setOpen(Long boardId, boolean open) {
        jdbc.update("""
                INSERT INTO external_board_admission_setting (board_id, download_open) VALUES (?, ?)
                ON CONFLICT (board_id) DO UPDATE SET download_open = EXCLUDED.download_open
                """, boardId, open);
    }

    public String rules(Long boardId) {
        return jdbc.query("""
                SELECT rules FROM external_board_admission_setting WHERE board_id = ?
                """, rows -> rows.next() ? rows.getString(1) : null, boardId);
    }

    public void setRules(Long boardId, String rules) {
        jdbc.update("""
                INSERT INTO external_board_admission_setting (board_id, rules) VALUES (?, ?)
                ON CONFLICT (board_id) DO UPDATE SET rules = EXCLUDED.rules
                """, boardId, rules);
    }

    public List<AdminRow> adminRows(Long eventId, Long boardId) {
        return jdbc.query(ADMIN_ROWS, (row, ix) -> new AdminRow(
                new Owner(row.getObject("personal_id", Long.class), row.getObject("team_id", Long.class),
                        row.getObject("detail_id", Long.class)),
                row.getString("real_name"), row.getString("university_name"), row.getString("number_id"),
                row.getString("team_name"), row.getString("account"), row.getString("seat"), row.getBoolean("password_set")),
                boardId, eventId);
    }

    public String existingPassword(Long boardId, Owner owner) {
        return jdbc.query("""
                SELECT contest_password FROM external_board_admission_credential
                WHERE board_id = ? AND personal_signup_id IS NOT DISTINCT FROM ?
                    AND team_signup_id IS NOT DISTINCT FROM ? AND team_detail_id IS NOT DISTINCT FROM ?
                """, rows -> rows.next() ? rows.getString(1) : null, boardId,
                owner.personalSignupId(), owner.teamSignupId(), owner.teamDetailId());
    }

    public Credential credential(Long boardId, Owner owner) {
        var found = owner.personalSignupId() != null ? jdbc.query("""
                SELECT contest_account, contest_password, seat_number FROM external_board_admission_credential
                WHERE board_id = ? AND personal_signup_id = ?
                """, (row, ix) -> new Credential(row.getString(1), row.getString(2), row.getString(3)),
                boardId, owner.personalSignupId()) : jdbc.query("""
                SELECT contest_account, contest_password, seat_number FROM external_board_admission_credential
                WHERE board_id = ? AND team_signup_id = ? AND (team_detail_id = ? OR team_detail_id IS NULL)
                ORDER BY team_detail_id NULLS LAST LIMIT 1
                """, (row, ix) -> new Credential(row.getString(1), row.getString(2), row.getString(3)),
                boardId, owner.teamSignupId(), owner.teamDetailId());
        return found.isEmpty() ? null : found.getFirst();
    }

    public Map<Owner, String> accounts(Long boardId) {
        var accounts = new HashMap<Owner, String>();
        jdbc.query("""
                SELECT personal_signup_id, team_signup_id, team_detail_id, contest_account
                FROM external_board_admission_credential WHERE board_id = ?
                """, row -> {
            var owner = new Owner(row.getObject(1, Long.class), row.getObject(2, Long.class), row.getObject(3, Long.class));
            accounts.put(owner, row.getString(4));
        }, boardId);
        return accounts;
    }

    public String validateCredential(Credential credential) {
        if (credential.account().isBlank() || credential.password().isBlank() || credential.seat().isBlank()) {
            return "账号、密码与座位号均须填写";
        }
        if (credential.account().length() > 200 || credential.password().length() > 255 || credential.seat().length() > 255) {
            return "账号、密码或座位号过长";
        }
        return null;
    }

    public boolean claimedByImportedRoster(Long boardId, String account) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM external_board_participant_member m
                    JOIN external_board_participant p USING (participant_id)
                    WHERE p.board_id = ? AND m.contest_account = ?
                )
                """, Boolean.class, boardId, account));
    }

    public void save(Long boardId, Owner owner, Credential credential) {
        jdbc.update("""
                INSERT INTO external_board_admission_credential
                    (board_id, personal_signup_id, team_signup_id, team_detail_id, contest_account, contest_password, seat_number)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (board_id, personal_signup_id, team_signup_id, team_detail_id) DO UPDATE
                SET contest_account = EXCLUDED.contest_account, contest_password = EXCLUDED.contest_password, seat_number = EXCLUDED.seat_number
                """, boardId, owner.personalSignupId(), owner.teamSignupId(), owner.teamDetailId(),
                credential.account(), credential.password(), credential.seat());
    }
}
