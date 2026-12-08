package com.cwnupaa.backend.service;

import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import static com.cwnupaa.backend.service.ContestRatingCalculator.State;
import static com.cwnupaa.backend.service.RatingService.*;

@Service
public class BoardRatingRecalculation {
    private final JdbcTemplate jdbc;
    private final RatingService engine;
    private final RatingCompositionMapper compositions;

    public BoardRatingRecalculation(JdbcTemplate jdbc, RatingService engine, RatingCompositionMapper compositions) {
        this.jdbc = jdbc;
        this.engine = engine;
        this.compositions = compositions;
    }

    public record Result(long boardId, boolean processed, String message, int userEntries, int downstreamBoards) {}
    private record Position(LocalDateTime endedAt, long id) implements Comparable<Position> {
        @Override public int compareTo(Position other) {
            int date = endedAt.compareTo(other.endedAt);
            return date != 0 ? date : Long.compare(id, other.id);
        }
    }
    private record Candidate(Contest contest, boolean published, LocalDateTime start) {}

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Result recalculate(long boardId) {
        compositions.lockRatingRefresh();
        var candidate = lockBoard(boardId);
        if (candidate == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"外榜不存在");
        if (!candidate.published()) return skipped(boardId,"此外榜或关联赛事尚未公开。");
        var target = candidate.contest();
        if (candidate.start() == null || target.endedAt() == null) return skipped(boardId,"请先设置比赛起止时间。");
        if (target.endedAt().isAfter(LocalDateTime.now())) return skipped(boardId,"比赛尚未结束，请在结束后重算。");

        var current = new Position(target.endedAt(),boardId);
        var oldDates = jdbc.queryForList("SELECT DISTINCT ended_at FROM rating_board_result WHERE board_id=?", LocalDateTime.class, boardId);
        if (oldDates.size() > 1) return skipped(boardId,"本场历史记录的结束时间不一致，请执行全量重算。");
        boolean hadResult = !oldDates.isEmpty();
        String disabledReason = Boolean.FALSE.equals(target.enabled()) ? "此场已手动设为不计入 Rating。" : "热身或练习场按自动规则不计入 Rating。";
        if (!hadResult && !enabled(target)) return skipped(boardId,disabledReason);
        var old = hadResult ? new Position(oldDates.getFirst(),boardId) : current;
        var boundary = old.compareTo(current) < 0 ? old : current;

        var baseline = priorStates(boundary);
        var states = new HashMap<>(baseline);
        var timeline = settledSuffix(boundary);
        timeline.putIfAbsent(current, Map.of());
        var dirty = new HashSet<Long>();
        var scope = new LinkedHashSet<Long>();
        var entries = new ArrayList<Entry>();
        BoardPreview targetResult = null;
        for (var frame : timeline.entrySet()) {
            Position pos = frame.getKey();
            var recorded = frame.getValue();
            Map<Long,State> revised;
            if (pos.equals(current) || pos.id() != boardId && !Collections.disjoint(dirty, recorded.keySet())) {
                Contest contest = target;
                if (pos.id() != boardId) {
                    var next = lockBoard(pos.id());
                    if (next == null || !next.published() || next.start() == null || !pos.endedAt().equals(next.contest().endedAt()))
                        return skipped(boardId,"依赖的后续场次（外榜 " + pos.id() + "）已变更时间或公开状态，请执行全量重算。");
                    contest = next.contest();
                }
                var round = engine.calculate(contest, states);
                if (round.summary().outcome().equals("pending"))
                    return skipped(boardId, (pos.id() == boardId ? "本场" : "后续关联外榜 " + pos.id()) + "仍有未终评提交，待评测完成后重试。本次未更改积分。");
                revised = new HashMap<>();
                for (var result : round.changes().entrySet()) {
                    entries.add(new Entry(contest, result.getKey(), result.getValue()));
                    revised.put(result.getKey(), result.getValue().after());
                }
                scope.add(pos.id());
                if (pos.equals(current)) {
                    targetResult = round.summary();
                    if (!hadResult && revised.isEmpty())
                        return skipped(boardId, enabled(target) ? insufficient(round.summary()) : disabledReason);
                }
            } else if (pos.id() == boardId) {
                // The old position of a rescheduled target contributes only to the original timeline.
                revised = Map.of();
            } else {
                // Its entrants arrive with the exact same internal, display, count and peak values.
                revised = recorded;
            }

            baseline.putAll(recorded);
            states.putAll(revised);
            Set<Long> participants = new HashSet<>(recorded.keySet());
            participants.addAll(revised.keySet());
            for (long id : participants) {
                if (Objects.equals(baseline.getOrDefault(id, State.INITIAL), states.getOrDefault(id, State.INITIAL))) dirty.remove(id);
                else dirty.add(id);
            }
        }

        engine.persist(entries, scope);
        int downstream = scope.size() - 1;
        int targetUsers = Objects.requireNonNull(targetResult).userEntries();
        String message = targetUsers == 0
                ? (enabled(target) ? insufficient(targetResult) : disabledReason) + " 已撤销本场旧积分。"
                : "本场重算完成，共 " + targetUsers + " 名用户。";
        if (downstream > 0) message += " 已同步重算 " + downstream + " 场后续比赛。";
        return new Result(boardId,true,message,targetUsers,downstream);
    }

