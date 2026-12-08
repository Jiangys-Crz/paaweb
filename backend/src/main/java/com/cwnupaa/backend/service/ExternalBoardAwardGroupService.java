package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ExternalBoardAwardGroupService {
    private static final List<String> HEADERS = List.of("学校", "学号", "姓名");
    private static final List<String> OPTIONAL_HEADERS = List.of("是否参与组别评奖");
    private static final int MAX_MEDAL_COUNT = 100_000;
    private static final int MAX_REPORTED_ERRORS = 20;

    public record AwardOptions(boolean showMedals, boolean showPodium, boolean bestFemaleTeam,
                               boolean firstToSolve, boolean solvedCount, boolean customAwards) {
        public static final AwardOptions DEFAULT = new AwardOptions(true, false, false, false, false, false);
    }
    public record GroupRequest(String name, BigDecimal gold, BigDecimal silver, BigDecimal bronze, AwardOptions awards,
                               Boolean proportionalMedals) {
        public GroupRequest(String name, BigDecimal gold, BigDecimal silver, BigDecimal bronze, AwardOptions awards) {
            this(name, gold, silver, bronze, awards, null);
        }
    }
    public record AdminGroup(Long id, String name, int gold, int silver, int bronze, int participantCount,
                             AwardOptions awards, boolean proportionalMedals) {}
    public record ParticipantIdentity(String name, String school, String numberId) {}
    public record EditableParticipant(long participantId, List<ParticipantIdentity> members, Boolean isRanking) {}
    public record MemberChanges(List<Long> add, List<Long> remove, Boolean isRanking) {}
    public record PublicGroup(Long id, String name, int gold, int silver, int bronze, Set<Long> participantIds,
                              Set<Long> rankingParticipantIds, AwardOptions awards, boolean proportionalMedals) {
        public PublicGroup(Long id, String name, int gold, int silver, int bronze, Set<Long> participantIds, AwardOptions awards) {
            this(id, name, gold, silver, bronze, participantIds, participantIds, awards, false);
        }
    }

    private record Identity(String school, String numberId) {
        Identity {
            school = school == null ? "" : school.strip();
            numberId = numberId == null ? "" : numberId.strip();
        }

        boolean complete() {
            return !school.isEmpty() && !numberId.isEmpty();
        }
    }

    private record Member(Identity identity, long participantId, long personalId, String name) {}
    private record GroupSettings(String name, int gold, int silver, int bronze, AwardOptions awards, Boolean proportionalMedals) {}

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ExternalBoardMapper boards;
    private final ExternalBoardRosterService roster;

    public ExternalBoardAwardGroupService(JdbcTemplate jdbc, ExternalBoardMapper boards, ExternalBoardRosterService roster) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.boards = boards;
        this.roster = roster;
    }

    public byte[] template(Long boardId) {
        requireBoard(boardId, false);
        List<String> headers = new ArrayList<>(HEADERS);
        headers.addAll(OPTIONAL_HEADERS);
        return ExternalBoardWorkbook.template("评奖组别成员", headers, Set.of(0, 1, 2, 3));
    }

    public List<AdminGroup> list(Long boardId) {
        requireBoard(boardId, false);
        return summaries(boardId, null);
    }

    @Transactional
    public AdminGroup create(Long boardId, GroupRequest request) {
        GroupSettings settings = validate(request);
        requireBoard(boardId, true);
        var key = new GeneratedKeyHolder();
        try {
            namedJdbc.update("""
                    INSERT INTO external_board_award_group (board_id, name, gold, silver, bronze, proportional_medals,
                        show_medals, show_podium, best_female_team, first_to_solve, solved_count, custom_awards)
                    VALUES (:boardId, :name, :gold, :silver, :bronze, COALESCE(:proportionalMedals, FALSE),
                        :showMedals, :showPodium, :bestFemaleTeam, :firstToSolve, :solvedCount, :customAwards)
                    """, parameters(boardId, null, settings), key, new String[]{"group_id"});
        } catch (DuplicateKeyException exception) {
            throw invalid("该外榜已存在同名评奖组别");
        }
        return requireGroup(boardId, key.getKey().longValue());
    }

    @Transactional
    public AdminGroup update(Long boardId, Long groupId, GroupRequest request) {
        GroupSettings settings = validate(request);
        requireBoard(boardId, true);
        try {
            int affected = namedJdbc.update("""
                    UPDATE external_board_award_group SET name = :name, gold = :gold, silver = :silver, bronze = :bronze,
                        proportional_medals = COALESCE(:proportionalMedals, proportional_medals),
                        show_medals = :showMedals, show_podium = :showPodium, best_female_team = :bestFemaleTeam,
                        first_to_solve = :firstToSolve, solved_count = :solvedCount, custom_awards = :customAwards
                    WHERE board_id = :boardId AND group_id = :groupId
                    """, parameters(boardId, groupId, settings));
            if (affected == 0) throw missingGroup();
        } catch (DuplicateKeyException exception) {
            throw invalid("该外榜已存在同名评奖组别");
        }
        return requireGroup(boardId, groupId);
    }

    @Transactional
    public void delete(Long boardId, Long groupId) {
        requireBoard(boardId, true);
        int affected = jdbc.update("DELETE FROM external_board_award_group WHERE board_id = ? AND group_id = ?", boardId, groupId);
        if (affected == 0) throw missingGroup();
    }

    @Transactional
    public AdminGroup replaceMembers(Long boardId, Long groupId, MultipartFile file) {
        var rows = ExternalBoardWorkbook.read(file, HEADERS, OPTIONAL_HEADERS);
        ExternalBoard board = requireBoard(boardId, true);
        requireGroup(boardId, groupId);
        Map<Identity, Set<Long>> candidates = new HashMap<>();
        for (Member member : candidates(boardId, board.getEventId())) {
            if (member.identity().complete()) {
                candidates.computeIfAbsent(member.identity(), ignored -> new HashSet<>()).add(member.participantId());
            }
        }
        Map<Long, Boolean> selected = matchMembers(rows, candidates);
        jdbc.update("DELETE FROM external_board_award_group_member WHERE group_id = ?", groupId);
        jdbc.batchUpdate("INSERT INTO external_board_award_group_member (group_id, participant_id, is_ranking) VALUES (?, ?, ?)",
                selected.entrySet().stream().map(member -> new Object[]{groupId, member.getKey(), member.getValue()}).toList());
        return requireGroup(boardId, groupId);
    }

    @Transactional(readOnly = true)
    public List<EditableParticipant> editableMembers(Long boardId, Long groupId) {
        ExternalBoard board = requireBoard(boardId, false);
        requireGroup(boardId, groupId);
        Map<Long, Boolean> membership = new HashMap<>();
        jdbc.query("SELECT participant_id, is_ranking FROM external_board_award_group_member WHERE group_id = ?",
                (RowCallbackHandler) row -> membership.put(row.getLong("participant_id"), row.getBoolean("is_ranking")), groupId);
        Map<Long, List<ParticipantIdentity>> directory = new LinkedHashMap<>();
        for (Member member : candidates(boardId, board.getEventId())) {
            directory.computeIfAbsent(member.participantId(), id -> new ArrayList<>()).add(
                    new ParticipantIdentity(member.name(), member.identity().school(), member.identity().numberId()));
        }
        membership.keySet().forEach(id -> directory.putIfAbsent(id, List.of()));
        return directory.entrySet().stream().map(entry -> new EditableParticipant(
                entry.getKey(), entry.getValue(), membership.get(entry.getKey()))).toList();
    }

    @Transactional
    public AdminGroup editMembers(Long boardId, Long groupId, MemberChanges changes) {
        var additions = new LinkedHashSet<>(Objects.requireNonNullElse(changes.add(), List.of()));
        var removals = new LinkedHashSet<>(Objects.requireNonNullElse(changes.remove(), List.of()));
        if (additions.contains(null) || removals.contains(null) || additions.contains(0L) || removals.contains(0L)
                || additions.stream().anyMatch(removals::contains)) {
            throw invalid("新增和移除名单包含无效或重叠的参赛单位");
        }
        ExternalBoard board = requireBoard(boardId, true);
        requireGroup(boardId, groupId);
        if (!additions.isEmpty()) {
            Set<Long> available = candidates(boardId, board.getEventId()).stream().map(Member::participantId).collect(Collectors.toSet());
            if (!available.containsAll(additions)) throw invalid("只能添加此外榜的已审核报名或导入参赛单位");
            jdbc.batchUpdate("""
                    INSERT INTO external_board_award_group_member (group_id, participant_id, is_ranking)
                    SELECT ?, ?, ? WHERE NOT EXISTS (
                        SELECT 1 FROM external_board_award_group_member WHERE group_id = ? AND participant_id = ?)
                    """, additions.stream().map(id -> new Object[]{groupId, id, !Boolean.FALSE.equals(changes.isRanking()), groupId, id}).toList());
        }
        if (!removals.isEmpty()) {
            jdbc.batchUpdate("DELETE FROM external_board_award_group_member WHERE group_id = ? AND participant_id = ?",
                    removals.stream().map(id -> new Object[]{groupId, id}).toList());
        }
        return requireGroup(boardId, groupId);
    }

    public List<PublicGroup> listPublic(Long boardId, String scope) {
        Map<Long, PublicGroup> groups = new LinkedHashMap<>();
        jdbc.query("""
                SELECT g.*, m.participant_id, m.is_ranking
                FROM external_board_award_group g
                LEFT JOIN external_board_award_group_member m ON m.group_id = g.group_id
                WHERE g.board_id = ? ORDER BY g.group_id, m.participant_id
                """, (RowCallbackHandler) row -> {
            long groupId = row.getLong("group_id");
            PublicGroup group = groups.get(groupId);
            if (group == null) {
                group = new PublicGroup(groupId, row.getString("name"), row.getInt("gold"), row.getInt("silver"),
                        row.getInt("bronze"), new LinkedHashSet<>(), new LinkedHashSet<>(), readOptions(row),
                        row.getBoolean("proportional_medals"));
                groups.put(groupId, group);
            }
            Long memberId = row.getObject("participant_id", Long.class);
            if (memberId != null) {
                group.participantIds().add(memberId);
                if (row.getBoolean("is_ranking")) group.rankingParticipantIds().add(memberId);
            }
        }, boardId);

        Map<Long, Set<Long>> personalIds = null;
        if ("personal".equals(scope) && groups.values().stream().anyMatch(group -> !group.participantIds().isEmpty())) {
            ExternalBoard board = requireBoard(boardId, false);
            personalIds = candidates(boardId, board.getEventId()).stream().collect(Collectors.groupingBy(
                    Member::participantId, Collectors.mapping(Member::personalId, Collectors.toSet())));
        }
        List<PublicGroup> result = new ArrayList<>(groups.size());
        for (PublicGroup group : groups.values()) {
            Set<Long> ids = group.participantIds();
            Set<Long> rankingIds = group.rankingParticipantIds();
            if (personalIds != null) {
                Set<Long> expanded = new LinkedHashSet<>();
                Set<Long> expandedRanking = new LinkedHashSet<>();
                for (Long id : ids) expanded.addAll(personalIds.getOrDefault(id, Set.of()));
                for (Long id : rankingIds) expandedRanking.addAll(personalIds.getOrDefault(id, Set.of()));
                ids = expanded;
                rankingIds = expandedRanking;
            }
            result.add(new PublicGroup(group.id(), group.name(), group.gold(), group.silver(), group.bronze(),
                    Set.copyOf(ids), Set.copyOf(rankingIds), group.awards(), group.proportionalMedals()));
        }
        return List.copyOf(result);
    }

    private List<Member> candidates(Long boardId, Long eventId) {
        List<Member> members = eventId == null ? List.of() : jdbc.query("""
                SELECT u.number_id, s.signup_id AS participant_id, u.user_id AS personal_id, un.university_name, u.real_name
                FROM signup_team s JOIN event e ON e.event_id = s.event_id AND e.is_team = 1
                JOIN signup_team_detail d ON d.signup_team_id = s.signup_id
                JOIN users u ON u.user_id = d.user_id
                LEFT JOIN major ma ON ma.major_id = u.major_id
                LEFT JOIN school sc ON sc.school_id = ma.school_id
                LEFT JOIN university un ON un.university_id = sc.university_id
                WHERE s.event_id = ? AND s.status = 'approved'
                UNION ALL
                SELECT u.number_id, u.user_id AS participant_id, u.user_id AS personal_id, un.university_name, u.real_name
                FROM signup_personal s JOIN event e ON e.event_id = s.event_id AND COALESCE(e.is_team, 0) <> 1
                JOIN users u ON u.user_id = s.user_id
                LEFT JOIN major ma ON ma.major_id = u.major_id
                LEFT JOIN school sc ON sc.school_id = ma.school_id
                LEFT JOIN university un ON un.university_id = sc.university_id
                WHERE s.event_id = ? AND s.status = 'approved'
                """, (row, index) -> new Member(new Identity(row.getString("university_name"), row.getString("number_id")),
                row.getLong("participant_id"), row.getLong("personal_id"), row.getString("real_name")), eventId, eventId);
        List<Member> combined = new ArrayList<>(members);
        for (var member : roster.listAwardMembers(boardId)) {
            combined.add(new Member(new Identity(member.organization(), member.numberId()),
                    member.teamScopeParticipantId(), member.personalScopeParticipantId(), member.name()));
        }
        return combined;
    }

    private static Map<Long, Boolean> matchMembers(List<ExternalBoardWorkbook.Row> rows, Map<Identity, Set<Long>> candidates) {
        Set<Identity> seen = new HashSet<>();
        Map<Long, Boolean> selected = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (var row : rows) {
            Identity identity = new Identity(row.values().get(0), row.values().get(1));
            Set<Long> matches = candidates.getOrDefault(identity, Set.of());
            String ranking = row.values().get(3);
            String error = null;
            if (!identity.complete()) error = "学校和学号均不能为空";
            else if (!seen.add(identity)) error = "学校和学号与前面的行重复";
            else if (matches.isEmpty()) error = "没有匹配到该外榜的参赛者，请核对学校和学号";
            else if (matches.size() != 1) error = "同一学校和学号匹配到多个参赛者，无法唯一确定";
            else if (!ranking.isEmpty() && !"是".equals(ranking) && !"否".equals(ranking)) error = "是否参与组别评奖只能填写是或否";
            else {
                Long participantId = matches.iterator().next();
                boolean isRanking = !"否".equals(ranking);
                Boolean previous = selected.putIfAbsent(participantId, isRanking);
                if (previous != null && previous != isRanking) error = "同一队伍成员的是否参与组别评奖设置不一致";
            }
            if (error != null) errors.add("第 " + row.line() + " 行：" + error);
        }
        if (!errors.isEmpty()) {
            var reported = errors.stream().limit(MAX_REPORTED_ERRORS).collect(Collectors.joining("\n"));
            if (errors.size() > MAX_REPORTED_ERRORS) reported += "\n共 " + errors.size() + " 行校验失败";
            throw invalid(reported);
        }
        return selected;
    }

    private List<AdminGroup> summaries(Long boardId, Long groupId) {
        String sql = """
                SELECT g.*, (SELECT COUNT(*) FROM external_board_award_group_member m WHERE m.group_id = g.group_id) AS participant_count
                FROM external_board_award_group g
                WHERE g.board_id = ?
                """;
        if (groupId != null) sql += " AND g.group_id = ?";
        sql += " ORDER BY g.group_id";
        return jdbc.query(sql, (row, index) -> new AdminGroup(row.getLong("group_id"), row.getString("name"),
                row.getInt("gold"), row.getInt("silver"), row.getInt("bronze"), row.getInt("participant_count"), readOptions(row),
                row.getBoolean("proportional_medals")),
                groupId == null ? new Object[]{boardId} : new Object[]{boardId, groupId});
    }

    private static AwardOptions readOptions(ResultSet row) throws SQLException {
        return new AwardOptions(row.getBoolean("show_medals"), row.getBoolean("show_podium"), row.getBoolean("best_female_team"),
                row.getBoolean("first_to_solve"), row.getBoolean("solved_count"), row.getBoolean("custom_awards"));
    }

    private static MapSqlParameterSource parameters(Long boardId, Long groupId, GroupSettings settings) {
        AwardOptions awards = settings.awards();
        return new MapSqlParameterSource().addValue("boardId", boardId).addValue("groupId", groupId)
                .addValue("name", settings.name()).addValue("gold", settings.gold()).addValue("silver", settings.silver())
                .addValue("bronze", settings.bronze()).addValue("proportionalMedals", settings.proportionalMedals(), java.sql.Types.BOOLEAN)
                .addValue("showMedals", awards.showMedals())
                .addValue("showPodium", awards.showPodium()).addValue("bestFemaleTeam", awards.bestFemaleTeam())
                .addValue("firstToSolve", awards.firstToSolve()).addValue("solvedCount", awards.solvedCount())
                .addValue("customAwards", awards.customAwards());
    }

    private AdminGroup requireGroup(Long boardId, Long groupId) {
        return summaries(boardId, groupId).stream().findFirst().orElseThrow(ExternalBoardAwardGroupService::missingGroup);
    }

    private ExternalBoard requireBoard(Long boardId, boolean lock) {
        ExternalBoard board = lock ? boards.lockById(boardId) : boards.selectById(boardId);
        if (board == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在或已删除");
        return board;
    }

    private static GroupSettings validate(GroupRequest request) {
        String name = request.name() == null ? "" : request.name().strip();
        if (name.isEmpty() || name.length() > 100) throw invalid("评奖组别名称须为 1–100 个字符");
        if (!validCount(request.gold()) || !validCount(request.silver()) || !validCount(request.bronze())) {
            throw invalid("金、银、铜奖数量均须为 0–" + MAX_MEDAL_COUNT + " 的整数");
        }
        return new GroupSettings(name, request.gold().intValueExact(), request.silver().intValueExact(), request.bronze().intValueExact(),
                request.awards() == null ? AwardOptions.DEFAULT : request.awards(), request.proportionalMedals());
    }

    private static boolean validCount(BigDecimal count) {
        return count != null && count.signum() >= 0 && count.compareTo(BigDecimal.valueOf(MAX_MEDAL_COUNT)) <= 0
                && count.stripTrailingZeros().scale() <= 0;
    }

    private static ResponseStatusException missingGroup() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "评奖组别不存在或已删除");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
