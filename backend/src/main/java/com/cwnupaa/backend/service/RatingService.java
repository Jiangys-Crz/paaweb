package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import com.cwnupaa.backend.vo.LeaderboardVO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import static com.cwnupaa.backend.service.ContestRatingCalculator.State;
import static com.cwnupaa.backend.service.ContestRatingRound.Change;

@Service
public class RatingService {
    private final ExternalBoardService boards;
    private final ExternalBoardRatingIdentities identities;
    private final RatingCompositionMapper compositions;
    private final JdbcTemplate jdbc;

    public RatingService(ExternalBoardService boards, ExternalBoardRatingIdentities identities,
                         RatingCompositionMapper compositions, JdbcTemplate jdbc) {
        this.boards = boards;
        this.identities = identities;
        this.compositions = compositions;
        this.jdbc = jdbc;
    }

    record Contest(long id, String boardName, String eventName, Boolean enabled, LocalDateTime endedAt) {
        String title() {
            return eventName == null || eventName.equals(boardName) ? boardName : eventName + " - " + boardName;
        }
    }
    record Entry(Contest contest, long user, Change change) {}
    public record BoardPreview(long boardId, String outcome, int competitionUnits, int userEntries, int missingDivision) {}
    public record Preview(List<BoardPreview> boards, int ratedUsers, int userEntries, int highestRating) {}
    record Round(BoardPreview summary, Map<Long,Change> changes) {}
    private record Replay(List<Entry> entries, Preview preview) {}

