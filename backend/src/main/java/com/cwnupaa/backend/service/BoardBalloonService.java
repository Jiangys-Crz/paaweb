package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.EventProblem;
import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

@Service
public class BoardBalloonService {
    public static final Duration SESSION_AGE = Duration.ofHours(12);
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9_.@-]{1,64}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern ORGANIZATION = Pattern.compile("(?:(?:school|university):[1-9][0-9]{0,18}|imported:[0-9a-f]{32})");
    private static final String FIRST_AC = """
            WITH accepted AS (
                SELECT s.submit_record_id AS submission_id, ep.relation_id AS problem_relation_id,
                       CASE WHEN imported.participant_id IS NOT NULL THEN -imported.participant_id
                            WHEN e.is_team = 1 THEN s.signup_team_id ELSE s.user_id END AS participant_id,
                       s.submit_time
                FROM submit_record s
                JOIN external_board b ON b.board_id = s.board_id
                LEFT JOIN event e ON e.event_id = b.event_id
                JOIN event_problem ep ON ep.board_id = s.board_id AND ep.active
                    AND (ep.relation_id = s.problem_relation_id
                        OR (s.problem_relation_id IS NULL AND ep.display_id = s.problem_id))
                LEFT JOIN signup_team t ON e.is_team = 1 AND t.event_id = e.event_id
                    AND t.signup_id = s.signup_team_id AND t.status = 'approved'
                LEFT JOIN signup_personal p ON COALESCE(e.is_team, 0) <> 1 AND p.event_id = e.event_id
                    AND p.user_id = s.user_id AND p.status = 'approved'
                LEFT JOIN external_board_participant imported ON b.event_id IS NULL AND imported.board_id = b.board_id
                    AND imported.participant_id = s.external_participant_id
                WHERE b.board_id = :board AND LOWER(s.result) IN ('accepted', 'ac', 'correct')
                    AND COALESCE(t.signup_id, p.signup_id, imported.participant_id) IS NOT NULL
                    AND s.submit_time BETWEEN COALESCE(b.actual_start_time, e.event_start, s.submit_time)
                                          AND COALESCE(b.actual_end_time, e.event_end, s.submit_time)
            ), first_ac AS (
                SELECT DISTINCT ON (participant_id, problem_relation_id) submission_id, problem_relation_id, participant_id
                FROM accepted ORDER BY participant_id, problem_relation_id, submit_time, submission_id
            )
            """;
    private static final String TASK_DETAILS = """
            SELECT task.submission_id, COALESCE(-imported.participant_id, task.participant_id) AS participant_id,
                   ep.display_id AS problem_id, task.runner_id, task.completed_at,
                   COALESCE(r.display_name, '') AS runner_name,
                   COALESCE(imported.name, t.team_name, u.real_name, '#' || CAST(task.participant_id AS VARCHAR)) AS participant,
                   COALESCE(imported_members.names, m.name, teammates.names, NULLIF(BTRIM(u.real_name), '')) AS recipient_name,
                   COALESCE(m.board_seat, ticket.seat_number, m.legacy_seat,
                            NULLIF(BTRIM(t.seat_number), ''), NULLIF(BTRIM(p.seat_number), '')) AS seat_number,
                   COALESCE(c.color, ep.source_color) AS color
            FROM tasks task
            JOIN submit_record s ON s.submit_record_id = task.submission_id AND s.board_id = :board
            JOIN event_problem ep ON ep.board_id = :board AND ep.relation_id = task.problem_relation_id AND ep.active
            LEFT JOIN event e ON e.event_id = s.event_id
            LEFT JOIN external_board_participant imported ON s.event_id IS NULL AND imported.board_id = s.board_id
                AND imported.participant_id = s.external_participant_id
            LEFT JOIN LATERAL (
                SELECT STRING_AGG(NULLIF(BTRIM(im.name), ''), '、' ORDER BY im.position, im.member_id) AS names
                FROM external_board_participant_member im WHERE im.participant_id = imported.participant_id
                    AND (s.external_member_id IS NULL OR im.member_id = s.external_member_id)
            ) imported_members ON TRUE
            LEFT JOIN signup_team t ON e.is_team = 1 AND t.event_id = e.event_id AND t.signup_id = task.participant_id
            LEFT JOIN LATERAL (
                SELECT NULLIF(BTRIM(member.real_name), '') AS name, mt.seat_number AS board_seat,
                       NULLIF(BTRIM(d.seat_number), '') AS legacy_seat
                FROM signup_team_detail d
                LEFT JOIN users member ON member.user_id = d.user_id
                LEFT JOIN external_board_admission_credential mt ON mt.board_id = :board
                    AND mt.team_signup_id = t.signup_id AND mt.team_detail_id = d.detail_id
                WHERE d.signup_team_id = t.signup_id AND d.user_id = s.user_id
                ORDER BY (mt.seat_number IS NULL), (NULLIF(BTRIM(d.seat_number), '') IS NULL),
                         d.member_order NULLS LAST, d.detail_id LIMIT 1
            ) m ON TRUE
            LEFT JOIN LATERAL (
                SELECT STRING_AGG(NULLIF(BTRIM(member.real_name), ''), '、' ORDER BY d.member_order NULLS LAST, d.detail_id) AS names
                FROM signup_team_detail d JOIN users member ON member.user_id = d.user_id
                WHERE s.user_id IS NULL AND d.signup_team_id = t.signup_id
            ) teammates ON TRUE
            LEFT JOIN signup_personal p ON COALESCE(e.is_team, 0) <> 1 AND p.event_id = e.event_id AND p.user_id = task.participant_id
            LEFT JOIN users u ON u.user_id = p.user_id
            LEFT JOIN external_board_admission_credential ticket ON ticket.board_id = :board
                AND (ticket.personal_signup_id = p.signup_id OR (ticket.team_signup_id = t.signup_id AND ticket.team_detail_id IS NULL))
            LEFT JOIN external_board_balloon_color c ON c.board_id = :board AND c.problem_relation_id = ep.relation_id
            LEFT JOIN external_board_balloon_runner r ON r.board_id = :board AND r.runner_id = task.runner_id
            ORDER BY task.completed_at DESC NULLS LAST, s.submit_time, task.submission_id
            """;
    private static final String PARTICIPANT_ORGANIZATIONS = """
            board_event AS (
                SELECT e.event_id, e.is_team FROM external_board b JOIN event e ON b.event_id = e.event_id
                WHERE b.board_id = :board
            ), participants AS (
                SELECT t.signup_id AS participant_id, first_member.user_id
                FROM board_event e JOIN signup_team t ON e.is_team = 1 AND t.event_id = e.event_id AND t.status = 'approved'
                JOIN LATERAL (
                    SELECT d.user_id FROM signup_team_detail d JOIN users member ON member.user_id = d.user_id
                    WHERE d.signup_team_id = t.signup_id
                    ORDER BY d.member_order NULLS LAST, d.detail_id LIMIT 1
                ) first_member ON TRUE
                UNION ALL
                SELECT p.user_id AS participant_id, p.user_id
                FROM board_event e JOIN signup_personal p ON COALESCE(e.is_team, 0) <> 1
                    AND p.event_id = e.event_id AND p.status = 'approved'
            ), participant_organizations AS (
                SELECT p.participant_id,
                       CASE WHEN :display = 'university' AND u.university_id IS NOT NULL THEN 'university:' || CAST(u.university_id AS VARCHAR)
                            ELSE 'school:' || CAST(s.school_id AS VARCHAR) END AS organization_key,
                       CASE WHEN :display = 'university' THEN COALESCE(u.university_name, s.school_name)
                            ELSE s.school_name END AS organization_name,
                       CASE WHEN :display = 'university' THEN COALESCE(u.university_name, s.school_name)
                            WHEN u.university_name IS NOT NULL THEN u.university_name || ' · ' || s.school_name
                            ELSE s.school_name END AS organization_label
                FROM participants p
                JOIN users member ON member.user_id = p.user_id
                JOIN major m ON m.major_id = member.major_id
                JOIN school s ON s.school_id = m.school_id
                LEFT JOIN university u ON u.university_id = s.university_id
                UNION ALL
                SELECT -imported.participant_id, 'imported:' || MD5(imported.organization),
                       imported.organization, imported.organization
                FROM external_board_participant imported
                JOIN external_board b ON b.board_id = imported.board_id AND b.event_id IS NULL
                WHERE b.board_id = :board AND NULLIF(BTRIM(imported.organization), '') IS NOT NULL
            )
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ExternalBoardMapper boards;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String dummyPassword = passwords.encode(UUID.randomUUID().toString());
    private final SecureRandom random = new SecureRandom();
    private final Semaphore passwordChecks = new Semaphore(8);
    private final Cache<String, AtomicInteger> loginAttempts = Caffeine.newBuilder().maximumSize(20_000)
            .expireAfterWrite(Duration.ofMinutes(1)).build();

    public BoardBalloonService(NamedParameterJdbcTemplate jdbc, ExternalBoardMapper boards) {
        this.jdbc = jdbc;
        this.boards = boards;
    }

    public record Runner(long id, String username, String displayName) {}
    public record RunnerImport(String username, String password, String displayName) {}
    private record RunnerFields(String username, String displayName) {}
    public record Problem(String id, String name, String sourceColor, String customColor) {
        @JsonGetter("color")
        public String color() { return customColor != null ? customColor : sourceColor; }
    }
    public record ColorSetting(String problemId, String color) {}
    public record OrganizationOption(String value, String label) {}
    private record ParticipantOrganization(String name, OrganizationOption option) {}
    public record Task(long submissionId, String problemId, String participant, String recipientName, String seatNumber, String color,
                       Long runnerId, String runnerName, String status,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String organization,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String organizationKey) {}
    public record AdminSnapshot(String name, List<Runner> runners, List<Problem> problems, List<Task> tasks,
                                String organizationDisplay, List<OrganizationOption> organizations, int pendingCount) {}
    public record RunnerSnapshot(String name, Runner runner, List<Task> tasks) {}

    public static String cookieName(long boardId) {
        return "board_balloon_" + boardId;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminSnapshot adminSnapshot(long boardId, String organization) {
        String selected = organizationKey(organization);
        ExternalBoard board = requireBoard(boardId, false);
        String display = organizationDisplay(board);
        Map<String, Long> params = Map.of("board", boardId);
        var runners = jdbc.query("""
                SELECT runner_id, username, display_name FROM external_board_balloon_runner
                WHERE board_id = :board AND deleted_at IS NULL ORDER BY display_name, username
                """, params, (row, i) -> readRunner(row));
        var problems = jdbc.query("""
                SELECT DISTINCT ON (ep.display_id) ep.display_id, ep.problem, ep.source_color, c.color FROM event_problem ep
                LEFT JOIN external_board_balloon_color c ON c.board_id = ep.board_id AND c.problem_relation_id = ep.relation_id
                WHERE ep.board_id = :board AND ep.active AND ep.display_id IS NOT NULL ORDER BY ep.display_id, ep.relation_id
                """, params, (row, i) -> new Problem(row.getString("display_id"), row.getString("problem"),
                        row.getString("source_color"), row.getString("color")));
        Map<Long, ParticipantOrganization> participantOrganizations = new HashMap<>();
        jdbc.query("WITH " + PARTICIPANT_ORGANIZATIONS + " SELECT * FROM participant_organizations",
                Map.of("board", boardId, "display", display), row -> {
            var option = new OrganizationOption(row.getString("organization_key"), row.getString("organization_label"));
            participantOrganizations.put(row.getLong("participant_id"), new ParticipantOrganization(row.getString("organization_name"), option));
        });
        var tasks = jdbc.query(FIRST_AC + """
                , tasks AS (
                    SELECT a.submission_id, a.problem_relation_id, a.participant_id, NULL AS runner_id, NULL AS completed_at
                    FROM first_ac a WHERE NOT EXISTS (
                        SELECT 1 FROM external_board_balloon_delivery d WHERE d.board_id = :board
                          AND (d.submission_id = a.submission_id OR (d.participant_id = a.participant_id AND d.problem_relation_id = a.problem_relation_id))
                    )
                    UNION ALL
                    SELECT submission_id, problem_relation_id, participant_id, runner_id, completed_at
                    FROM external_board_balloon_delivery WHERE board_id = :board
                )
                """ + TASK_DETAILS, params, (row, i) -> readTask(row, participantOrganizations.get(row.getLong("participant_id"))));
        var organizations = participantOrganizations.values().stream().map(ParticipantOrganization::option).distinct()
                .sorted(Comparator.comparing(OrganizationOption::label).thenComparing(OrganizationOption::value)).toList();
        if (selected != null) {
            tasks = tasks.stream().filter(task -> task.runnerId() != null || selected.equals(task.organizationKey())).toList();
        }
        int pendingCount = Math.toIntExact(tasks.stream().filter(task -> task.runnerId() == null).count());
        return new AdminSnapshot(board.getName(), runners, problems, tasks, display, organizations, pendingCount);
    }

    public RunnerSnapshot runnerSnapshot(long boardId, String token) {
        ExternalBoard board = requireBoard(boardId, false);
        Runner runner = requireRunner(boardId, token);
        var tasks = jdbc.query("""
                WITH tasks AS (
                    SELECT submission_id, problem_relation_id, participant_id, runner_id, completed_at
                    FROM external_board_balloon_delivery WHERE board_id = :board AND runner_id = :runner
                )
                """ + TASK_DETAILS, Map.of("board", boardId, "runner", runner.id()), TASK_MAPPER);
        return new RunnerSnapshot(board.getName(), runner, tasks);
    }

    @Transactional
    public int importRunners(long boardId, List<RunnerImport> accounts) {
        if (accounts == null || accounts.isEmpty() || accounts.size() > 100)
            throw bad("每次可导入 1 至 100 个气球分发员");
        Set<String> usernames = new HashSet<>();
        for (RunnerImport account : accounts) {
            if (account == null) throw bad("气球分发员记录无效");
            String username = runnerFields(account, true).username();
            if (!usernames.add(username)) throw bad("导入表中账号重复：" + username);
        }
        requireBoard(boardId, false);
        for (RunnerImport account : accounts.stream().sorted(Comparator.comparing(a -> username(a.username()))).toList()) {
            var fields = runnerFields(account, true);
            long runnerId = jdbc.queryForObject("""
                    INSERT INTO external_board_balloon_runner (board_id, username, display_name, password_hash)
                    VALUES (:board, :username, :name, :hash)
                    ON CONFLICT (board_id, username) WHERE deleted_at IS NULL DO UPDATE
                      SET display_name = EXCLUDED.display_name, password_hash = EXCLUDED.password_hash
                    RETURNING runner_id
                    """, Map.of("board", boardId, "username", fields.username(), "name", fields.displayName(),
                    "hash", passwords.encode(account.password())), Long.class);
            revokeSessions(boardId, runnerId);
        }
        return accounts.size();
    }

    public void createRunner(long boardId, RunnerImport account) {
        var fields = runnerFields(account, true);
        requireBoard(boardId, false);
        try {
            jdbc.update("""
                    INSERT INTO external_board_balloon_runner (board_id, username, display_name, password_hash)
                    VALUES (:board, :username, :name, :hash)
                    """, Map.of("board", boardId, "username", fields.username(), "name", fields.displayName(),
                    "hash", passwords.encode(account.password())));
        } catch (DuplicateKeyException ex) {
            throw runnerConflict();
        }
    }

    @Transactional
    public void updateRunner(long boardId, long runnerId, RunnerImport account) {
        var fields = runnerFields(account, false);
        var params = new HashMap<String, Object>(Map.of("board", boardId, "runner", runnerId,
                "username", fields.username(), "name", fields.displayName()));
        boolean resetPassword = account.password() != null && !account.password().isEmpty();
        if (resetPassword) params.put("hash", passwords.encode(account.password()));
        try {
            int updated = jdbc.update("UPDATE external_board_balloon_runner SET username = :username, display_name = :name"
                    + (resetPassword ? ", password_hash = :hash" : "")
                    + " WHERE board_id = :board AND runner_id = :runner AND deleted_at IS NULL", params);
            if (updated == 0) throw runnerNotFound();
            if (resetPassword) revokeSessions(boardId, runnerId);
        } catch (DuplicateKeyException ex) {
            throw runnerConflict();
        }
    }

    @Transactional
    public void deleteRunner(long boardId, long runnerId) {
        requireBoard(boardId, true);
        var params = Map.of("board", boardId, "runner", runnerId);
        int updated = jdbc.update("""
                UPDATE external_board_balloon_runner SET deleted_at = CURRENT_TIMESTAMP
                WHERE board_id = :board AND runner_id = :runner AND deleted_at IS NULL
                """, params);
        if (updated == 0) throw runnerNotFound();
        revokeSessions(boardId, runnerId);
        jdbc.update("""
                DELETE FROM external_board_balloon_delivery
                WHERE board_id = :board AND runner_id = :runner AND completed_at IS NULL
                """, params);
    }

    private void revokeSessions(long boardId, long runnerId) {
        jdbc.update("DELETE FROM external_board_balloon_session WHERE board_id = :board AND runner_id = :runner",
                Map.of("board", boardId, "runner", runnerId));
    }

    private static RunnerFields runnerFields(RunnerImport account, boolean passwordRequired) {
        if (account == null) throw bad("气球分发员记录无效");
        String username = username(account.username());
        String name = account.displayName() == null ? "" : account.displayName().trim();
        boolean hasPassword = account.password() != null && !account.password().isEmpty();
        if (!USERNAME.matcher(username).matches() || ((passwordRequired || hasPassword) && !validPassword(account.password()))
                || name.length() > 100)
            throw bad("账号须为 1–64 位字母、数字或 . _ @ -，密码至少 6 个字符且最多 72 字节，姓名最多 100 字");
        return new RunnerFields(username, name.isEmpty() ? username : name);
    }

    private static ResponseStatusException runnerConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "此外榜已有同名分发员账号");
    }

    private static ResponseStatusException runnerNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "此外榜没有该分发员账号");
    }

    @Transactional
    public void setColors(long boardId, List<ColorSetting> colors) {
        requireBoard(boardId, true);
        if (colors == null || colors.isEmpty() || colors.size() > 300) throw bad("每次可设置 1 至 300 道题目的颜色");
        Map<String, Long> problems = new HashMap<>();
        jdbc.query("SELECT display_id, relation_id FROM event_problem WHERE board_id = :board AND active ORDER BY relation_id",
                Map.of("board", boardId), row -> { problems.putIfAbsent(row.getString("display_id"), row.getLong("relation_id")); });
        Set<String> ids = new HashSet<>();
        for (ColorSetting entry : colors) {
            if (entry == null || entry.problemId() == null || !problems.containsKey(entry.problemId()) || !ids.add(entry.problemId()))
                throw bad("题号无效或重复，请使用本外榜的题号");
            long relationId = problems.get(entry.problemId());
            String color = entry.color() == null ? "" : entry.color().trim().toUpperCase(Locale.ROOT);
            if (color.isEmpty()) {
                jdbc.update("DELETE FROM external_board_balloon_color WHERE board_id = :board AND problem_relation_id = :problem",
                        Map.of("board", boardId, "problem", relationId));
            } else {
                if (!EventProblem.BALLOON_COLOR.matcher(color).matches()) throw bad("颜色格式应为 #RRGGBB");
                jdbc.update("""
                        INSERT INTO external_board_balloon_color (board_id, problem_relation_id, color) VALUES (:board, :problem, :color)
                        ON CONFLICT (board_id, problem_relation_id) DO UPDATE SET color = EXCLUDED.color
                        """, Map.of("board", boardId, "problem", relationId, "color", color));
            }
        }
    }

    @Transactional
    public void assign(long boardId, long submissionId, long runnerId, String organization) {
        String selected = organizationKey(organization);
        ExternalBoard board = requireBoard(boardId, true);
        Map<String, Object> params = new HashMap<>(Map.of("board", boardId, "submission", submissionId, "runner", runnerId));
        String organizations = "";
        String matchOrganization = "";
        if (selected != null) {
            params.put("display", organizationDisplay(board));
            params.put("organization", selected);
            organizations = ", " + PARTICIPANT_ORGANIZATIONS;
            matchOrganization = """
                     AND EXISTS (SELECT 1 FROM participant_organizations o
                                 WHERE o.participant_id = a.participant_id AND o.organization_key = :organization)
                    """;
        }
        int count = jdbc.update(FIRST_AC + organizations + """
                INSERT INTO external_board_balloon_delivery (board_id, participant_id, problem_relation_id, submission_id, runner_id)
                SELECT :board, a.participant_id, a.problem_relation_id, a.submission_id, r.runner_id
                FROM first_ac a JOIN external_board_balloon_runner r ON r.board_id = :board AND r.runner_id = :runner
                WHERE a.submission_id = :submission AND r.deleted_at IS NULL
                """ + matchOrganization + " ON CONFLICT DO NOTHING", params);
        if (count == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已变化或分发员不属于此外榜，请刷新后重试");
    }

    public void complete(long boardId, long submissionId, String token, boolean administrator) {
        Map<String, Object> params = new HashMap<>();
        params.put("board", boardId);
        params.put("submission", submissionId);
        if (!administrator) params.put("runner", requireRunner(boardId, token).id());
        int updated = jdbc.update("""
                UPDATE external_board_balloon_delivery SET completed_at = COALESCE(completed_at, CURRENT_TIMESTAMP)
                WHERE board_id = :board AND submission_id = :submission AND EXISTS (
                    SELECT 1 FROM event_problem ep WHERE ep.board_id = :board AND ep.active
                        AND ep.relation_id = external_board_balloon_delivery.problem_relation_id
                )
                """ + (administrator ? "" : " AND runner_id = :runner"), params);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到可确认的分发任务");
    }

    public String login(long boardId, String account, String password, String source) {
        requireBoard(boardId, false);
        String username = username(account);
        if (!USERNAME.matcher(username).matches() || !validPassword(password)) throw bad("请输入有效的账号和密码");
        int sourceAttempts = loginAttempts.get(boardId + ":ip:" + source, key -> new AtomicInteger()).incrementAndGet();
        int accountAttempts = loginAttempts.get(boardId + ":account:" + username, key -> new AtomicInteger()).incrementAndGet();
        if (sourceAttempts > 180 || accountAttempts > 15 || !passwordChecks.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "登录尝试过于频繁，请稍后重试");
        String hash;
        try {
            hash = jdbc.queryForList("""
                    SELECT password_hash FROM external_board_balloon_runner
                    WHERE board_id = :board AND username = :username AND deleted_at IS NULL
                    """, Map.of("board", boardId, "username", username), String.class).stream().findFirst().orElse(null);
            if (!passwords.matches(password, hash == null ? dummyPassword : hash) || hash == null) throw credentials();
        } finally {
            passwordChecks.release();
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var params = Map.of("board", boardId, "username", username, "hash", hash, "token", digest(token),
                "seconds", SESSION_AGE.toSeconds());
        int created = jdbc.update("""
                INSERT INTO external_board_balloon_session (token_hash, board_id, runner_id, expires_at)
                SELECT :token, r.board_id, r.runner_id, CURRENT_TIMESTAMP + :seconds * INTERVAL '1 second'
                FROM external_board_balloon_runner r
                WHERE r.board_id = :board AND r.username = :username AND r.password_hash = :hash AND r.deleted_at IS NULL
                FOR SHARE OF r
                """, params);
        if (created == 0) throw credentials();
        jdbc.update("""
                DELETE FROM external_board_balloon_session s USING external_board_balloon_runner r
                WHERE s.board_id = :board AND s.runner_id = r.runner_id AND r.board_id = s.board_id
                  AND r.username = :username AND s.expires_at <= CURRENT_TIMESTAMP
                """, params);
        return token;
    }

    public void logout(long boardId, String token) {
        if (token != null && TOKEN.matcher(token).matches())
            jdbc.update("DELETE FROM external_board_balloon_session WHERE board_id = :board AND token_hash = :token",
                    Map.of("board", boardId, "token", digest(token)));
    }

    private Runner requireRunner(long boardId, String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw noSession();
        return jdbc.query("""
                SELECT r.runner_id, r.username, r.display_name FROM external_board_balloon_session s
                JOIN external_board_balloon_runner r ON r.board_id = s.board_id AND r.runner_id = s.runner_id
                WHERE s.board_id = :board AND s.token_hash = :token AND s.expires_at > CURRENT_TIMESTAMP AND r.deleted_at IS NULL
                """, Map.of("board", boardId, "token", digest(token)), (row, i) -> readRunner(row))
                .stream().findFirst().orElseThrow(BoardBalloonService::noSession);
    }

    private ExternalBoard requireBoard(long boardId, boolean lock) {
        ExternalBoard board = lock ? boards.lockById(boardId) : boards.selectById(boardId);
        if (board == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在");
        return board;
    }

    private static Runner readRunner(ResultSet row) throws SQLException {
        return new Runner(row.getLong(1), row.getString(2), row.getString(3));
    }

    private static final RowMapper<Task> TASK_MAPPER = (row, i) -> readTask(row, null);

    private static Task readTask(ResultSet row, ParticipantOrganization organization) throws SQLException {
        Long runner = row.getObject("runner_id", Long.class);
        String status = runner == null ? "PENDING" : row.getTimestamp("completed_at") == null ? "ASSIGNED" : "COMPLETED";
        return new Task(row.getLong("submission_id"), row.getString("problem_id"), row.getString("participant"),
                row.getString("recipient_name"), row.getString("seat_number"), row.getString("color"), runner, row.getString("runner_name"), status,
                organization == null ? null : organization.name(), organization == null ? null : organization.option().value());
    }

    private static String organizationDisplay(ExternalBoard board) {
        return "university".equals(board.getOrganizationDisplay()) ? "university" : "school";
    }

    private static String organizationKey(String value) {
        if (value == null || value.isBlank()) return null;
        if (!ORGANIZATION.matcher(value).matches()) throw bad("请选择有效的参赛单位");
        return value;
    }

    private static boolean validPassword(String value) {
        return value != null && !value.isBlank() && value.length() >= 6 && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private static String username(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException credentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "气球分发员账号或密码错误");
    }

    private static ResponseStatusException noSession() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请登录气球分发员账号");
    }
}