    private boolean enabled(Contest contest) {
        return ExternalBoardRatingStaffService.ratingEnabled(contest.enabled(),contest.boardName(),contest.eventName());
    }

    private static String insufficient(BoardPreview result) {
        if (result.missingDivision() > 0 && result.competitionUnits() == 0) return "参赛者缺少可核实的比赛组别，本场无法计分。";
        if (result.competitionUnits() == 0) return "本场没有提交有效成绩的站内参赛者。";
        return "本场各组符合条件的参赛人数不足或所有名次并列，未产生 Rating。";
    }

    private static Result skipped(long id,String text) { return new Result(id,false,text,0,0); }

    private Candidate lockBoard(long id) {
        var rows = jdbc.query("""
            SELECT b.board_id,b.name,e.name,b.rating_enabled,COALESCE(b.actual_end_time,e.event_end),
                   b.is_external_open AND (b.event_id IS NULL OR e.status=1),COALESCE(b.actual_start_time,e.event_start)
            FROM external_board b LEFT JOIN event e ON e.event_id=b.event_id WHERE b.board_id=? FOR UPDATE OF b
            """, (r,n) -> new Candidate(new Contest(r.getLong(1),r.getString(2),r.getString(3),
                    r.getObject(4, Boolean.class),r.getObject(5,LocalDateTime.class)), r.getBoolean(6),r.getObject(7,LocalDateTime.class)), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<Long,State> priorStates(Position from) {
        var states = new HashMap<Long,State>();
        jdbc.query("""
            SELECT DISTINCT ON (user_id) user_id,internal_rating,new_rating,rated_count,max_rating FROM rating_board_result
            WHERE (ended_at,board_id) < (?,?) ORDER BY user_id,ended_at DESC,board_id DESC
            """, (RowCallbackHandler) r -> states.put(r.getLong("user_id"), state(r)), from.endedAt(),from.id());
        return states;
    }

    private NavigableMap<Position,Map<Long,State>> settledSuffix(Position from) {
        var rows = new TreeMap<Position,Map<Long,State>>();
        jdbc.query("""
            SELECT board_id,ended_at,user_id,internal_rating,new_rating,rated_count,max_rating FROM rating_board_result
            WHERE (ended_at,board_id) >= (?,?) ORDER BY ended_at,board_id,user_id
            """, (RowCallbackHandler) r -> {
                var pos = new Position(r.getObject("ended_at",LocalDateTime.class),r.getLong("board_id"));
                rows.computeIfAbsent(pos, ignored -> new HashMap<>()).put(r.getLong("user_id"),state(r));
            },from.endedAt(),from.id());
        return rows;
    }

    private State state(ResultSet row) throws SQLException {
        return new State(row.getInt("internal_rating"),row.getInt("new_rating"),row.getInt("rated_count"),row.getInt("max_rating"));
    }
}