    /** Run the exact production calculation without altering any table. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Preview previewAllRatings() { return replay().preview(); }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void refreshAllRatings() {
        compositions.lockRatingRefresh();
        var replay = replay();
        for (var board : replay.preview().boards()) {
            if (board.outcome().equals("pending") && Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM rating_board_result WHERE board_id=?)", Boolean.class, board.boardId())))
                throw new IllegalStateException("外榜仍有待评测提交，保留上一次完整积分记录：" + board.boardId());
        }
        persist(replay.entries(), null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void settleContestRating(Long eventId) {
        // Editing an early contest affects every subsequent contest's seed and peak.
        refreshAllRatings();
    }

    private Replay replay() {
        var contests = jdbc.query("""
            SELECT b.board_id, b.name, e.name, b.rating_enabled, COALESCE(b.actual_end_time,e.event_end) AS ended_at
            FROM external_board b LEFT JOIN event e ON e.event_id=b.event_id
            WHERE b.is_external_open AND (b.event_id IS NULL OR e.status=1)
              AND COALESCE(b.actual_start_time,e.event_start) IS NOT NULL
              AND COALESCE(b.actual_end_time,e.event_end) <= ?
            ORDER BY ended_at,b.board_id
            """, (r, i) -> new Contest(r.getLong(1), r.getString(2), r.getString(3),
                r.getObject(4, Boolean.class), r.getObject(5, LocalDateTime.class)), LocalDateTime.now());
        Map<Long, State> states = new HashMap<>();
        List<Entry> entries = new ArrayList<>();
        List<BoardPreview> preview = new ArrayList<>();
        for (var contest : contests) {
            var round = calculate(contest, states);
            round.changes().forEach((user, change) -> {
                entries.add(new Entry(contest, user, change));
                states.put(user, change.after());
            });
            preview.add(round.summary());
        }
        return new Replay(entries, new Preview(List.copyOf(preview), states.size(), entries.size(),
            states.values().stream().mapToInt(State::peak).max().orElse(0)));
    }

    Round calculate(Contest contest, Map<Long, State> states) {
        if (!ExternalBoardRatingStaffService.ratingEnabled(contest.enabled(), contest.boardName(), contest.eventName()))
            return new Round(new BoardPreview(contest.id(), "disabled", 0, 0, 0), Map.of());
        Event event = boards.boardEvent(contest.id());
        var rows = boards.ratingRows(contest.id(), event);
        if (rows == null) {
            return new Round(new BoardPreview(contest.id(), "pending", 0, 0, 0), Map.of());
        }
        boolean gplt = "GPLT".equals(event.getType());
        boolean lanqiao = "LANQIAO".equals(event.getType());
        boolean grouped = gplt || lanqiao;
        boolean teams = !gplt && Integer.valueOf(1).equals(event.getIsTeam());
        var staff = new TreeSet<>(jdbc.queryForList(
            "SELECT DISTINCT user_id FROM external_board_rating_staff WHERE board_id=?", Long.class, contest.id()));
        var imported = rows.stream().anyMatch(r -> r.getItemId() < 0) ? identities.matches(contest.id()) : Map.<Long, ExternalBoardRatingIdentities.Match>of();
        var signupGroups = grouped ? identities.signupGroups(event.getEventId()) : Map.<Long,String>of();
        var resolved = ContestRatingRound.entrants(rows, teams, grouped, imported, signupGroups, staff);
        if (lanqiao && !resolved.isEmpty() && resolved.stream().allMatch(unit -> unit.group().isEmpty())) {
            var rowIds = rows.stream().map(row -> row.getItemId()).collect(java.util.stream.Collectors.toSet());
            var tracks = identities.languageAwardTracks(contest.id(), rowIds);
            resolved = resolved.stream().map(unit -> new ContestRatingRound.Unit(unit.standing(), unit.users(),
                    tracks.getOrDefault(unit.standing().getItemId(), ""))).toList();
        }
        var units = grouped ? resolved.stream().filter(u -> !u.group().isEmpty()).toList() : resolved;
        var changes = ContestRatingRound.calculate(units, !grouped, staff, states);
        return new Round(new BoardPreview(contest.id(), changes.isEmpty() ? "insufficient_or_tied" : "rated",
                units.size() + staff.size(), changes.size(), resolved.size() - units.size()), changes);
    }

    void persist(List<Entry> entries, Set<Long> scope) {
        // Stage the complete replay before reconciling. Unchanged rows retain their DB versions on daily runs.
        jdbc.execute("CREATE TEMP TABLE IF NOT EXISTS contest_rating_stage (LIKE rating_board_result) ON COMMIT DROP");
        jdbc.execute("TRUNCATE pg_temp.contest_rating_stage");
        jdbc.batchUpdate("""
            INSERT INTO pg_temp.contest_rating_stage
                (board_id,user_id,group_name,contest_name,ended_at,contest_rank,participants,old_rating,new_rating,internal_rating,rated_count,max_rating)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
            """, entries, 500, (ps, entry) -> {
                var change = entry.change();
                ps.setLong(1, entry.contest().id()); ps.setLong(2, entry.user()); ps.setString(3, change.group());
                ps.setString(4, entry.contest().title()); ps.setObject(5, entry.contest().endedAt());
                ps.setDouble(6, change.rank()); ps.setInt(7, change.participants()); ps.setInt(8, change.before().rating());
                ps.setInt(9, change.after().rating()); ps.setInt(10, change.after().internal());
                ps.setInt(11, change.after().count()); ps.setInt(12, change.after().peak());
            });
        var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        var params = scope == null ? Map.<String,Object>of() : Map.<String,Object>of("scope", scope);
        if (scope != null) {
            jdbc.execute("CREATE TEMP TABLE IF NOT EXISTS contest_rating_touched (user_id bigint PRIMARY KEY) ON COMMIT DROP");
            jdbc.execute("TRUNCATE pg_temp.contest_rating_touched");
            named.update("""
                INSERT INTO pg_temp.contest_rating_touched
                SELECT user_id FROM rating_board_result WHERE board_id IN (:scope)
                UNION SELECT user_id FROM pg_temp.contest_rating_stage
                """, params);
        }
        String boardFilter = scope == null ? "" : " AND r.board_id IN (:scope)";
        named.update("""
            DELETE FROM rating_board_result r WHERE NOT EXISTS (
                SELECT 1 FROM pg_temp.contest_rating_stage s WHERE s.board_id=r.board_id AND s.user_id=r.user_id)
            """ + boardFilter, params);
        jdbc.update("""
            INSERT INTO rating_board_result AS r
              (board_id,user_id,group_name,contest_name,ended_at,contest_rank,participants,old_rating,new_rating,internal_rating,rated_count,max_rating)
            SELECT board_id,user_id,group_name,contest_name,ended_at,contest_rank,participants,old_rating,new_rating,internal_rating,rated_count,max_rating
              FROM pg_temp.contest_rating_stage
            ON CONFLICT(board_id,user_id) DO UPDATE SET
              (group_name,contest_name,ended_at,contest_rank,participants,old_rating,new_rating,internal_rating,rated_count,max_rating) =
              (EXCLUDED.group_name,EXCLUDED.contest_name,EXCLUDED.ended_at,EXCLUDED.contest_rank,EXCLUDED.participants,
               EXCLUDED.old_rating,EXCLUDED.new_rating,EXCLUDED.internal_rating,EXCLUDED.rated_count,EXCLUDED.max_rating)
            WHERE r IS DISTINCT FROM EXCLUDED
            """);
        String projectionScope = scope == null ? "" : " WHERE u.user_id IN (SELECT user_id FROM pg_temp.contest_rating_touched)";
        jdbc.update("""
            INSERT INTO rating_composition AS r (user_id,rating_all,rating_contest,rating_certificate,rating_practice,max_rating,rated_count)
            SELECT u.user_id,COALESCE(s.new_rating,0),COALESCE(s.new_rating,0),0,0,COALESCE(s.max_rating,0),COALESCE(s.rated_count,0)
            FROM users u LEFT JOIN LATERAL (
                SELECT new_rating,max_rating,rated_count FROM rating_board_result
                WHERE user_id=u.user_id ORDER BY ended_at DESC,board_id DESC LIMIT 1
            ) s ON true
            """ + projectionScope + """
            ON CONFLICT(user_id) DO UPDATE SET
            (rating_all,rating_contest,rating_certificate,rating_practice,max_rating,rated_count) =
            (EXCLUDED.rating_all,EXCLUDED.rating_contest,0,0,EXCLUDED.max_rating,EXCLUDED.rated_count)
            WHERE (r.rating_all,r.rating_contest,r.rating_certificate,r.rating_practice,r.max_rating,r.rated_count)
              IS DISTINCT FROM (EXCLUDED.rating_all,EXCLUDED.rating_contest,0,0,EXCLUDED.max_rating,EXCLUDED.rated_count)
            """);
    }

    public List<LeaderboardVO> getLeaderboard(Long termId) {
        return compositions.selectLeaderboard(null);
    }
}
