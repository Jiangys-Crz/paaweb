package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.entity.School;
import com.cwnupaa.backend.entity.University;
import com.cwnupaa.backend.mapper.EventMapper;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import com.cwnupaa.backend.mapper.SchoolMapper;
import com.cwnupaa.backend.mapper.UniversityMapper;
import com.cwnupaa.backend.vo.RankItemVO;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ExternalBoardRosterService {
    private static final List<String> TEAM_HEADERS = List.of("队名", "学校", "竞赛账号", "学号", "姓名");
    private static final List<String> INDIVIDUAL_HEADERS = List.of("学校", "竞赛账号", "学号", "姓名");
    private static final List<String> OPTIONAL_HEADERS = List.of("参赛组别", "是否参与排名", "指导老师");
    private static final List<String> XCPC_TYPES = List.of("正式队伍", "女生队伍", "打星队伍");
    static final List<String> GPLT_TYPES = List.of("星芒初绽", "长风破浪", "凌霄问鼎");
    private static final List<String> LANQIAO_TYPES = List.of("C/C++程序设计", "Python程序设计", "Java软件开发");

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ExternalBoardMapper boards;
    private final EventMapper events;
    private final SchoolMapper schools;
    private final UniversityMapper universities;

    @org.springframework.beans.factory.annotation.Autowired
    private BoardAdmissionTicketService boardTickets;

    public ExternalBoardRosterService(JdbcTemplate jdbc, ExternalBoardMapper boards, EventMapper events,
                                      SchoolMapper schools, UniversityMapper universities) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.boards = boards;
        this.events = events;
        this.schools = schools;
        this.universities = universities;
    }

    public record Stats(String type, int participantCount, int memberCount) {}
    public record ImportResult(int importedCount, int memberCount, int createdCount, int updatedCount) {}
    public record ParticipantMember(Long memberId, String contestAccount, String numberId, String name, int position) {}
    public record Participant(Long participantId, String name, String organization, String advisor,
                              String participantType, boolean ranked, List<ParticipantMember> members) {}
    public record AwardMember(String numberId, String name, Long teamScopeParticipantId, Long personalScopeParticipantId,
                              String organization) {
        public AwardMember(String numberId, String name, Long teamScopeParticipantId, Long personalScopeParticipantId) {
            this(numberId, name, teamScopeParticipantId, personalScopeParticipantId, "");
        }
    }
    public record AccountMatch(Long participantId, Long memberId) {}

    private record Identity(String organization, String numberId) {}
    private record TeamKey(String name, String organization) {}
    private record Member(Long id, Long participantId, String participantName, String organization,
                          String advisor, String contestAccount, String numberId, String name, int position,
                          String participantType, boolean ranked) {
        Identity identity() { return new Identity(organization, numberId); }
        TeamKey team() { return new TeamKey(participantName, organization); }
    }
    private record ImportRow(int line, String organization, String contestAccount, String numberId, String name,
                             String participantType, Boolean ranked, String advisor) {
        Identity identity() { return new Identity(organization, numberId); }
    }
    private record InputParticipant(TeamKey display, List<ImportRow> rows) {}
    private record PlannedParticipant(TeamKey display, Long id, List<Member> previous, List<ImportRow> rows,
                                      String participantType, boolean ranked, String advisor) {}
    private record GroupMembership(long groupId, boolean ranked) {}

    public Stats stats(Long boardId) {
        Event event = requireEvent(boards.selectById(boardId));
        return jdbc.queryForObject("""
                SELECT COUNT(DISTINCT p.participant_id), COUNT(m.member_id)
                FROM external_board_participant p JOIN external_board_participant_member m USING (participant_id)
                WHERE p.board_id = ?
                """, (row, ignored) -> new Stats(isTeam(event) ? "team" : "individual", row.getInt(1), row.getInt(2)), boardId);
    }

    public byte[] template(Long boardId, String type) {
        Event event = requireEvent(boards.selectById(boardId));
        boolean team = teamType(type);
        List<String> headers = new ArrayList<>(team ? TEAM_HEADERS : INDIVIDUAL_HEADERS);
        int groupColumn = headers.size();
        headers.addAll(OPTIONAL_HEADERS);
        String format = Objects.toString(event.getType(), "XCPC");
        List<String> groups = switch (format) {
            case "GPLT" -> GPLT_TYPES;
            case "LANQIAO" -> LANQIAO_TYPES;
            default -> XCPC_TYPES;
        };
        return ExternalBoardWorkbook.template(format + (team ? "团队名单" : "个人名单"), headers,
                team ? Set.of(2, 3, 7) : Set.of(1, 2, 6),
                Map.of(groupColumn, groups, groupColumn + 1, List.of("是", "否")));
    }

    public List<Participant> list(Long boardId) {
        requireEvent(boards.selectById(boardId));
        return members(boardId).stream().collect(Collectors.groupingBy(Member::participantId,
                        LinkedHashMap::new, Collectors.toList())).values().stream().map(group -> {
            Member first = group.getFirst();
            return new Participant(first.participantId(), first.participantName(), first.organization(),
                    first.advisor(), first.participantType(), first.ranked(), group.stream().map(member -> new ParticipantMember(
                    member.id(), member.contestAccount(), member.numberId(), member.name(), member.position())).toList());
        }).toList();
    }

    @Transactional
    public void delete(Long boardId, Long participantId) {
        ExternalBoard board = requireBoard(boards.selectById(boardId));
        lockEventForImport(board.getEventId());
        requireEvent(boards.lockById(boardId));
        if (participantId == null || participantId <= 0 || jdbc.queryForObject("""
                SELECT COUNT(*) FROM external_board_participant WHERE board_id = ? AND participant_id = ?
                """, Integer.class, boardId, participantId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜参赛人员不存在或已删除");
        }
        jdbc.update("""
                DELETE FROM external_board_award_group_member
                WHERE participant_id = ? AND group_id IN (SELECT group_id FROM external_board_award_group WHERE board_id = ?)
                """, -participantId, boardId);
        jdbc.update("DELETE FROM external_board_participant WHERE board_id = ? AND participant_id = ?", boardId, participantId);
    }

    @Transactional
    public void updateTeamType(Long boardId, long itemId, boolean girl, boolean star) {
        Event event = requireEvent(boards.lockById(boardId));
        if (!isTeam(event) || !"XCPC".equals(event.getType())) throw invalid("仅 XCPC 团队外榜支持设置队伍参赛类型");
        if (itemId >= 0 || itemId == Long.MIN_VALUE) throw invalid("请使用外榜导入队伍的榜单编号");
        int updated = jdbc.update("""
                UPDATE external_board_participant SET is_girl = ?, is_star = ?, participant_type = 'official', ranked = TRUE
                WHERE board_id = ? AND participant_id = ?
                """, girl, star, boardId, -itemId);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "当前外榜没有该队伍");
    }

    @Transactional
    public ImportResult importRoster(Long boardId, String type, MultipartFile file) {
        boolean team = teamType(type);
        List<ExternalBoardWorkbook.Row> rows = ExternalBoardWorkbook.read(file, team ? TEAM_HEADERS : INDIVIDUAL_HEADERS, OPTIONAL_HEADERS,
                Map.of("学校或学院", "学校"));
        ExternalBoard board = requireBoard(boards.selectById(boardId));
        lockEventForImport(board.getEventId());
        Event event = requireEvent(boards.lockById(boardId));
        if (isTeam(event) != team) {
            throw invalid(event.getEventId() == null ? "请使用与外榜参赛形式一致的模板" : "请使用与赛事报名类型一致的外榜模板");
        }

        Set<Identity> officialIdentities = officialIdentities(event);
        Set<Identity> seen = new HashSet<>();
        Map<TeamKey, List<ImportRow>> teamRows = new LinkedHashMap<>();
        List<InputParticipant> inputs = new ArrayList<>();
        for (ExternalBoardWorkbook.Row row : rows) {
            int offset = team ? 1 : 0;
            String organization = required(row, offset, 200, "学校");
            String account = required(row, offset + 1, 200, "竞赛账号");
            String number = required(row, offset + 2, 100, "学号");
            String name = required(row, offset + 3, 200, "姓名");
            var key = new TeamKey(team ? required(row, 0, 200, "队名") : name, organization);
            var identity = new Identity(organization, number);
            if (officialIdentities.contains(identity)) throw rowError(row.line(), "该学校的学号已在赛事报名中存在");
            if (!seen.add(identity)) throw rowError(row.line(), "同一学校的学号重复");
            var importRow = new ImportRow(row.line(), organization, account, number, name,
                    participantType(row.values().get(offset + 4), event, row.line()),
                    ranked(row.values().get(offset + 5), row.line()),
                    optional(row, offset + 6, 255, "指导老师"));
            if (team) teamRows.computeIfAbsent(key, ignored -> new ArrayList<>()).add(importRow);
            else inputs.add(new InputParticipant(key, List.of(importRow)));
        }
        teamRows.forEach((display, memberRows) -> inputs.add(new InputParticipant(display, memberRows)));
        List<Member> existing = members(boardId);
        List<PlannedParticipant> planned = planImport(inputs, existing, event, team);
        validateAccounts(planned, existing, officialAccounts(boardId, event), !team || "GPLT".equals(event.getType()));
        Map<Long, Set<Long>> destinations = movedParticipants(planned, existing);
        Set<Long> retained = planned.stream().map(PlannedParticipant::id).filter(Objects::nonNull).collect(Collectors.toSet());
        destinations.forEach((source, targets) -> {
            if (targets.contains(source)) retained.add(source);
        });
        validateTeamHistory(boardId, destinations, retained);
        Map<Long, List<GroupMembership>> memberships = groupMemberships(boardId, destinations.keySet());
        Map<Long, Long> savedIds = new HashMap<>();
        Map<Identity, Member> knownMembers = existing.stream().collect(Collectors.toMap(Member::identity, member -> member,
                (first, repeated) -> first));
        for (int index = 0; index < planned.size(); index++) {
            PlannedParticipant participant = planned.get(index);
            savedIds.put(plannedId(participant, index), saveParticipant(boardId, participant, knownMembers));
        }
        moveTeamHistory(boardId, destinations, savedIds, retained, memberships);
        int created = (int) planned.stream().filter(participant -> participant.id() == null).count();
        return new ImportResult(planned.size(), rows.size(), created, planned.size() - created);
    }

    private List<PlannedParticipant> planImport(List<InputParticipant> inputs, List<Member> existing, Event event, boolean team) {
        Map<Identity, List<Member>> identities = existing.stream().collect(Collectors.groupingBy(Member::identity));
        Map<TeamKey, Set<Long>> teams = existing.stream().collect(Collectors.groupingBy(Member::team,
                Collectors.mapping(Member::participantId, Collectors.toSet())));
        Map<Long, List<Member>> participants = existing.stream().collect(Collectors.groupingBy(Member::participantId));
        Set<Long> namedIds = new HashSet<>();
        if (team) {
            for (InputParticipant input : inputs) namedIds.addAll(teams.getOrDefault(input.display(), Set.of()));
        }
        List<PlannedParticipant> result = new ArrayList<>();
        for (InputParticipant input : inputs) {
            int line = input.rows().getFirst().line();
            Set<Long> matches = new HashSet<>();
            List<Member> matchedMembers = new ArrayList<>();
            for (ImportRow row : input.rows()) {
                List<Member> candidates = identities.getOrDefault(row.identity(), List.of());
                if (candidates.size() > 1) throw rowError(row.line(), "该学校的学号对应多条旧记录，请先在名单管理中处理重复人员");
                candidates.forEach(member -> {
                    matches.add(member.participantId());
                    matchedMembers.add(member);
                });
            }
            Set<Long> namedTeams = team ? teams.getOrDefault(input.display(), Set.of()) : Set.of();
            if (namedTeams.size() > 1) throw rowError(line, "该学校存在多个同名队伍，请先处理重复队伍");
            Long id = null;
            if (!namedTeams.isEmpty()) {
                id = namedTeams.iterator().next();
            } else if (matches.size() == 1) {
                Long source = matches.iterator().next();
                if (!team || !namedIds.contains(source) && participants.get(source).size() == matchedMembers.size()) id = source;
            }
            List<Member> previous = id == null ? List.of() : participants.get(id);
            Set<String> types = input.rows().stream().map(ImportRow::participantType).filter(Objects::nonNull).collect(Collectors.toSet());
            Set<Boolean> rankings = input.rows().stream().map(ImportRow::ranked).filter(Objects::nonNull).collect(Collectors.toSet());
            Set<String> advisors = input.rows().stream().map(ImportRow::advisor).filter(Objects::nonNull).collect(Collectors.toSet());
            if (types.size() > 1 || rankings.size() > 1) throw rowError(line, "同一队伍的参赛组别和是否参与排名必须一致");
            if (advisors.size() > 1) throw rowError(line, "同一队伍的指导老师必须一致");
            List<Member> defaults = previous.isEmpty() ? matchedMembers : previous;
            Set<String> defaultTypes = defaults.stream().map(Member::participantType).collect(Collectors.toSet());
            Set<Boolean> defaultRankings = defaults.stream().map(Member::ranked).collect(Collectors.toSet());
            Set<String> defaultAdvisors = defaults.stream().map(Member::advisor).filter(Objects::nonNull).collect(Collectors.toSet());
            if (types.isEmpty() && defaultTypes.size() > 1 || rankings.isEmpty() && defaultRankings.size() > 1) {
                throw rowError(line, "合并队伍的原参赛设置不同，请明确填写参赛组别和是否参与排名");
            }
            if (advisors.isEmpty() && defaultAdvisors.size() > 1) {
                throw rowError(line, "原队伍的指导老师不一致，请重新填写指导老师");
            }
            String type = types.isEmpty() ? (defaultTypes.isEmpty() ? null : defaultTypes.iterator().next()) : types.iterator().next();
            if (type == null && ("GPLT".equals(event.getType()) || "LANQIAO".equals(event.getType()))) {
                throw rowError(line, "新增人员必须填写该赛制的参赛组别");
            }
            boolean ranking = rankings.isEmpty() ? defaultRankings.isEmpty() || defaultRankings.iterator().next() : rankings.iterator().next();
            String advisor = advisors.isEmpty()
                    ? (defaultAdvisors.isEmpty() ? null : defaultAdvisors.iterator().next())
                    : advisors.iterator().next();
            result.add(new PlannedParticipant(input.display(), id, previous, input.rows(),
                    type == null ? "official" : type, ranking, advisor));
        }
        return result;
    }

    private void validateAccounts(List<PlannedParticipant> planned, List<Member> existing, Set<String> officialAccounts,
                                  boolean personalAccounts) {
        Map<Long, ImportRow> updates = new HashMap<>();
        Map<Long, Long> destinations = new HashMap<>();
        Map<Identity, Member> previous = existing.stream().collect(Collectors.toMap(Member::identity, member -> member,
                (first, repeated) -> first));
        for (int index = 0; index < planned.size(); index++) {
            PlannedParticipant participant = planned.get(index);
            for (ImportRow row : participant.rows()) {
                Member member = previous.get(row.identity());
                if (member != null) {
                    updates.put(member.id(), row);
                    destinations.put(member.id(), plannedId(participant, index));
                }
            }
        }
        Map<String, Long> owners = new HashMap<>();
        int fallbackLine = planned.getFirst().rows().getFirst().line();
        for (Member member : existing) {
            ImportRow update = updates.get(member.id());
            checkAccount(update == null ? member.contestAccount() : update.contestAccount(), destinations.getOrDefault(member.id(), member.participantId()),
                    update == null ? fallbackLine : update.line(), owners, officialAccounts, personalAccounts);
        }
        for (int index = 0; index < planned.size(); index++) {
            PlannedParticipant participant = planned.get(index);
            long owner = plannedId(participant, index);
            for (ImportRow row : participant.rows()) {
                if (!previous.containsKey(row.identity())) {
                    checkAccount(row.contestAccount(), owner, row.line(), owners, officialAccounts, personalAccounts);
                }
            }
        }
    }

    private void checkAccount(String account, long owner, int line, Map<String, Long> owners,
                              Set<String> officialAccounts, boolean personalAccounts) {
        if (officialAccounts.contains(account)) throw rowError(line, "竞赛账号已在赛事报名中存在");
        Long previous = owners.putIfAbsent(account, owner);
        if (previous != null && (personalAccounts || previous != owner)) {
            throw rowError(line, personalAccounts ? "竞赛账号重复，每人须使用独立账号" : "同一个竞赛账号不能分配给不同队伍");
        }
    }

    private long saveParticipant(Long boardId, PlannedParticipant participant, Map<Identity, Member> previous) {
        Long id = participant.id();
        if (id == null) {
            var key = new GeneratedKeyHolder();
            namedJdbc.update("""
                    INSERT INTO external_board_participant (board_id, name, organization, advisor, participant_type, ranked)
                    VALUES (:boardId, :name, :organization, :advisor, :type, :ranked)
                    """, new MapSqlParameterSource("boardId", boardId).addValue("name", participant.display().name())
                    .addValue("organization", participant.display().organization()).addValue("advisor", participant.advisor())
                    .addValue("type", participant.participantType()).addValue("ranked", participant.ranked()),
                    key, new String[]{"participant_id"});
            id = Objects.requireNonNull(key.getKey()).longValue();
        } else {
            jdbc.update("""
                    UPDATE external_board_participant SET name = ?, participant_type = ?, ranked = ?, advisor = ?, is_girl = FALSE, is_star = FALSE
                    WHERE board_id = ? AND participant_id = ?
                    """, participant.display().name(), participant.participantType(), participant.ranked(),
                    participant.advisor(), boardId, id);
        }
        int position = participant.previous().stream().mapToInt(Member::position).max().orElse(0);
        for (ImportRow row : participant.rows()) {
            Member member = previous.get(row.identity());
            if (member == null) {
                jdbc.update("""
                        INSERT INTO external_board_participant_member (participant_id, position, contest_account, number_id, name)
                        VALUES (?, ?, ?, ?, ?)
                        """, id, ++position, row.contestAccount(), row.numberId(), row.name());
            } else {
                jdbc.update("""
                        UPDATE external_board_participant_member SET participant_id = ?, position = ?, contest_account = ?, name = ?
                        WHERE member_id = ?
                        """, id, id.equals(member.participantId()) ? member.position() : ++position, row.contestAccount(), row.name(), member.id());
            }
        }
        return id;
    }

    private static long plannedId(PlannedParticipant participant, int index) {
        return participant.id() == null ? -(index + 1L) : participant.id();
    }

    private Map<Long, Set<Long>> movedParticipants(List<PlannedParticipant> planned, List<Member> existing) {
        Map<Identity, Long> owners = new HashMap<>();
        for (int index = 0; index < planned.size(); index++) {
            for (ImportRow row : planned.get(index).rows()) owners.put(row.identity(), plannedId(planned.get(index), index));
        }
        Map<Long, Set<Long>> destinations = new LinkedHashMap<>();
        for (Member member : existing) {
            destinations.computeIfAbsent(member.participantId(), ignored -> new HashSet<>())
                    .add(owners.getOrDefault(member.identity(), member.participantId()));
        }
        destinations.entrySet().removeIf(entry -> entry.getValue().equals(Set.of(entry.getKey())));
        return destinations;
    }

    private void validateTeamHistory(Long boardId, Map<Long, Set<Long>> destinations, Set<Long> retained) {
        if (destinations.isEmpty()) return;
        for (var entry : destinations.entrySet()) {
            if (!retained.contains(entry.getKey()) && entry.getValue().size() > 1
                    && jdbc.queryForObject("""
                    SELECT COUNT(*) FROM submit_record WHERE board_id = ? AND external_participant_id = ? AND external_member_id IS NULL
                    """, Integer.class, boardId, entry.getKey()) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "原队伍有队伍级提交，请保留一个原队伍以保存成绩，或将原成员整体移入同一队伍");
            }
        }
        Map<Long, Long> photoOwners = new HashMap<>();
        for (Long source : jdbc.queryForList("SELECT -participant_id FROM external_board_photo WHERE board_id = ? AND participant_id < 0", Long.class, boardId)) {
            Set<Long> targets = destinations.getOrDefault(source, Set.of(source));
            if (!retained.contains(source) && targets.size() > 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "原队伍已有合照，请保留原队伍或将原成员整体移入同一队伍");
            }
            long target = retained.contains(source) || !destinations.containsKey(source) ? source : targets.iterator().next();
            if (photoOwners.putIfAbsent(target, source) != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "合并的队伍均已有合照，请先在合照管理中保留所需的合照");
            }
        }
    }

    private Map<Long, List<GroupMembership>> groupMemberships(Long boardId, Set<Long> participants) {
        Map<Long, List<GroupMembership>> memberships = new HashMap<>();
        if (participants.isEmpty()) return memberships;
        namedJdbc.query("""
                SELECT -membership.participant_id AS participant_id, membership.group_id, membership.is_ranking
                FROM external_board_award_group_member membership JOIN external_board_award_group g USING (group_id)
                WHERE g.board_id = :boardId AND -membership.participant_id IN (:participants)
                """, Map.of("boardId", boardId, "participants", participants), (org.springframework.jdbc.core.RowCallbackHandler) row ->
                memberships.computeIfAbsent(row.getLong("participant_id"), ignored -> new ArrayList<>())
                        .add(new GroupMembership(row.getLong("group_id"), row.getBoolean("is_ranking"))));
        return memberships;
    }

    private void moveTeamHistory(Long boardId, Map<Long, Set<Long>> destinations, Map<Long, Long> savedIds, Set<Long> retained,
                                 Map<Long, List<GroupMembership>> memberships) {
        for (var entry : destinations.entrySet()) {
            long source = entry.getKey();
            Set<Long> targets = entry.getValue().stream().map(id -> savedIds.getOrDefault(id, id)).collect(Collectors.toSet());
            for (long target : targets) {
                if (target == source) continue;
                for (GroupMembership membership : memberships.getOrDefault(source, List.of())) {
                    jdbc.update("""
                            INSERT INTO external_board_award_group_member (group_id, participant_id, is_ranking)
                            SELECT ?, ?, ? WHERE NOT EXISTS (
                                SELECT 1 FROM external_board_award_group_member WHERE group_id = ? AND participant_id = ?)
                            """, membership.groupId(), -target, membership.ranked(), membership.groupId(), -target);
                }
            }
            if (retained.contains(source)) continue;
            if (targets.size() == 1) {
                long target = targets.iterator().next();
                jdbc.update("""
                        UPDATE submit_record SET external_participant_id = ?
                        WHERE board_id = ? AND external_participant_id = ? AND external_member_id IS NULL
                        """, target, boardId, source);
                jdbc.update("UPDATE external_board_photo SET participant_id = ? WHERE board_id = ? AND participant_id = ?",
                        -target, boardId, -source);
            }
            jdbc.update("""
                    DELETE FROM external_board_award_group_member WHERE participant_id = ?
                    AND group_id IN (SELECT group_id FROM external_board_award_group WHERE board_id = ?)
                    """, -source, boardId);
            jdbc.update("DELETE FROM external_board_participant WHERE board_id = ? AND participant_id = ?", boardId, source);
        }
    }

    private static String participantType(String value, Event event, int line) {
        if (value.isBlank()) return null;
        if ("GPLT".equals(event.getType())) {
            if (!GPLT_TYPES.contains(value)) throw rowError(line, "参赛组别须为星芒初绽、长风破浪或凌霄问鼎");
            return value;
        }
        if ("LANQIAO".equals(event.getType())) {
            if (!LANQIAO_TYPES.contains(value)) throw rowError(line, "参赛组别须为C/C++程序设计、Python程序设计或Java软件开发");
            return value;
        }
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "official", "正式队", "正式队伍", "正式参赛" -> "official";
            case "girl", "女队", "女生队伍" -> "girl";
            case "star", "打星队", "打星队伍", "打星参赛" -> "star";
            default -> throw rowError(line, "参赛组别须为正式队伍、女生队伍或打星队伍");
        };
    }

    private static Boolean ranked(String value, int line) {
        if (value.isBlank()) return null;
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "是", "true", "1" -> true;
            case "否", "false", "0" -> false;
            default -> throw rowError(line, "是否参与排名须填写是或否");
        };
    }

    public Map<String, AccountMatch> accounts(Long boardId) {
        Map<String, AccountMatch> result = new HashMap<>();
        for (Member member : members(boardId)) {
            result.merge(member.contestAccount(), new AccountMatch(member.participantId(), member.id()),
                    (first, repeated) -> new AccountMatch(first.participantId(), null));
        }
        return result;
    }

    public Set<Long> participantIds(Long boardId) {
        return jdbc.queryForList("SELECT participant_id FROM external_board_participant WHERE board_id = ?", Long.class, boardId)
                .stream().map(id -> -id).collect(Collectors.toSet());
    }

    ExternalBoardStaffVisibility staffVisibility(long boardId, Long eventId, Set<Long> staff) {
        return ExternalBoardStaffVisibility.load(jdbc, boardId, eventId, staff);
    }

    record SummaryStats(long signupCount, Boolean ratingOverride) {}

    Map<Long, SummaryStats> summaryStats(List<Long> boardIds) {
        // One registration belongs to the parent event; an imported roster belongs only to its board.
        return namedJdbc.query("""
            SELECT b.board_id, COALESCE(i.total,0) + CASE WHEN e.is_team=1 THEN COALESCE(t.total,0)
                    ELSE COALESCE(p.total,0) END, b.rating_enabled
            FROM external_board b LEFT JOIN event e ON e.event_id=b.event_id
            LEFT JOIN (
                SELECT board_id,COUNT(*) AS total FROM external_board_participant
                WHERE board_id IN (:boards) GROUP BY board_id
            ) i ON i.board_id=b.board_id
            LEFT JOIN (
                SELECT event_id,COUNT(*) AS total FROM signup_personal WHERE status='approved'
                AND event_id IN (SELECT event_id FROM external_board WHERE board_id IN (:boards)) GROUP BY event_id
            ) p ON p.event_id=b.event_id
            LEFT JOIN (
                SELECT event_id,COUNT(*) AS total FROM signup_team WHERE status='approved'
                AND event_id IN (SELECT event_id FROM external_board WHERE board_id IN (:boards)) GROUP BY event_id
            ) t ON t.event_id=b.event_id
            WHERE b.board_id IN (:boards)
            """, Map.of("boards", boardIds), (row, ignored) ->
                Map.entry(row.getLong(1),new SummaryStats(row.getLong(2),row.getObject(3, Boolean.class))))
                .stream().collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
    }

    public Map<Long, String> participantNames(Long boardId, Set<Long> ids) {
        return namedJdbc.query("""
                SELECT participant_id, name FROM external_board_participant WHERE board_id = :boardId AND participant_id IN (:ids)
                """, Map.of("boardId", boardId, "ids", ids), (row, ignored) -> Map.entry(row.getLong(1), row.getString(2)))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public Map<Long, String> memberNames(Long boardId, Set<Long> ids) {
        return namedJdbc.query("""
                SELECT m.member_id, m.name FROM external_board_participant_member m JOIN external_board_participant p USING (participant_id)
                WHERE p.board_id = :boardId AND m.member_id IN (:ids)
                """, Map.of("boardId", boardId, "ids", ids), (row, ignored) -> Map.entry(row.getLong(1), row.getString(2)))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public List<AwardMember> listAwardMembers(Long boardId) {
        Event event = requireEvent(boards.selectById(boardId));
        return members(boardId).stream().map(member -> new AwardMember(member.numberId(), member.name(),
                -member.participantId(), isTeam(event) && "GPLT".equals(event.getType()) ? -member.id() : -member.participantId(),
                member.organization())).toList();
    }

    public Map<Long, String> publicTeamAccounts(Long boardId, Long eventId) {
        // A shared handle or the verified positional aliases used by the CCPCOJ and NovaJudge importers identify a team.
        // Registered teams have explicit team-owned credentials. A board credential supersedes the event credential.
        String sql = """
                SELECT item_id, account FROM (
                  SELECT candidates.*, COUNT(*) OVER (PARTITION BY account) AS team_count FROM (
                    SELECT -p.participant_id AS item_id, TRIM(leader.contest_account) AS account
                    FROM external_board_participant p
                    JOIN external_board_participant_member m ON m.participant_id = p.participant_id
                    JOIN external_board_participant_member leader ON leader.participant_id = p.participant_id AND leader.position = 1
                    WHERE p.board_id = ? AND NULLIF(TRIM(leader.contest_account), '') IS NOT NULL
                    GROUP BY p.participant_id, leader.contest_account
                    HAVING (COUNT(*) >= 2 AND COUNT(CASE WHEN TRIM(m.contest_account) = TRIM(leader.contest_account)
                                THEN 1 END) = COUNT(*))
                        OR (MAX(m.position) = COUNT(*) AND COUNT(CASE
                              WHEN ((leader.number_id LIKE 'ccpcoj:%' AND m.number_id LIKE 'ccpcoj:%')
                                  OR (leader.number_id LIKE 'novajudge:%' AND m.number_id LIKE 'novajudge:%'))
                                AND (m.position = 1 OR m.contest_account = CONCAT(leader.contest_account, ':member:', m.position))
                              THEN 1 END) = COUNT(*))
                    UNION ALL
                    SELECT t.signup_id AS item_id, COALESCE(NULLIF(TRIM(c.contest_account), ''),
                            NULLIF(TRIM(t.contest_account), '')) AS account
                    FROM signup_team t
                    LEFT JOIN external_board_admission_credential c ON c.board_id = ?
                        AND c.team_signup_id = t.signup_id AND c.team_detail_id IS NULL AND c.personal_signup_id IS NULL
                    WHERE t.event_id = ? AND NOT EXISTS (
                        SELECT 1 FROM external_board_admission_credential member_credential
                        WHERE member_credential.board_id = ? AND member_credential.team_signup_id = t.signup_id
                          AND member_credential.team_detail_id IS NOT NULL
                          AND NULLIF(TRIM(member_credential.contest_account), '') IS NOT NULL
                          AND TRIM(member_credential.contest_account) <> COALESCE(NULLIF(TRIM(c.contest_account), ''), TRIM(t.contest_account))
                    ) AND (NULLIF(TRIM(c.contest_account), '') IS NOT NULL OR NOT EXISTS (
                        SELECT 1 FROM signup_team_detail detail WHERE detail.signup_team_id = t.signup_id
                          AND NULLIF(TRIM(detail.contest_account), '') IS NOT NULL
                          AND TRIM(detail.contest_account) <> TRIM(t.contest_account)
                    ))
                  ) candidates
                ) candidate
                WHERE team_count = 1 AND account IS NOT NULL AND account NOT LIKE '%@%'
                  AND NOT EXISTS (SELECT 1 FROM external_board_participant_member m
                      JOIN external_board_participant p ON p.participant_id = m.participant_id
                      WHERE p.board_id = ? AND LOWER(TRIM(m.number_id)) = LOWER(candidate.account))
                  AND NOT EXISTS (SELECT 1 FROM users u WHERE LOWER(candidate.account) IN
                      (LOWER(u.user_name), LOWER(u.number_id), LOWER(u.email), u.phone))
                """;
        Map<Long, String> result = new HashMap<>();
        jdbc.query(sql, row -> { result.put(row.getLong(1), row.getString(2)); }, boardId, boardId, eventId, boardId, boardId);
        return result;
    }

    public Map<Long, String> publicContestAccounts(Long boardId, Long eventId, boolean teamEvent, boolean personalRows) {
        boolean teamRows = teamEvent && !personalRows;
        Map<Long, String> result = teamRows ? publicTeamAccounts(boardId, eventId)
                : publicPersonalAccounts(boardId, eventId, teamEvent);
        // Independently verified archive accounts preserve older submission-routing keys and roster identities.
        jdbc.query("SELECT item_id, account FROM external_board_public_contest_account WHERE board_id = ? AND scope = ?",
                row -> { result.put(row.getLong(1), row.getString(2)); }, boardId, teamRows ? "team" : "personal");
        return result;
    }

    private Map<Long, String> publicPersonalAccounts(Long boardId, Long eventId, boolean memberRows) {
        String registered = memberRows ? """
                SELECT d.user_id AS item_id, COALESCE(NULLIF(TRIM(c.contest_account), ''),
                    CASE WHEN team_c.team_signup_id IS NULL THEN NULLIF(TRIM(d.contest_account), '') END) AS account
                FROM signup_team t JOIN signup_team_detail d ON d.signup_team_id = t.signup_id
                LEFT JOIN external_board_admission_credential c ON c.board_id = ? AND c.team_signup_id = t.signup_id
                    AND c.team_detail_id = d.detail_id
                LEFT JOIN external_board_admission_credential team_c ON team_c.board_id = ?
                    AND team_c.team_signup_id = t.signup_id AND team_c.team_detail_id IS NULL
                WHERE t.event_id = ? AND t.status = 'approved'
                """ : """
                SELECT s.user_id AS item_id, COALESCE(NULLIF(TRIM(c.contest_account), ''), NULLIF(TRIM(s.contest_account), '')) AS account
                FROM signup_personal s LEFT JOIN external_board_admission_credential c ON c.board_id = ?
                    AND c.personal_signup_id = s.signup_id
                WHERE s.event_id = ? AND s.status = 'approved'
                """;
        String importedId = memberRows ? "m.member_id" : "p.participant_id";
        String sql = """
                SELECT item_id, account FROM (
                    SELECT unique_row.*, COUNT(*) OVER (PARTITION BY account) AS owners FROM (
                        SELECT item_id, MIN(account) AS account FROM (
                            SELECT -%s AS item_id, NULLIF(TRIM(m.contest_account), '') AS account
                            FROM external_board_participant p JOIN external_board_participant_member m ON m.participant_id = p.participant_id
                            WHERE p.board_id = ?
                            UNION ALL %s
                        ) individual GROUP BY item_id HAVING COUNT(DISTINCT account) = 1 AND COUNT(account) = COUNT(*)
                    ) unique_row
                ) candidate WHERE owners = 1 AND account NOT LIKE '%%@%%'
                    AND LOWER(account) NOT LIKE 'domjudge:%%' AND LOWER(account) NOT LIKE 'nowcoder:%%:roster:%%'
                    AND LOWER(account) NOT LIKE 'ccpcoj:%%' AND LOWER(account) NOT LIKE 'novajudge:%%'
                    AND LOWER(account) NOT LIKE '%%:member:%%'
                    AND NOT EXISTS (SELECT 1 FROM external_board_participant_member m
                        JOIN external_board_participant p ON p.participant_id = m.participant_id
                        WHERE p.board_id = ? AND LOWER(TRIM(m.number_id)) = LOWER(candidate.account))
                    AND NOT EXISTS (SELECT 1 FROM users u WHERE LOWER(candidate.account) IN
                        (LOWER(u.user_name), LOWER(u.number_id), LOWER(u.email), u.phone))
                """.formatted(importedId, registered);
        Object[] parameters = memberRows ? new Object[]{boardId, boardId, boardId, eventId, boardId}
                : new Object[]{boardId, boardId, eventId, boardId};
        Map<Long, String> result = new HashMap<>();
        jdbc.query(sql, row -> {
            String account = row.getString(2);
            if (!account.matches("(?:[+]?(?:86))?1[3-9][0-9]{9}")) result.put(row.getLong(1), account);
        }, parameters);
        return result;
    }

    public Map<Long, RankItemVO> rankRows(Long boardId, boolean team, boolean gpltPersonal, boolean admin) {
        Map<Long, List<Member>> grouped = members(boardId).stream().collect(Collectors.groupingBy(Member::participantId,
                LinkedHashMap::new, Collectors.toList()));
        Set<String> organizations = grouped.values().stream().map(list -> list.get(0).organization()).collect(Collectors.toSet());
        Map<String, Long> logos = organizationLogos(organizations);
        Map<Long, RankItemVO> result = new LinkedHashMap<>();
        for (var entry : grouped.entrySet()) {
            List<Member> data = entry.getValue();
            Member first = data.get(0);
            Long logo = logos.get(first.organization());
            if (gpltPersonal && team) {
                for (Member member : data) {
                    RankItemVO row = rankRow(-member.id(), member.name(), member.organization(), logo, List.of(member), false, admin);
                    result.put(row.getItemId(), row);
                }
            } else {
                RankItemVO row = rankRow(-entry.getKey(), first.participantName(), first.organization(), logo, data, team, admin);
                result.put(row.getItemId(), row);
            }
        }
        return result;
    }

    private RankItemVO rankRow(long id, String name, String organization, Long logo,
                               List<Member> members, boolean team, boolean admin) {
        var row = new RankItemVO();
        row.setItemId(id);
        row.setName(name);
        row.setOrganization(organization);
        row.setOrganizationLogo(logo == null ? null : "/api/file/image/" + logo);
        row.setMemberIds(members.stream().map(member -> -member.id()).toList());
        if (team) row.setMembers(members.stream().map(Member::name).collect(Collectors.joining(", ")));
        if (admin) row.setMemberInfos(members.stream().map(member -> new RankItemVO.MemberInfo(member.name(), member.numberId())).toList());
        Member first = members.getFirst();
        row.setGroup(first.participantType());
        row.setAdvisor(first.advisor());
        row.setIsStar("star".equals(first.participantType()) || !first.ranked());
        row.setIsGirl("girl".equals(first.participantType()));
        row.setSolved(0);
        row.setPenalty(0L);
        row.setPenaltyMillis(0L);
        row.setTotalScore(0);
        row.setProblemStatus(new HashMap<>());
        return row;
    }

    private Map<String, Long> organizationLogos(Set<String> names) {
        if (names.isEmpty()) return Map.of();
        List<School> matchedSchools = schools.selectList(new QueryWrapper<School>().in("school_name", names));
        Set<Long> parentIds = matchedSchools.stream().filter(school -> school.getLogoFileId() == null)
                .map(School::getUniversityId).filter(Objects::nonNull).collect(Collectors.toSet());
        var universityQuery = new QueryWrapper<University>().in("university_name", names);
        if (!parentIds.isEmpty()) universityQuery.or().in("university_id", parentIds);

        Map<Long, Long> parentLogos = new HashMap<>();
        Map<String, Long> result = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (University university : universities.selectList(universityQuery)) {
            parentLogos.put(university.getUniversityId(), university.getLogoFileId());
            if (names.contains(university.getUniversityName())) {
                addLogo(result, ambiguous, university.getUniversityName(), university.getLogoFileId());
            }
        }
        for (School school : matchedSchools) {
            Long logo = school.getLogoFileId();
            if (logo == null) logo = parentLogos.get(school.getUniversityId());
            addLogo(result, ambiguous, school.getSchoolName(), logo);
        }
        ambiguous.forEach(result::remove);
        return result;
    }

    private void addLogo(Map<String, Long> logos, Set<String> ambiguous, String name, Long logo) {
        if (logos.containsKey(name) && !Objects.equals(logos.get(name), logo)) ambiguous.add(name);
        logos.put(name, logo);
    }

    private List<Member> members(Long boardId) {
        // The type endpoint stores independent flags. Imports store the group and ranking eligibility.
        return jdbc.query("""
                SELECT m.member_id, p.participant_id, p.name, p.organization, p.advisor,
                       m.contest_account, m.number_id, m.name,
                       m.position,
                       CASE WHEN p.is_girl THEN 'girl' WHEN p.is_star THEN 'star' ELSE p.participant_type END,
                       p.ranked AND NOT p.is_star
                FROM external_board_participant p JOIN external_board_participant_member m USING (participant_id)
                WHERE p.board_id = ? ORDER BY p.participant_id, m.position
                """, (row, ignored) -> new Member(row.getLong(1), row.getLong(2), row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), row.getString(7), row.getString(8), row.getInt(9),
                row.getString(10), row.getBoolean(11)), boardId);
    }

    private Set<String> officialAccounts(Long boardId, Event event) {
        if (event.getEventId() == null) return Set.of();
        String sql = isTeam(event) ? """
                SELECT contest_account FROM signup_team WHERE event_id = ?
                UNION
                SELECT d.contest_account FROM signup_team_detail d JOIN signup_team s ON s.signup_id = d.signup_team_id WHERE s.event_id = ?
                """ : "SELECT contest_account FROM signup_personal WHERE event_id = ?";
        Object[] args = isTeam(event) ? new Object[]{event.getEventId(), event.getEventId()} : new Object[]{event.getEventId()};
        Set<String> accounts = jdbc.queryForList(sql, String.class, args).stream().filter(Objects::nonNull)
                .map(String::strip).filter(s -> !s.isBlank()).collect(Collectors.toCollection(HashSet::new));
        accounts.addAll(boardTickets.accounts(boardId).values());
        return accounts;
    }

    private Set<Identity> officialIdentities(Event event) {
        if (event.getEventId() == null) return Set.of();
        String sql = isTeam(event) ? """
                SELECT u.number_id, un.university_name
                FROM signup_team s JOIN signup_team_detail d ON s.signup_id = d.signup_team_id
                JOIN users u ON u.user_id = d.user_id
                LEFT JOIN major ma ON ma.major_id = u.major_id
                LEFT JOIN school sc ON sc.school_id = ma.school_id
                LEFT JOIN university un ON un.university_id = sc.university_id WHERE s.event_id = ?
                """ : """
                SELECT u.number_id, un.university_name
                FROM signup_personal s JOIN users u ON u.user_id = s.user_id
                LEFT JOIN major ma ON ma.major_id = u.major_id
                LEFT JOIN school sc ON sc.school_id = ma.school_id
                LEFT JOIN university un ON un.university_id = sc.university_id WHERE s.event_id = ?
                """;
        Set<Identity> identities = new HashSet<>();
        jdbc.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            String number = Objects.toString(row.getString(1), "").strip();
            String school = Objects.toString(row.getString(2), "").strip();
            if (!number.isBlank() && !school.isBlank()) identities.add(new Identity(school, number));
        }, event.getEventId());
        return identities;
    }

    private Event requireEvent(ExternalBoard board) {
        Long eventId = requireBoard(board).getEventId();
        if (eventId == null) return board.toStandaloneEvent();
        Event event = events.selectById(eventId);
        if (event == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "赛事不存在");
        return event;
    }

    private static ExternalBoard requireBoard(ExternalBoard board) {
        if (board == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在或已删除");
        return board;
    }

    private void lockEventForImport(Long eventId) {
        if (eventId == null) return;
        // Match the event -> board order of cascading event deletion. KEY SHARE blocks format edits
        // (which acquire FOR UPDATE), but permits the event foreign-key checks of concurrent submissions.
        Boolean locked = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            String lock = "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())
                    ? " FOR KEY SHARE" : " FOR UPDATE";
            try (var statement = connection.prepareStatement("SELECT 1 FROM event WHERE event_id = ?" + lock)) {
                statement.setLong(1, eventId);
                try (var result = statement.executeQuery()) {
                    return result.next();
                }
            }
        });
        if (!Boolean.TRUE.equals(locked)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "赛事不存在");
    }

    private static boolean isTeam(Event event) {
        return Integer.valueOf(1).equals(event.getIsTeam());
    }

    private static boolean teamType(String type) {
        if ("team".equals(type)) return true;
        if ("individual".equals(type)) return false;
        throw invalid("请选择团队或个人导入模板");
    }

    private static String required(ExternalBoardWorkbook.Row row, int column, int limit, String label) {
        String value = row.values().get(column);
        if (value.isBlank() || value.length() > limit || value.codePoints().anyMatch(Character::isISOControl)) {
            throw rowError(row.line(), label + "须为 1–" + limit + " 个字符，且不能包含控制字符");
        }
        return value;
    }

    private static String optional(ExternalBoardWorkbook.Row row, int column, int limit, String label) {
        String value = row.values().get(column);
        if (value.isBlank()) return null;
        if (value.length() > limit || value.codePoints().anyMatch(Character::isISOControl)) {
            throw rowError(row.line(), label + "不能超过 " + limit + " 个字符，且不能包含控制字符");
        }
        return value;
    }

    private static ResponseStatusException rowError(int line, String message) {
        return invalid("第 " + line + " 行：" + message);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
