package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.dto.ExternalBoardConfigDTO;
import com.cwnupaa.backend.dto.ResolverSettingsDTO;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.vo.BoardStatsVO;
import com.cwnupaa.backend.vo.BoardSubmissionVO;
import com.cwnupaa.backend.vo.BoardVO;
import com.cwnupaa.backend.vo.ExternalBoardSummaryVO;
import com.cwnupaa.backend.vo.EventSignupVO;
import com.cwnupaa.backend.vo.RankItemVO;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

@Service
public class ExternalBoardService {
    private static final Set<String> LANQIAO_ZERO_VERDICTS = Set.of("CE", "COMPILE ERROR", "COMPILATION ERROR", "WAITING", "QUEUEING", "JUDGING", "COMPILING", "PENDING");
    private static final int DEFAULT_PROBLEM_SCORE = 100;
    private static final BigDecimal PERCENT_MAXIMUM = BigDecimal.valueOf(100);

    private final ObjectMapper jsonMapper = new ObjectMapper();
    @Autowired
    private EventMapper eventMapper;
    @Autowired
    private ExternalBoardMapper externalBoardMapper;
    @Autowired
    private EventProblemMapper eventProblemMapper;
    @Autowired
    private SubmitRecordMapper submitRecordMapper;
    @Autowired
    private SignupTeamMapper signupTeamMapper;
    @Autowired
    private SignupTeamDetailMapper signupTeamDetailMapper;
    @Autowired
    private SignupPersonalMapper signupPersonalMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private MajorMapper majorMapper;
    @Autowired
    private SchoolMapper schoolMapper;
    @Autowired
    private ResolverPhotoService resolverPhotoService;
    @Autowired
    private ResolverEngineService resolverEngineService;
    @Autowired private UniversityMapper universityMapper;
    @Autowired private BoardReactionService boardReactionService;
    @Autowired private ExternalBoardRosterService externalBoardRosterService;
    @Autowired private ExternalBoardAwardGroupService externalBoardAwardGroupService;

    private ExternalBoard requireBoard(Long boardId) {
        ExternalBoard board = boardId == null ? null : externalBoardMapper.selectById(boardId);
        if (board == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "外榜不存在或已删除");
        return board;
    }

    private void lockBoard(Long boardId) {
        if (boardId == null || externalBoardMapper.lockById(boardId) == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "外榜不存在或已删除");
        }
    }

    public Event boardEvent(Long boardId) {
        ExternalBoard board = requireBoard(boardId);
        Event parent = eventMapper.selectById(board.getEventId());
        if (parent == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "赛事不存在");
        Event event = new Event();
        BeanUtils.copyProperties(parent, event);
        event.setExternalOpen(board.getExternalOpen());
        event.setUnfrozen(board.getUnfrozen());
        event.setActualStartTime(board.getActualStartTime());
        event.setActualEndTime(board.getActualEndTime());
        event.setFreezeTime(board.getFreezeTime());
        event.setMedalConfig(board.getMedalConfig());
        return event;
    }

    private String validateBoardName(String name) {
        if (!StringUtils.hasText(name) || name.trim().length() > 200) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "外榜场次须为 1-200 个字符");
        }
        return name.trim();
    }

    @Transactional
    public ExternalBoardConfigDTO createBoard(Long eventId, String name) {
        Event event = eventId == null ? null : eventMapper.selectById(eventId);
        if (event == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "赛事不存在");
        ExternalBoard board = new ExternalBoard();
        board.setEventId(eventId);
        board.setName(validateBoardName(name));
        board.setExternalOpen(false);
        board.setUnfrozen("GPLT".equals(event.getType()) || "LANQIAO".equals(event.getType()));
        board.setMedalConfig("{}");
        externalBoardMapper.insert(board);
        return getConfig(board.getBoardId());
    }

    @Transactional
    public void deleteBoard(Long boardId) {
        lockBoard(boardId);
        // Foreign keys cascade only this board's problems and submissions.
        externalBoardMapper.deleteById(boardId);
        boardReactionService.deleteBoardAfterCommit(boardId);
    }

    public void cleanUpEventReactionsAfterCommit(Long eventId) {
        externalBoardMapper.selectList(new QueryWrapper<ExternalBoard>().eq("event_id", eventId).select("board_id"))
                .forEach(board -> boardReactionService.deleteBoardAfterCommit(board.getBoardId()));
    }

    public ExternalBoardSummaryVO boardInfo(Long boardId) {
        return listBoards(null, true, null, boardId).stream().findFirst()
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "外榜不存在或未开放"));
    }

    public List<ExternalBoardSummaryVO> listBoards(Long eventId, boolean publicOnly, String keyword) {
        return listBoards(eventId, publicOnly, keyword, null);
    }

    private List<ExternalBoardSummaryVO> listBoards(Long eventId, boolean publicOnly, String keyword, Long boardId) {
        QueryWrapper<ExternalBoard> query = new QueryWrapper<>();
        if (eventId != null) query.eq("event_id", eventId);
        if (boardId != null) query.eq("board_id", boardId);
        if (publicOnly) query.eq("is_external_open", true);
        query.orderByDesc("board_id");
        List<ExternalBoard> boards = externalBoardMapper.selectList(query);
        if (boards.isEmpty()) return List.of();
        Map<Long, Long> importedCounts = externalBoardRosterService.participantCounts(boards.stream().map(ExternalBoard::getBoardId).toList());
        Map<Long, Event> events = eventMapper.selectBatchIds(boards.stream().map(ExternalBoard::getEventId).distinct().toList())
                .stream().collect(Collectors.toMap(Event::getEventId, e -> e));
        Map<Long, Long> counts = new HashMap<>();
        List<ExternalBoardSummaryVO> result = new ArrayList<>();
        for (ExternalBoard board : boards) {
            Event event = events.get(board.getEventId());
            if (event == null || (publicOnly && !Integer.valueOf(1).equals(event.getStatus()))) continue;
            if (StringUtils.hasText(keyword) && !(board.getName().toLowerCase(Locale.ROOT).contains(keyword.toLowerCase(Locale.ROOT))
                    || event.getName().toLowerCase(Locale.ROOT).contains(keyword.toLowerCase(Locale.ROOT)))) continue;
            ExternalBoardSummaryVO vo = new ExternalBoardSummaryVO();
            BeanUtils.copyProperties(event, vo);
            BeanUtils.copyProperties(board, vo);
            vo.setEventName(event.getName());
            vo.setSignupCount(counts.computeIfAbsent(event.getEventId(), key -> Integer.valueOf(1).equals(event.getIsTeam())
                    ? signupTeamMapper.countApproved(key) : signupPersonalMapper.countApproved(key))
                    + importedCounts.getOrDefault(board.getBoardId(), 0L));
            result.add(vo);
        }
        if (publicOnly) sortPublicBoards(result);
        return result;
    }

    /**
     * 外榜列表与比赛报名列表保持同样的“未结束在前、已结束在后”结构：
     * 未开始的按实际开始时间升序（最近要开始的在最上面），进行中的紧随其后；
     * 已结束的放在最后，按实际开始时间倒序排列。
     */
    private void sortPublicBoards(List<ExternalBoardSummaryVO> boards) {
        LocalDateTime now = LocalDateTime.now();
        boards.sort((first, second) -> comparePublicBoards(first, second, now));
    }

    private int comparePublicBoards(ExternalBoardSummaryVO first, ExternalBoardSummaryVO second, LocalDateTime now) {
        int firstPhase = boardPhase(first, now);
        int secondPhase = boardPhase(second, now);
        if (firstPhase != secondPhase) return Integer.compare(firstPhase, secondPhase);

        if (firstPhase == 2) {
            int compared = compareNullableDesc(boardStart(first), boardStart(second));
            if (compared != 0) return compared;
            compared = compareNullableDesc(boardEnd(first), boardEnd(second));
            if (compared != 0) return compared;
        } else {
            int compared = compareNullableAsc(boardStart(first), boardStart(second));
            if (compared != 0) return compared;
        }
        return Long.compare(second.getBoardId(), first.getBoardId());
    }

    private static int boardPhase(ExternalBoardSummaryVO board, LocalDateTime now) {
        LocalDateTime start = boardStart(board);
        LocalDateTime end = boardEnd(board);
        if (end != null && now.isAfter(end)) return 2;
        if (start != null && now.isBefore(start)) return 0;
        return 1;
    }

    private static LocalDateTime boardStart(ExternalBoardSummaryVO board) {
        return board.getActualStartTime() != null ? board.getActualStartTime() : board.getEventStart();
    }

    private static LocalDateTime boardEnd(ExternalBoardSummaryVO board) {
        return board.getActualEndTime() != null ? board.getActualEndTime() : board.getEventEnd();
    }

    private static int compareNullableAsc(LocalDateTime first, LocalDateTime second) {
        if (first == null && second == null) return 0;
        if (first == null) return 1;
        if (second == null) return -1;
        return first.compareTo(second);
    }

    private static int compareNullableDesc(LocalDateTime first, LocalDateTime second) {
        if (first == null && second == null) return 0;
        if (first == null) return 1;
        if (second == null) return -1;
        return second.compareTo(first);
    }

    // A competition contributes to rating once, using its earliest open board.
    public Long ratingBoardId(Long eventId) {
        ExternalBoard board = externalBoardMapper.selectOne(new QueryWrapper<ExternalBoard>()
                .eq("event_id", eventId).eq("is_external_open", true).orderByAsc("board_id").last("LIMIT 1"));
        return board == null ? null : board.getBoardId();
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> resolverParticipants(Long boardId, UserProfileVO currentUser) {
        if (currentUser == null)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED, "未登录或会话已失效");
        if ("school_admin".equals(currentUser.getRole()) || !com.cwnupaa.backend.utils.SecurityUtils.hasPermission(currentUser, "manage_contest"))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "权限不足，无法查看比赛结果");
        Event event=boardEvent(boardId);
        LocalDateTime end=event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        boolean rankUnavailable=end == null || LocalDateTime.now().isBefore(end);
        List<RankItemVO> rows;
        if (rankUnavailable) {
            Map<Long,RankItemVO> roster=new LinkedHashMap<>();
            prepareParticipantInfo(event,roster,false);
            roster.putAll(externalBoardRosterService.rankRows(boardId, isTeamEvent(event), false, false));
            rows=new ArrayList<>(roster.values());
            enrichOrganizations(rows,getConfig(boardId).getOrganizationDisplay());
            rows.sort(Comparator.comparing(row -> row.getName()==null ? "" : row.getName()));
        } else {
            // This method is reachable only through the contest-management route.
            // It can access a closed board, and computes the final unfrozen result.
            rows=buildBoardDetail(boardId,null,"team",null,null,true,true).getRows();
        }
        List<Map<String,Object>> participants = rows.stream().map(row -> {
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("itemId",row.getItemId()); item.put("name",row.getName()); item.put("organization",row.getOrganization());
            item.put("rank",rankUnavailable ? null : row.getRank()); item.put("isGirl",row.getIsGirl()); item.put("isStar",row.getIsStar());
            item.put("solved",rankUnavailable ? null : row.getSolved()); item.put("penalty",rankUnavailable ? null : row.getPenalty());
            return item;
        }).toList();
        return Map.of("rankUnavailable", rankUnavailable, "participants", participants);
    }

    public record CaptureParticipant(String id, String name, String members, String organization,
                                     String seatNumber, List<String> seats, String thumbnailUrl) {}

    public record CaptureRoster(String eventName, String boardName, boolean team, String organizationDisplay,
                                List<CaptureParticipant> participants) {}

    private record CaptureSeats(String primary, List<String> all) {}

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CaptureRoster captureRoster(Long boardId) {
        ExternalBoard board = requireBoard(boardId);
        Event event = resolverPhotoService.photoEvent(boardId);
        boolean team = isTeamEvent(event);
        String display = organizationDisplay(board);
        Map<Long, RankItemVO> roster = new LinkedHashMap<>();
        Map<Long, CaptureSeats> seats = new HashMap<>();
        prepareParticipantInfo(event, roster, false, seats);
        roster.putAll(externalBoardRosterService.rankRows(boardId, team, false, false));
        var rows = new ArrayList<>(roster.values());
        enrichOrganizations(rows, display);
        Map<Long, String> thumbnails = resolverPhotoService.captureThumbnails(boardId);
        var participants = rows.stream().map(row -> {
            CaptureSeats assigned = seats.get(row.getItemId());
            return new CaptureParticipant(row.getItemId().toString(), row.getName(), row.getMembers(),
                    row.getOrganization(), assigned == null ? null : assigned.primary(), assigned == null ? List.of() : assigned.all(),
                    thumbnails.get(row.getItemId()));
        }).toList();
        return new CaptureRoster(event.getName(), board.getName(), team, display, participants);
    }

    public ExternalBoardConfigDTO getConfig(Long boardId) {
        ExternalBoard board = requireBoard(boardId);
        ExternalBoardConfigDTO dto = new ExternalBoardConfigDTO();
        BeanUtils.copyProperties(board, dto);
        dto.setOverallGroupName(StringUtils.hasText(board.getOverallGroupName()) ? board.getOverallGroupName() : "总榜");
        dto.setExternalOpen(board.getExternalOpen());
        dto.setUnfrozen(board.getUnfrozen());
        dto.setFreezeTime(board.getFreezeTime());
        dto.setOrganizationDisplay(organizationDisplay(board));
        try {
            dto.setResolverSettings(StringUtils.hasText(board.getResolverSettings())
                    ? jsonMapper.readValue(board.getResolverSettings(), ResolverSettingsDTO.class) : new ResolverSettingsDTO());
        } catch (JsonProcessingException e) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "滚榜设置无法读取", e);
        }
        dto.setResolverSingleStep(!Boolean.FALSE.equals(board.getResolverSingleStep()));
        dto.setResolverSpeed(board.getResolverSpeed() == null ? 1.0 : board.getResolverSpeed());
        dto.setResolverEnabled(Boolean.TRUE.equals(board.getResolverEnabled()));
        dto.setResolverPasswordSet(StringUtils.hasText(board.getResolverPasswordHash()));
        try {
            if (board.getMedalConfig() != null && !board.getMedalConfig().trim().isEmpty()) {
                dto.setMedalConfig(jsonMapper.readValue(board.getMedalConfig(), ExternalBoardConfigDTO.MedalConfig.class));
            } else {
                dto.setMedalConfig(new ExternalBoardConfigDTO.MedalConfig());
            }
        } catch (JsonProcessingException e) {
            dto.setMedalConfig(new ExternalBoardConfigDTO.MedalConfig());
        }
        var problems = eventProblemMapper.selectActiveBoardProblems(boardId);
        problems.forEach(problem -> problem.setScore(problemMaximum(problem.getScore())));
        dto.setProblems(problems);
        return dto;
    }

    @Transactional
    public void updateConfig(ExternalBoardConfigDTO dto) {
        lockBoard(dto.getBoardId());
        ExternalBoard board = requireBoard(dto.getBoardId());
        String section = dto.getConfigSection() == null ? "all" : dto.getConfigSection();
        if (!Set.of("all", "board", "resolver").contains(section))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "配置类型无效");
        boolean updateBoard = !"resolver".equals(section);
        boolean updateResolver = !"board".equals(section);
        // Separate editors update disjoint fields under the same board lock.
        if (updateBoard) {
            board.setName(validateBoardName(dto.getName()));
            if (dto.getOverallGroupName() != null) {
                String name = dto.getOverallGroupName().strip();
                if (name.length() > 100 || name.chars().anyMatch(Character::isISOControl))
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "总榜名称最多 100 个字符，须为单行文字");
                board.setOverallGroupName(name.isEmpty() ? "总榜" : name);
            }
            if (dto.getOrganizationDisplay() != null) {
                if (!Set.of("school", "university").contains(dto.getOrganizationDisplay()))
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "组织显示方式无效");
                board.setOrganizationDisplay(dto.getOrganizationDisplay());
            }
            board.setExternalOpen(Boolean.TRUE.equals(dto.getExternalOpen()));
            board.setUnfrozen(Boolean.TRUE.equals(dto.getUnfrozen()));
            board.setActualStartTime(dto.getActualStartTime());
            board.setActualEndTime(dto.getActualEndTime());
            board.setFreezeTime(dto.getFreezeTime());
        }
        Event event = eventMapper.selectById(board.getEventId());
        if ("resolver".equals(section) && !"XCPC".equals(event.getType()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "仅 XCPC 外榜支持滚榜配置");
        if (updateResolver) {
            if (dto.getResolverEnabled() != null) board.setResolverEnabled(Boolean.TRUE.equals(dto.getResolverEnabled()));
            if (dto.getResolverSettings() != null) {
                ResolverSettingsDTO settings = dto.getResolverSettings();
                settings.validate();
                if (!settings.getAwards().getCustomAwards().isEmpty()) {
                    Set<Long> approved = new HashSet<>();
                    if (Integer.valueOf(1).equals(event.getIsTeam())) {
                        signupTeamMapper.selectList(new QueryWrapper<SignupTeam>().eq("event_id", event.getEventId()).eq("status", "approved"))
                                .forEach(s -> approved.add(s.getSignupId()));
                    } else {
                        signupPersonalMapper.selectList(new QueryWrapper<SignupPersonal>().eq("event_id", event.getEventId()).eq("status", "approved"))
                                .forEach(s -> approved.add(s.getUserId()));
                    }
                    if (settings.getAwards().getCustomAwards().stream().flatMap(a -> a.getParticipantIds().stream()).anyMatch(id -> id < 0)) {
                        approved.addAll(externalBoardRosterService.participantIds(board.getBoardId()));
                    }
                    if (settings.getAwards().getCustomAwards().stream().flatMap(a -> a.getParticipantIds().stream()).anyMatch(id -> !approved.contains(id)))
                        throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "自定义奖项只能选择当前赛事已通过报名或已导入本外榜的参赛者");
                }
                try { board.setResolverSettings(jsonMapper.writeValueAsString(settings)); }
                catch (JsonProcessingException e) { throw new IllegalArgumentException("滚榜设置无效", e); }
            }
            if (dto.getResolverSingleStep() != null) board.setResolverSingleStep(dto.getResolverSingleStep());
            if (dto.getResolverSpeed() != null) {
                if (!Double.isFinite(dto.getResolverSpeed()) || dto.getResolverSpeed() < 0.25 || dto.getResolverSpeed() > 4)
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "滚榜播放速度必须在 0.25 至 4 之间");
                board.setResolverSpeed(dto.getResolverSpeed());
            }
            if (StringUtils.hasText(dto.getResolverPassword())) {
                if (dto.getResolverPassword().length() < 12 || dto.getResolverPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "滚榜密码须至少 12 个字符，UTF-8 编码不得超过 72 字节");
                board.setResolverPasswordHash(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(dto.getResolverPassword()));
            }
        }
        if (Boolean.TRUE.equals(board.getResolverEnabled())) {
            if (!"XCPC".equals(event.getType()))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "仅 XCPC 外榜可启用滚榜");
            if (!Boolean.TRUE.equals(board.getUnfrozen()) && !StringUtils.hasText(board.getResolverPasswordHash()))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "封榜时启用滚榜必须设置密码");
        }
        LocalDateTime start = board.getActualStartTime() != null ? board.getActualStartTime() : event.getEventStart();
        LocalDateTime end = board.getActualEndTime() != null ? board.getActualEndTime() : event.getEventEnd();
        if (start == null || end == null || !start.isBefore(end)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
        if (board.getFreezeTime() != null && (board.getFreezeTime().isBefore(start) || board.getFreezeTime().isAfter(end))) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "封榜时间须在比赛时间内");
        }
        if (updateResolver && (!"resolver".equals(section) || dto.getMedalConfig() != null)) {
            try {
                board.setMedalConfig(dto.getMedalConfig() == null ? "{}" : jsonMapper.writeValueAsString(dto.getMedalConfig()));
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("奖牌配置无效", e);
            }
        }
        externalBoardMapper.updateById(board);
        if (updateBoard && dto.getProblems() != null) {
            var problems = dto.getProblems().stream()
                    .map(pc -> new ProblemUpdate(problemDisplayId(pc.getDisplayId()), problemTitle(pc.getName()), null,
                            pc.getScore(), pc.getTimeLimit(), pc.getMemoryLimit(), false, null))
                    .toList();
            synchronizeProblems(board.getBoardId(), board.getEventId(), problems, false);
        }
    }

    // （保留原有的单条提交方法，以防其他内部接口仍在使用）
    @Transactional
    public boolean processExternalSubmission(Long boardId, String contestAccount, String problemCode, String status, Integer score, String code, String lang, LocalDateTime submitTime, Integer timeUsage, Integer memoryUsage, String rid) {
        lockBoard(boardId);
        Event event = boardEvent(boardId);
        Long eventId = event.getEventId();

        if (StringUtils.hasText(rid)) {
            Long count = submitRecordMapper.selectCount(new QueryWrapper<SubmitRecord>().eq("board_id", boardId).eq("rid", rid));
            if (count > 0) return false;
        }

        Long userId = null;
        Long signupTeamId = null;
        String cleanAccount = contestAccount != null ? contestAccount.strip() : "";
        if (cleanAccount.isEmpty()) return false;

        if (event.getIsTeam() == 1) {
            boolean matched = false;
            List<SignupTeamDetail> details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>().eq("contest_account", cleanAccount));
            for (SignupTeamDetail detail : details) {
                SignupTeam signupTeam = signupTeamMapper.selectById(detail.getSignupTeamId());
                if (signupTeam != null && signupTeam.getEventId().equals(eventId) && "approved".equals(signupTeam.getStatus())) {
                    userId = detail.getUserId();
                    signupTeamId = signupTeam.getSignupId();
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                SignupTeam team = signupTeamMapper.selectOne(new QueryWrapper<SignupTeam>().eq("event_id", eventId).eq("contest_account", cleanAccount).eq("status", "approved"));
                if (team != null) signupTeamId = team.getSignupId();
            }
        } else {
            SignupPersonal personal = signupPersonalMapper.selectOne(new QueryWrapper<SignupPersonal>().eq("event_id", eventId).eq("contest_account", cleanAccount).eq("status", "approved"));
            if (personal != null) userId = personal.getUserId();
        }
        ExternalBoardRosterService.AccountMatch imported = userId == null && signupTeamId == null
                ? externalBoardRosterService.accounts(boardId).get(cleanAccount) : null;
        if (userId == null && signupTeamId == null && imported == null) return false;

        EventProblem ep = eventProblemMapper.selectOne(new QueryWrapper<EventProblem>().eq("board_id", boardId).eq("active", true).and(w -> w.eq("problem", problemCode).or().eq("display_id", problemCode)));
        if (ep == null) return false;

        SubmitRecord record = new SubmitRecord();
        record.setEventId(eventId);
        record.setBoardId(boardId);
        record.setUserId(userId);
        record.setSignupTeamId(signupTeamId);
        if (imported != null) {
            record.setExternalParticipantId(imported.participantId());
            record.setExternalMemberId(imported.memberId());
        }
        record.setProblemRelationId(ep.getRelationId());
        record.setProblemId(ep.getDisplayId());
        record.setProblemName(ep.getProblem());
        record.setResult(status);
        record.setScore(score == null ? BigDecimal.ZERO : BigDecimal.valueOf(score));
        record.setCodeContent(Objects.requireNonNullElse(code, ""));
        record.setLanguage(Objects.requireNonNullElse(lang, ""));
        record.setSubmitTime(submitTime != null ? submitTime : LocalDateTime.now());
        record.setTimeUsage(timeUsage);
        record.setMemoryUsage(memoryUsage);
        record.setCodeLength(code != null ? code.length() : 0);
        record.setRid(rid);

        submitRecordMapper.insert(record);
        return true;
    }

    private Event requirePublicEvent(Long boardId) {
        Event event = boardEvent(boardId);
        if (!Boolean.TRUE.equals(event.getExternalOpen())) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "榜单未开放");
        }
        return event;
    }

    public Map<String, Object> getBoardSubmissions(Long boardId, int page, int size, String problemId, String status, String keyword) {
        return getBoardSubmissions(boardId, page, size, problemId, status, keyword, null, null, null);
    }

    public Map<String, Object> getBoardSubmissions(Long boardId, int page, int size, String problemId,
                                                  String status, String keyword, Long signupTeamId,
                                                  Long userId, Long timePoint) {
        if (page < 1 || page > 1000000 || size < 1 || size > 200)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "分页参数无效，每页最多200条");
        Event event = requirePublicEvent(boardId);
        Long eventId = event.getEventId();

        LocalDateTime freezeTimeConf = event.getFreezeTime();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        final LocalDateTime effectiveFreezeTime = (freezeTimeConf == null) ? end.minusHours(1) : freezeTimeConf;
        final boolean isUnfrozen = Boolean.TRUE.equals(event.getUnfrozen());

        Map<String, Integer> problemMaxScores = new HashMap<>();
        eventProblemMapper.selectList(new QueryWrapper<EventProblem>().eq("board_id", boardId).eq("active", true))
                .forEach(ep -> problemMaxScores.put(ep.getDisplayId(), problemMaximum(ep.getScore())));

        QueryWrapper<SubmitRecord> query = new QueryWrapper<>();
        query.eq("board_id", boardId);
        constrainBoardRecords(query, event);
        if (signupTeamId != null) {
            if (signupTeamId < 0 && signupTeamId != Long.MIN_VALUE) query.eq("external_participant_id", -signupTeamId);
            else query.eq("signup_team_id", signupTeamId);
        }
        if (userId != null) {
            if (userId < 0 && userId != Long.MIN_VALUE) {
                query.eq(isTeamEvent(event) && "GPLT".equals(event.getType()) ? "external_member_id" : "external_participant_id", -userId);
            } else query.eq("user_id", userId);
        }
        if (timePoint != null) {
            query.le("submit_time", LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), ZoneId.systemDefault()));
        }
        if (StringUtils.hasText(problemId)) query.eq("problem_id", problemId);
        if (StringUtils.hasText(status)) {
            if ("PENDING".equalsIgnoreCase(status)) {
                query.and(w -> {
                    w.eq("result", status);
                    if (!isUnfrozen) w.or().gt("submit_time", effectiveFreezeTime);
                });
            } else {
                query.eq("result", status);
                if (!isUnfrozen) query.le("submit_time", effectiveFreezeTime);
            }
        }

        if (StringUtils.hasText(keyword)) {
            List<Long> userIds = userMapper.selectList(new QueryWrapper<Users>().like("real_name", keyword).select("user_id")).stream().map(Users::getUserId).collect(Collectors.toList());
            List<Long> signupTeamIds = signupTeamMapper.selectList(new QueryWrapper<SignupTeam>().eq("event_id", eventId).like("team_name", keyword).select("signup_id")).stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
            if (!userIds.isEmpty()) {
                List<SignupTeamDetail> details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>().in("user_id", userIds));
                if (!details.isEmpty()) {
                    signupTeamIds.addAll(details.stream().map(SignupTeamDetail::getSignupTeamId).collect(Collectors.toList()));
                }
            }
            final List<Long> finalSignupTeamIds = signupTeamIds.stream().filter(Objects::nonNull).distinct().collect(Collectors.toList());
            query.and(w -> {
                w.apply("""
                        EXISTS (SELECT 1 FROM external_board_participant p
                            JOIN external_board_participant_member m ON m.participant_id = p.participant_id
                            WHERE p.participant_id = submit_record.external_participant_id AND (p.name LIKE {0} OR m.name LIKE {0}))
                        """, "%" + keyword + "%");
                if (!userIds.isEmpty()) w.or().in("user_id", userIds);
                if (!finalSignupTeamIds.isEmpty()) w.or().in("signup_team_id", finalSignupTeamIds);
            });
        }
        query.orderByDesc("submit_time");

        Page<SubmitRecord> pageParam = new Page<>(page, size);
        Page<SubmitRecord> recordPage = submitRecordMapper.selectPage(pageParam, query);

        Set<Long> uids = new HashSet<>();
        Set<Long> signupTeamIds = new HashSet<>();
        Set<Long> importedIds = new HashSet<>();
        Set<Long> importedMemberIds = new HashSet<>();
        boolean teamEvent = isTeamEvent(event);
        recordPage.getRecords().forEach(r -> {
            if (r.getUserId() != null) uids.add(r.getUserId());
            if (r.getSignupTeamId() != null) signupTeamIds.add(r.getSignupTeamId());
            if (r.getExternalParticipantId() != null) importedIds.add(r.getExternalParticipantId());
            if (teamEvent && r.getExternalMemberId() != null) importedMemberIds.add(r.getExternalMemberId());
        });

        Map<Long, String> userNames = new HashMap<>();
        Map<Long, String> teamNames = new HashMap<>();
        if (!uids.isEmpty())
            userMapper.selectBatchIds(uids).forEach(u -> userNames.put(u.getUserId(), u.getRealName()));
        if (!signupTeamIds.isEmpty())
            signupTeamMapper.selectBatchIds(signupTeamIds).forEach(t -> teamNames.put(t.getSignupId(), t.getTeamName()));
        Map<Long, String> importedNames = importedIds.isEmpty() ? Map.of() : externalBoardRosterService.participantNames(boardId, importedIds);
        Map<Long, String> importedMemberNames = importedMemberIds.isEmpty() ? Map.of() : externalBoardRosterService.memberNames(boardId, importedMemberIds);

        Set<Long> reactions = canPublishReaction(event)
                ? boardReactionService.available(recordPage.getRecords().stream().map(SubmitRecord::getSubmitRecordId).toList())
                : Set.of();
        List<BoardSubmissionVO> vos = recordPage.getRecords().stream().map(r -> {
            BoardSubmissionVO vo = new BoardSubmissionVO();
            vo.setSubmissionId(r.getSubmitRecordId());
            vo.setDisplayId(r.getProblemId());
            vo.setProblemName(r.getProblemName());
            vo.setUserName(r.getUserId() != null ? userNames.getOrDefault(r.getUserId(), "Unknown") : "");
            vo.setTeamName(r.getSignupTeamId() != null ? teamNames.getOrDefault(r.getSignupTeamId(), "") : "");
            if (r.getExternalParticipantId() != null) {
                String importedName = importedNames.getOrDefault(r.getExternalParticipantId(), "");
                if (teamEvent) {
                    vo.setTeamName(importedName);
                    if (r.getExternalMemberId() != null) vo.setUserName(importedMemberNames.getOrDefault(r.getExternalMemberId(), ""));
                } else vo.setUserName(importedName);
            }
            if (StringUtils.isEmpty(vo.getUserName()) && !StringUtils.isEmpty(vo.getTeamName()))
                vo.setUserName(vo.getTeamName());
            vo.setLanguage(r.getLanguage());
            vo.setSubmitTime(r.getSubmitTime());
            vo.setLength(r.getCodeLength());

            boolean isFrozen = !isUnfrozen && r.getSubmitTime().isAfter(effectiveFreezeTime);
            if (isFrozen) {
                vo.setStatus("PENDING");
                vo.setScore(null);
                vo.setScoreDisplay("-");
                vo.setTime("-");
                vo.setMemory("-");
            } else {
                vo.setHasReaction(reactions.contains(r.getSubmitRecordId()));
                vo.setStatus(r.getResult());
                vo.setScore(r.getScore());
                int max = problemMaxScores.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
                int real = scaledScore(r, max, event.getType());
                vo.setScoreDisplay(real + "/" + max);
                vo.setTime(r.getTimeUsage() != null ? r.getTimeUsage() + " ms" : "-");
                vo.setMemory(r.getMemoryUsage() != null ? r.getMemoryUsage() + " KB" : "-");
            }
            return vo;
        }).collect(Collectors.toList());

        Map<String, Object> res = new HashMap<>();
        res.put("records", vos);
        res.put("total", recordPage.getTotal());
        return res;
    }

    private boolean canPublishReaction(Event event) {
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        return Boolean.TRUE.equals(event.getUnfrozen()) && end != null && !LocalDateTime.now().isBefore(end);
    }

    public String reactionFilename(Long boardId, Long submissionId) {
        Event event = requirePublicEvent(boardId);
        if (!canPublishReaction(event))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "比赛结束并解除封榜后可播放 Reaction");
        QueryWrapper<SubmitRecord> query = new QueryWrapper<SubmitRecord>().select("rid")
                .eq("board_id", boardId).eq("submit_record_id", submissionId);
        constrainBoardRecords(query, event);
        SubmitRecord submission = submitRecordMapper.selectOne(query);
        if (submission == null || submission.getRid() == null)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "提交记录不存在");
        return BoardReactionService.downloadFilename(submission.getRid());
    }

    public Map<String, String> getSubmissionCode(Long submissionId) {
        SubmitRecord r = submitRecordMapper.selectById(submissionId);
        if (r == null) throw new RuntimeException("Record not found");
        Event event = requirePublicEvent(r.getBoardId());
        if (r.getProblemRelationId() != null) {
            EventProblem problem = eventProblemMapper.selectById(r.getProblemRelationId());
            if (problem == null || !Boolean.TRUE.equals(problem.getActive()))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "题目已从外榜移除");
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime endTime = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        if (now.isBefore(endTime)) throw new RuntimeException("Competition is running. Code details are hidden.");
        if (!Boolean.TRUE.equals(event.getUnfrozen()))
            throw new RuntimeException("Code details are not available until the contest is unfrozen.");
        LocalDateTime startTime = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        if (isXcpc(event) && (r.getSubmitTime() == null || (startTime != null && r.getSubmitTime().isBefore(startTime)) || r.getSubmitTime().isAfter(endTime)))
            throw new RuntimeException("Submission is outside the competition period.");
        Map<String, String> map = new HashMap<>();
        map.put("content", r.getCodeContent());
        map.put("language", r.getLanguage());
        return map;
    }

    public BoardVO getBoardDetail(Long boardId, Long timePoint, String scope, String groupFilter, UserProfileVO currentUser) {
        return buildBoardDetail(boardId, timePoint, scope, groupFilter, currentUser, null);
    }

    private BoardVO buildBoardDetail(Long boardId, Long timePoint, String scope, String groupFilter, UserProfileVO currentUser, Boolean unfreezeOverride) {
        return buildBoardDetail(boardId, timePoint, scope, groupFilter, currentUser, unfreezeOverride, false);
    }

    private BoardVO buildBoardDetail(Long boardId, Long timePoint, String scope, String groupFilter, UserProfileVO currentUser, Boolean unfreezeOverride, boolean allowClosedBoard) {
        Event event = allowClosedBoard ? boardEvent(boardId) : requirePublicEvent(boardId);
        if (unfreezeOverride != null) event.setUnfrozen(unfreezeOverride);
        Long eventId = event.getEventId();

        boolean isAdmin = currentUser != null && ("supper_admin".equals(currentUser.getRole()) || "admin".equals(currentUser.getRole()));

        ExternalBoardConfigDTO config = getConfig(boardId);
        BoardVO vo = new BoardVO();
        vo.setEventId(eventId);
        vo.setBoardId(boardId);
        vo.setTitle(event.getName());
        vo.setSessionName(config.getName());
        if (StringUtils.hasText(config.getOverallGroupName())) vo.setOverallGroupName(config.getOverallGroupName());
        vo.setIsTeam(event.getIsTeam());
        vo.setUnfrozen(Boolean.TRUE.equals(event.getUnfrozen()));
        vo.setResolverEnabled(Boolean.TRUE.equals(config.getResolverEnabled()));
        String type = event.getType();
        if (type == null || type.isEmpty()) type = "XCPC";
        vo.setType(type);
        LocalDateTime now = LocalDateTime.now();
        if (timePoint != null) {
            now = LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), ZoneId.systemDefault());
        }
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        LocalDateTime freezeTime = event.getFreezeTime();

        vo.setStartTime(start);
        vo.setEndTime(end);
        if (freezeTime != null) vo.setFreezeTime(freezeTime.toString());

        if (now.isBefore(start)) vo.setStatus("PENDING");
        else if (now.isAfter(end)) vo.setStatus("ENDED");
        else if (!Boolean.TRUE.equals(event.getUnfrozen()) && isFrozenTime(now, end, freezeTime))
            vo.setStatus("FROZEN");
        else vo.setStatus("RUNNING");

        List<BoardVO.ProblemInfo> problemInfos = config.getProblems().stream().map(p -> {
            BoardVO.ProblemInfo pi = new BoardVO.ProblemInfo();
            pi.setId(p.getDisplayId());
            pi.setName(p.getName());
            pi.setColor(p.getColor());
            pi.setScore(p.getScore());
            pi.setTimeLimit(p.getTimeLimit());
            pi.setMemoryLimit(p.getMemoryLimit());
            return pi;
        }).collect(Collectors.toList());
        vo.setProblems(problemInfos);

        QueryWrapper<SubmitRecord> queryWrapper = new QueryWrapper<SubmitRecord>().eq("board_id", boardId).orderByAsc("submit_time", "submit_record_id");
        constrainBoardRecords(queryWrapper, event);
        if (timePoint != null) {
            queryWrapper.le("submit_time", now);
        }
        List<SubmitRecord> records = submitRecordMapper.selectList(queryWrapper);

        List<RankItemVO> rows = new ArrayList<>();

        if ("GPLT".equals(type)) {
            if ("personal".equalsIgnoreCase(scope)) {
                rows = calculateGPLTPersonalRank(event, records, config, now, isAdmin);
                calculateGPLTPersonalStats(vo, records, config, now, rows);
            } else {
                rows = calculateGPLTTeamRank(event, records, config, now, isAdmin);
            }
        } else if ("LANQIAO".equals(type)) {
            rows = calculateLanqiaoRank(event, records, config, isAdmin);
            calculateGPLTPersonalStats(vo, records, config, now, rows);
        } else {
            List<RankItemVO> allRows = calculateXCPCRank(event, records, config, isAdmin);
            // Problem aggregates must obey the same freeze boundary as the rank.
            LocalDateTime visibleUntil = freezeTime != null ? freezeTime : end.minusHours(1);
            List<SubmitRecord> visibleRecords = Boolean.TRUE.equals(event.getUnfrozen()) ? records
                    : records.stream().filter(r -> !r.getSubmitTime().isAfter(visibleUntil)).toList();
            calculateProblemStatsXCPC(event, vo, visibleRecords);
            rows = allRows;
        }

        enrichOrganizations(rows, config.getOrganizationDisplay());

        List<RankItemVO> overallRows = rows;
        boolean xcpc = "XCPC".equals(type);
        String awardScope = "GPLT".equals(type) && "personal".equalsIgnoreCase(scope) ? "personal" : "team";
        vo.setAwardGroups(externalBoardAwardGroupService.listPublic(boardId, awardScope).stream()
                .map(group -> {
                    var awards = group.awards();
                    return new BoardVO.AwardGroup(group.id(), group.name(),
                            ExternalBoardAwardStandings.project(overallRows, group.participantIds(), group.rankingParticipantIds(), xcpc,
                                    awards.showMedals() ? group.gold() : 0, awards.showMedals() ? group.silver() : 0,
                                    awards.showMedals() ? group.bronze() : 0),
                            new BoardVO.GroupAwardOptions(awards.showPodium(), awards.bestFemaleTeam(),
                                    awards.firstToSolve(), awards.solvedCount(), awards.customAwards()));
                })
                .toList());

        if (StringUtils.hasText(groupFilter) && !"all".equals(groupFilter)) {
            rows = rows.stream().filter(r -> groupFilter.equals(r.getGroup())).collect(Collectors.toList());
        }

        vo.setRows(rows);
        return vo;
    }

    private final java.util.concurrent.Semaphore resolverRequests = new java.util.concurrent.Semaphore(2);
    private final java.util.concurrent.Semaphore resolverPasswordChecks = new java.util.concurrent.Semaphore(4);
    private final com.github.benmanes.caffeine.cache.Cache<String, Deque<Long>> resolverAttempts = com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(20000).expireAfterAccess(java.time.Duration.ofMinutes(2)).build();

    public Map<String, Object> resolveBoard(Long boardId, String password) {
        return resolveBoard(boardId,password,"internal");
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> resolveBoard(Long boardId, String password, String source) {
        if (!resolverRequests.tryAcquire())
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "正在准备其他滚榜数据，请稍后重试");
        try { return prepareResolver(boardId, password, source); }
        finally { resolverRequests.release(); }
    }

    private Map<String, Object> prepareResolver(Long boardId, String password, String source) {
        Event event = requirePublicEvent(boardId);
        ExternalBoard board = requireBoard(boardId);
        if (!"XCPC".equals(event.getType()) || !Boolean.TRUE.equals(board.getResolverEnabled()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "滚榜未启用");
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        if (end == null || LocalDateTime.now().isBefore(end))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "比赛结束后才能滚榜");
        if (!Boolean.TRUE.equals(board.getUnfrozen())) {
            Deque<Long> attempts = resolverAttempts.get(boardId+":"+source, ignored -> new ArrayDeque<>());
            synchronized (attempts) {
                long now = System.currentTimeMillis();
                while (!attempts.isEmpty() && attempts.peekFirst() < now - 60_000) attempts.removeFirst();
                if (attempts.size() >= 10)
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "尝试过于频繁，请稍后重试");
                attempts.addLast(now);
            }
            String hash = board.getResolverPasswordHash();
            boolean matches = false;
            if (StringUtils.hasText(hash) && password != null && password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72) {
                if (!resolverPasswordChecks.tryAcquire())
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "正在验证其他滚榜请求，请稍后重试");
                try { matches = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().matches(password, hash); }
                finally { resolverPasswordChecks.release(); }
            }
            if (!matches)
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "滚榜密码错误");
            synchronized (attempts) { attempts.clear(); }
        }
        BoardVO frozen = buildBoardDetail(boardId, null, "team", null, null, false);
        BoardVO full = buildBoardDetail(boardId, null, "team", null, null, true);
        resolverPhotoService.attach(boardId, frozen, full);
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime freeze = event.getFreezeTime() != null ? event.getFreezeTime() : end.minusHours(1);
        Set<Long> participantIds=full.getRows().stream().map(RankItemVO::getItemId).collect(Collectors.toSet());
        Set<String> problemIds=full.getProblems().stream().map(BoardVO.ProblemInfo::getId).collect(Collectors.toSet());
        List<Map<String,Object>> submissions = new ArrayList<>();
        var resolverRecords = new QueryWrapper<SubmitRecord>().eq("board_id", boardId).orderByAsc("submit_time", "submit_record_id");
        constrainBoardRecords(resolverRecords, event);
        for (SubmitRecord record : submitRecordMapper.selectList(resolverRecords)) {
            Long id=getParticipantId(event,record);
            if(id==null || !participantIds.contains(id) || !problemIds.contains(record.getProblemId())) continue;
            Map<String,Object> submission=new LinkedHashMap<>();
            submission.put("submissionId",record.getSubmitRecordId()); submission.put("participantId",id);
            submission.put("problemId",record.getProblemId()); submission.put("timeMillis",Duration.between(start,record.getSubmitTime()).toMillis());
            submission.put("result",record.getResult()); submission.put("frozen",record.getSubmitTime().isAfter(freeze));
            submissions.add(submission);
        }
        ExternalBoardConfigDTO resolverConfig = getConfig(boardId);
        return Map.of("frozenBoard", frozen, "finalBoard", full, "submissions",submissions,
                "medalConfig",resolverConfig.getMedalConfig(),
                "resolutionSteps", resolverEngineService.generate(frozen, full, submissions, !Boolean.FALSE.equals(board.getResolverSingleStep()), resolverConfig.getResolverSettings()),
                "resolverSettings", resolverConfig.getResolverSettings(),
                "coverUrl", resolverPhotoService.coverUrl(boardId),
                "resolverSingleStep", !Boolean.FALSE.equals(board.getResolverSingleStep()),
                "resolverSpeed", board.getResolverSpeed() == null ? 1.0 : board.getResolverSpeed());
    }

    public BoardStatsVO getStatistics(Long boardId, Long timePoint) {
        Event event = requirePublicEvent(boardId);
        Long eventId = event.getEventId();

        ExternalBoardConfigDTO config = getConfig(boardId);
        BoardStatsVO stats = new BoardStatsVO();

        List<ExternalBoardConfigDTO.ProblemConfig> problems = config.getProblems();
        stats.setProblemCount(problems.size());

        LocalDateTime now = LocalDateTime.now();
        if (timePoint != null) {
            now = LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), ZoneId.systemDefault());
        }

        LocalDateTime freezeTimeConf = event.getFreezeTime();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        final LocalDateTime effectiveFreezeTime = (freezeTimeConf == null) ? end.minusHours(1) : freezeTimeConf;
        final boolean isUnfrozen = Boolean.TRUE.equals(event.getUnfrozen());

        QueryWrapper<SubmitRecord> queryWrapper = new QueryWrapper<SubmitRecord>().eq("board_id", boardId);
        constrainBoardRecords(queryWrapper, event);
        LocalDateTime queryTimeLimit = null;
        if (timePoint != null) {
            queryTimeLimit = now;
            if (!isUnfrozen && now.isAfter(effectiveFreezeTime)) {
                queryTimeLimit = effectiveFreezeTime;
            }
            queryWrapper.le("submit_time", queryTimeLimit);
        } else if (!isUnfrozen) {
            queryTimeLimit = effectiveFreezeTime;
            queryWrapper.le("submit_time", queryTimeLimit);
        }

        List<SubmitRecord> records = submitRecordMapper.selectList(queryWrapper);
        stats.setTotalSubmissions(records.size());

        List<RankItemVO> rankList;
        String type = event.getType() != null ? event.getType() : "XCPC";

        if ("GPLT".equals(type)) rankList = calculateGPLTPersonalRank(event, records, config, queryTimeLimit, false);
        else if ("LANQIAO".equals(type)) rankList = calculateLanqiaoRank(event, records, config, false);
        else rankList = calculateXCPCRank(event, records, config, false);

        enrichOrganizations(rankList, config.getOrganizationDisplay());
        stats.setParticipantCount(rankList.size());
        long orgCount = rankList.stream().map(RankItemVO::getOrganization).filter(Objects::nonNull).filter(s -> !s.isEmpty() && !"CWNU".equals(s)).distinct().count();
        stats.setOrganizationCount((int) orgCount);

        Map<String, int[]> problemSubStats = new HashMap<>();
        for (ExternalBoardConfigDTO.ProblemConfig p : problems) problemSubStats.put(p.getDisplayId(), new int[]{0, 0});
        Map<String, Integer> maximums = problemMaximums(config);
        boolean scored = "GPLT".equals(type) || "LANQIAO".equals(type);

        for (SubmitRecord r : records) {
            if (!problemSubStats.containsKey(r.getProblemId())) continue;
            int[] counts = problemSubStats.get(r.getProblemId());

            boolean isAccepted;
            if (scored) {
                int maximum = maximums.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
                isAccepted = maximum > 0 && scaledScore(r, maximum, type) >= maximum;
            } else {
                isAccepted = isAc(r.getResult());
            }

            if (isAccepted) counts[0]++;
            else counts[1]++;
        }

        List<BoardStatsVO.SubmissionChartItem> subChart = new ArrayList<>();
        for (ExternalBoardConfigDTO.ProblemConfig p : problems) {
            int[] counts = problemSubStats.get(p.getDisplayId());
            subChart.add(new BoardStatsVO.SubmissionChartItem(p.getDisplayId(), counts[0], counts[1]));
        }
        stats.setSubmissionChart(subChart);

        List<BoardStatsVO.ProblemPassItem> probPassChart = subChart.stream().sorted((a, b) -> b.getAcCount().compareTo(a.getAcCount())).map(item -> new BoardStatsVO.ProblemPassItem(item.getProblemId(), item.getAcCount())).collect(Collectors.toList());
        stats.setProblemPassChart(probPassChart);

        Map<Integer, Integer> solvedDist = new HashMap<>();
        for (int i = 0; i <= problems.size(); i++) solvedDist.put(i, 0);

        for (RankItemVO r : rankList) {
            int solved = 0;
            if (scored) {
                if (r.getProblemStatus() != null) {
                    for (Map.Entry<String, RankItemVO.ProblemStatus> en : r.getProblemStatus().entrySet()) {
                        Integer s = en.getValue().getScore();
                        Integer max = maximums.get(en.getKey());
                        if (s != null && max != null && max > 0 && s >= max) solved++;
                    }
                }
            } else {
                solved = r.getSolved() != null ? r.getSolved() : 0;
            }
            if (solved > problems.size()) solved = problems.size();
            solvedDist.put(solved, solvedDist.getOrDefault(solved, 0) + 1);
        }

        List<BoardStatsVO.TeamPassItem> teamPassChart = new ArrayList<>();
        for (int i = 0; i <= problems.size(); i++) {
            teamPassChart.add(new BoardStatsVO.TeamPassItem(i, solvedDist.get(i)));
        }
        stats.setTeamPassChart(teamPassChart);

        return stats;
    }

    private static int problemMaximum(Integer score) {
        return score == null ? DEFAULT_PROBLEM_SCORE : score;
    }

    private static Map<String, Integer> problemMaximums(ExternalBoardConfigDTO config) {
        Map<String, Integer> maximums = new HashMap<>();
        for (var problem : config.getProblems()) maximums.put(problem.getDisplayId(), problemMaximum(problem.getScore()));
        return maximums;
    }

    private static int scaledScore(SubmitRecord record, int maximum, String type) {
        boolean lanqiao = "LANQIAO".equals(type);
        boolean gplt = "GPLT".equals(type);
        if (lanqiao && LANQIAO_ZERO_VERDICTS.contains(scoringVerdict(record))) return 0;
        if (gplt && isCompileError(record)) return 0;
        BigDecimal achieved = Objects.requireNonNullElse(record.getScore(), BigDecimal.ZERO);
        BigDecimal possible = PERCENT_MAXIMUM;
        if ((lanqiao || gplt) && record.getRawScore() != null && record.getRawMaxScore() != null && record.getRawMaxScore().signum() > 0) {
            achieved = record.getRawScore();
            possible = record.getRawMaxScore();
        }
        return achieved.max(BigDecimal.ZERO).min(possible).multiply(BigDecimal.valueOf(maximum))
                .divide(possible, 0, lanqiao ? RoundingMode.HALF_UP : RoundingMode.CEILING).intValueExact();
    }

    private static String scoringVerdict(SubmitRecord record) {
        return Objects.requireNonNullElse(record.getResult(), "").trim().toUpperCase(Locale.ROOT).replace('_', ' ');
    }

    private static boolean isCompileError(SubmitRecord record) {
        return switch (scoringVerdict(record)) {
            case "CE", "COMPILE ERROR", "COMPILATION ERROR" -> true;
            default -> false;
        };
    }

    private List<RankItemVO> calculateLanqiaoRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, boolean isAdmin) {
        Map<String, Integer> maxScores = problemMaximums(config);
        Map<Long, RankItemVO> rankMap = new HashMap<>();
        prepareParticipantInfo(event, rankMap, isAdmin);
        rankMap.putAll(externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), false, isAdmin));
        Map<Long, Map<String, Integer>> finalScores = new HashMap<>();
        Map<Long, Map<String, Long>> finalTimes = new HashMap<>();

        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime freezeTime = event.getFreezeTime();
        if (freezeTime == null)
            freezeTime = (event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd()).minusHours(1);

        // LANQIAO uses the latest submission, including CE and pending runs.
        // Proctor timestamps tie on upstream IDs rather than network arrival order.
        for (SubmitRecord r : records.stream().sorted(Comparator.comparing(SubmitRecord::getSubmitTime)
                .thenComparing(r -> r.getRid() != null && r.getRid().startsWith("proctor:") ? r.getRid() : "")
                .thenComparing(SubmitRecord::getSubmitRecordId, Comparator.nullsFirst(Long::compareTo))).toList()) {
            if ("Cancelled".equalsIgnoreCase(r.getResult())) continue;
            Long id = getParticipantId(event, r);
            if (id == null || !rankMap.containsKey(id)) continue;
            rankMap.get(id).setHasSubmission(true);
            if (!Boolean.TRUE.equals(event.getUnfrozen()) && r.getSubmitTime().isAfter(freezeTime)) continue;

            finalScores.putIfAbsent(id, new HashMap<>());
            finalTimes.putIfAbsent(id, new HashMap<>());
            Map<String, Integer> pScores = finalScores.get(id);
            Map<String, Long> pTimes = finalTimes.get(id);
            
            int max = maxScores.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
            int realScore = scaledScore(r, max, "LANQIAO");
            
            long currentMillis = Duration.between(start, r.getSubmitTime()).toMillis();
            if (currentMillis < 0) currentMillis = 0;

            pScores.put(r.getProblemId(), realScore);
            pTimes.put(r.getProblemId(), currentMillis);
        }

        for (Long id : rankMap.keySet()) {
            RankItemVO item = rankMap.get(id);
            Map<String, Integer> scores = finalScores.getOrDefault(id, new HashMap<>());
            Map<String, Long> times = finalTimes.getOrDefault(id, new HashMap<>());
            int total = 0;
            long lastTime = 0;
            for (Map.Entry<String, Integer> entry : scores.entrySet()) {
                RankItemVO.ProblemStatus ps = new RankItemVO.ProblemStatus();
                ps.setScore(entry.getValue());
                ps.setStatus("Scored");
                item.getProblemStatus().put(entry.getKey(), ps);
                total += entry.getValue();
                if (entry.getValue() > 0) {
                    lastTime = Math.max(lastTime, times.get(entry.getKey()));
                }
            }
            item.setTotalScore(total);
            item.setPenaltyMillis(lastTime);
        }
        List<RankItemVO> list = new ArrayList<>(rankMap.values());

        return assignGroupMedals(list);
    }

    private List<RankItemVO> calculateGPLTPersonalRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, LocalDateTime nowLimit, boolean isAdmin) {
        Map<String, Integer> maxScores = problemMaximums(config);

        Map<Long, RankItemVO> rankMap = new HashMap<>();
        if (isTeamEvent(event)) prepareGPLTParticipants(event, rankMap, isAdmin);
        else prepareParticipantInfo(event, rankMap, isAdmin);
        rankMap.putAll(externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), true, isAdmin));

        Map<Long, Map<String, Integer>> userBestScores = new HashMap<>();
        Map<Long, Map<String, Long>> userBestTimes = new HashMap<>();
        
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime freezeTime = event.getFreezeTime();
        if (freezeTime == null)
            freezeTime = (event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd()).minusHours(1);
        boolean isUnfrozen = Boolean.TRUE.equals(event.getUnfrozen());

        for (SubmitRecord r : records) {
            Long uid = getGPLTPersonalParticipantId(event, r);
            if (uid == null || !rankMap.containsKey(uid)) continue;
            rankMap.get(uid).setHasSubmission(true);
            if (!isUnfrozen && r.getSubmitTime().isAfter(freezeTime)) continue;
            if (isCompileError(r)) continue;

            userBestScores.putIfAbsent(uid, new HashMap<>());
            userBestTimes.putIfAbsent(uid, new HashMap<>());
            Map<String, Integer> pMap = userBestScores.get(uid);
            Map<String, Long> tMap = userBestTimes.get(uid);

            int problemMax = maxScores.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
            int real = scaledScore(r, problemMax, "GPLT");
            
            long currentMillis = Duration.between(start, r.getSubmitTime()).toMillis();
            if (currentMillis < 0) currentMillis = 0;

            Integer existingScore = pMap.get(r.getProblemId());
            if (existingScore == null || real > existingScore) {
                pMap.put(r.getProblemId(), real);
                tMap.put(r.getProblemId(), currentMillis);
            } else if (real == existingScore) {
                Long existingTime = tMap.get(r.getProblemId());
                if (existingTime == null || currentMillis < existingTime) {
                    tMap.put(r.getProblemId(), currentMillis);
                }
            }
        }

        for (RankItemVO item : rankMap.values()) {
            Map<String, Integer> scores = userBestScores.getOrDefault(item.getItemId(), new HashMap<>());
            Map<String, Long> times = userBestTimes.getOrDefault(item.getItemId(), new HashMap<>());
            int total = 0;
            long lastTime = 0;
            for (Map.Entry<String, Integer> en : scores.entrySet()) {
                RankItemVO.ProblemStatus ps = new RankItemVO.ProblemStatus();
                ps.setScore(en.getValue());
                ps.setStatus("Scored");
                item.getProblemStatus().put(en.getKey(), ps);
                total += en.getValue();
                if (en.getValue() > 0) {
                    lastTime = Math.max(lastTime, times.get(en.getKey()));
                }
            }
            item.setTotalScore(total);
            item.setPenaltyMillis(lastTime);
        }

        List<RankItemVO> allList = new ArrayList<>(rankMap.values());

        return assignGroupMedals(allList);
    }

    private List<RankItemVO> calculateGPLTTeamRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, LocalDateTime nowLimit, boolean isAdmin) {
        List<RankItemVO> personalRanks = calculateGPLTPersonalRank(event, records, config, nowLimit, isAdmin);
        if (!isTeamEvent(event)) return personalRanks;
        Map<Long, RankItemVO> teamMap = new HashMap<>();
        List<SignupTeam> teams = signupTeamMapper.selectList(new QueryWrapper<SignupTeam>().eq("event_id", event.getEventId()).eq("status", "approved"));

        List<Long> signupIds = teams.stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
        List<SignupTeamDetail> allDetails = new ArrayList<>();
        if (!signupIds.isEmpty()) {
            allDetails = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>()
                    .in("signup_team_id", signupIds)
                    .orderByAsc("signup_team_id", "member_order", "detail_id"));
        }

        Set<Long> allPersonIds = new HashSet<>();
        allDetails.forEach(d -> allPersonIds.add(d.getUserId()));
        Map<Long, Users> personMap = new HashMap<>();
        if (!allPersonIds.isEmpty()) {
            userMapper.selectBatchIds(allPersonIds).forEach(u -> personMap.put(u.getUserId(), u));
        }

        Map<Long, List<SignupTeamDetail>> signupDetailsMap = allDetails.stream().collect(Collectors.groupingBy(SignupTeamDetail::getSignupTeamId));
        Set<Long> submittedTeamIds = records.stream().map(record -> getParticipantId(event, record))
                .filter(Objects::nonNull).collect(Collectors.toSet());
        for (SignupTeam s : teams) {
            List<String> names = new ArrayList<>();
            List<RankItemVO.MemberInfo> infos = new ArrayList<>();
            List<Long> memberIds = new ArrayList<>();
            List<SignupTeamDetail> ds = signupDetailsMap.getOrDefault(s.getSignupId(), new ArrayList<>());
            for (SignupTeamDetail d : ds) {
                Users u = personMap.get(d.getUserId());
                if (u != null) {
                    memberIds.add(u.getUserId());
                    names.add(u.getRealName());
                    infos.add(new RankItemVO.MemberInfo(u.getRealName(), u.getNumberId()));
                }
            }

            RankItemVO tVo = new RankItemVO();
            tVo.setItemId(s.getSignupId());
            tVo.setHasSubmission(submittedTeamIds.contains(s.getSignupId()));
            tVo.setName(StringUtils.hasText(s.getTeamName()) ? s.getTeamName() : "Unknown");
            tVo.setGroup(s.getType());
            tVo.setAdvisor(s.getAdvisor());
            tVo.setIsStar("star".equals(s.getType()) || (s.getIsRanking() != null && s.getIsRanking() == 0));
            tVo.setMembers(String.join(", ", names));
            tVo.setMemberIds(memberIds);
            if (isAdmin) {
                tVo.setMemberInfos(infos);
            }

            String org = "CWNU";
            Users leader = ds.isEmpty() ? null : personMap.get(ds.get(0).getUserId());
            if (leader != null) {
                if (leader.getAvatarFileId() != null) tVo.setAvatar("/api/file/download/" + leader.getAvatarFileId());
            }
            tVo.setOrganization(org);
            tVo.setTotalScore(0);
            tVo.setProblemStatus(new HashMap<>());
            teamMap.put(s.getSignupId(), tVo);
        }

        Map<Long, Long> userSignupMap = new HashMap<>();
        for (SignupTeamDetail std : allDetails) {
            userSignupMap.put(std.getUserId(), std.getSignupTeamId());
        }
        Map<Long, RankItemVO> importedTeams = externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), false, isAdmin);
        importedTeams.forEach((id, row) -> {
            row.setHasSubmission(submittedTeamIds.contains(id));
            row.getMemberIds().forEach(memberId -> userSignupMap.put(memberId, id));
        });
        teamMap.putAll(importedTeams);

        for (RankItemVO p : personalRanks) {
            Long tid = userSignupMap.get(p.getItemId());
            if (tid != null && teamMap.containsKey(tid)) {
                RankItemVO tVo = teamMap.get(tid);
                if (p.getHasSubmission()) tVo.setHasSubmission(true);
                int current = tVo.getTotalScore() != null ? tVo.getTotalScore() : 0;
                int score = p.getTotalScore() != null ? p.getTotalScore() : 0;
                tVo.setTotalScore(current + score);
                // Display the sum of members' existing best scores without changing team ranking.
                for (Map.Entry<String, RankItemVO.ProblemStatus> entry : p.getProblemStatus().entrySet()) {
                    if (!"Scored".equals(entry.getValue().getStatus())) continue;
                    RankItemVO.ProblemStatus teamProblem = tVo.getProblemStatus().computeIfAbsent(entry.getKey(), key -> {
                        RankItemVO.ProblemStatus cell = new RankItemVO.ProblemStatus();
                        cell.setStatus("Scored");
                        cell.setScore(0);
                        int maximum = config.getProblems().stream().filter(problem -> key.equals(problem.getDisplayId()))
                                .map(problem -> problem.getScore() == null ? 100 : problem.getScore()).findFirst().orElse(100);
                        cell.setMaxScore(maximum * tVo.getMemberIds().size());
                        return cell;
                    });
                    teamProblem.setScore(teamProblem.getScore() + entry.getValue().getScore());
                }
                if (score > 0 && p.getPenaltyMillis() != null) {
                    if (tVo.getPenaltyMillis() == null || p.getPenaltyMillis() > tVo.getPenaltyMillis()) {
                        tVo.setPenaltyMillis(p.getPenaltyMillis());
                    }
                }
            }
        }

        List<RankItemVO> teamList = new ArrayList<>(teamMap.values());

        return assignGroupMedals(teamList);
    }

    private List<RankItemVO> calculateXCPCRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, boolean isAdmin) {
        Map<Long, RankItemVO> rankMap = new HashMap<>();
        prepareParticipantInfo(event, rankMap, isAdmin);
        rankMap.putAll(externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), false, isAdmin));

        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime freezeTime = event.getFreezeTime();
        if (freezeTime == null)
            freezeTime = (event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd()).minusHours(1);
        boolean isUnfrozen = Boolean.TRUE.equals(event.getUnfrozen());
        Map<Long, Map<String, ProblemState>> userStates = new HashMap<>();

        for (SubmitRecord r : records) {
            Long id = getParticipantId(event, r);
            if (id == null || !rankMap.containsKey(id)) continue;
            // Activity is independent of verdict, score, and freeze visibility.
            rankMap.get(id).setHasSubmission(true);

            userStates.putIfAbsent(id, new HashMap<>());
            Map<String, ProblemState> pMap = userStates.get(id);
            pMap.putIfAbsent(r.getProblemId(), new ProblemState());
            ProblemState state = pMap.get(r.getProblemId());

            if (state.solved) continue;

            long currentMinutes = Duration.between(start, r.getSubmitTime()).toMinutes();
            long currentMillis = Duration.between(start, r.getSubmitTime()).toMillis();
            if (currentMinutes < 0) currentMinutes = 0;
            if (currentMillis < 0) currentMillis = 0;
            state.lastSubmitTime = currentMinutes;

            boolean isRecordFrozen = !isUnfrozen && r.getSubmitTime().isAfter(freezeTime);

            if (isRecordFrozen) {
                state.pendingCount++;
            } else {
                if (isAc(r.getResult())) {
                    if (!state.solved) { // 只记录第一次AC的数据
                        state.solved = true;
                        state.solveTime = currentMinutes;
                        state.solveTimeMillis = currentMillis;
                    }
                } else if (!"Compile Error".equals(r.getResult()) && !"CE".equals(r.getResult())) {
                    // CE 不计入罚时和错误次数
                    if (!state.solved) {
                        state.preFreezeErrors++;
                    }
                }
            }
        }

        calculateFirstAcXCPC(userStates);

        // 1. Calculate Stats
        Map<String, Long> pAttempted = new HashMap<>();
        Map<String, Long> pAccepted = new HashMap<>();
        Map<String, Long> pFirst = new HashMap<>();
        Map<String, Long> pLast = new HashMap<>();

        for (Map<String, ProblemState> pMap : userStates.values()) {
            for (Map.Entry<String, ProblemState> entry : pMap.entrySet()) {
                String pid = entry.getKey();
                ProblemState ps = entry.getValue();

                // Attempted = (1 if solved) + preFreezeErrors
                long attempts = (ps.solved ? 1 : 0) + ps.preFreezeErrors;
                if (attempts > 0) {
                    pAttempted.merge(pid, attempts, Long::sum);
                }

                if (ps.solved) {
                    pAccepted.merge(pid, 1L, Long::sum);
                    
                    if (!pFirst.containsKey(pid) || ps.solveTime < pFirst.get(pid)) {
                        pFirst.put(pid, ps.solveTime);
                    }
                    if (!pLast.containsKey(pid) || ps.solveTime > pLast.get(pid)) {
                        pLast.put(pid, ps.solveTime);
                    }
                }
            }
        }
        
        // 2. Attach Stats to "system" item or similar mechanism? 
        // Actually the ExternalBoardController returns "list". 
        // The stats are usually requested via /stats endpoint.
        // But if user says "外榜下方的数据面板有问题", it implies the data is already being displayed but wrong.
        // If it is ContestRankDetail.tsx, it might be fetching /stats.
        // Let's assume we need to fix the logic in getExternalBoardStatistics which likely reuses logic or we need to put it somewhere.
        // Wait, I am editing calculateXCPCRank which returns List<RankItemVO>.
        // Does RankItemVO have a place for global stats? No.
        // The stats are likely calculated in a separate method or the frontend calculates them?
        // If frontend calculates them from the rank list, then my changes to ProblemState (excluding CE) should already propagate if detailed submit data was sent.
        // But RankItemVO only contains "tryCount" (preFreezeErrors + 1 if solved, else preFreezeErrors).
        // If CE is excluded from preFreezeErrors (which I did in previous step), then frontend calculation might be correct IF it sums up tryCounts.
        // BUT the user specifically mentioned "Attempted is sum of ...".
        // Let's look at getExternalBoardStatistics method in this file.

        for (Long uid : rankMap.keySet()) {
            RankItemVO item = rankMap.get(uid);
            Map<String, ProblemState> pMap = userStates.getOrDefault(uid, new HashMap<>());
            for (Map.Entry<String, ProblemState> entry : pMap.entrySet()) {
                String pid = entry.getKey();
                ProblemState ps = entry.getValue();
                RankItemVO.ProblemStatus voPs = new RankItemVO.ProblemStatus();
                if (ps.solved) {
                    voPs.setStatus("AC");
                    voPs.setTime(ps.solveTime);
                    voPs.setTimeMillis(ps.solveTimeMillis);
                    voPs.setTryCount(ps.preFreezeErrors + 1);
                    voPs.setIsFirstAc(ps.isFirstAc);
                    item.setSolved(item.getSolved() + 1);
                    item.setPenalty(item.getPenalty() + ps.solveTime + (long) ps.preFreezeErrors * 20);
                    item.setPenaltyMillis((item.getPenaltyMillis() != null ? item.getPenaltyMillis() : 0L) + ps.solveTimeMillis + (long) ps.preFreezeErrors * 20 * 60 * 1000);
                } else if (ps.pendingCount > 0) {
                    voPs.setStatus("PENDING");
                    voPs.setTryCount(ps.pendingCount);
                    voPs.setScore(ps.preFreezeErrors);
                    voPs.setTime(ps.lastSubmitTime);
                } else if (ps.preFreezeErrors > 0) {
                    voPs.setStatus("WA");
                    voPs.setTryCount(ps.preFreezeErrors);
                    voPs.setTime(ps.lastSubmitTime);
                } else continue;
                item.getProblemStatus().put(pid, voPs);
            }
        }

        List<RankItemVO> list = new ArrayList<>(rankMap.values());
        list.sort((a, b) -> {
            int cmp = Boolean.compare(b.getHasSubmission(), a.getHasSubmission());
            if (cmp != 0) return cmp;
            cmp = b.getSolved().compareTo(a.getSolved());
            if (cmp != 0) return cmp;
            Long aPenalty = a.getPenaltyMillis() != null ? a.getPenaltyMillis() : a.getPenalty() * 60 * 1000;
            Long bPenalty = b.getPenaltyMillis() != null ? b.getPenaltyMillis() : b.getPenalty() * 60 * 1000;
            return aPenalty.compareTo(bPenalty);
        });

        assignXCPCMedals(list, config.getMedalConfig());
        return list;
    }

    private void prepareGPLTParticipants(Event event, Map<Long, RankItemVO> rankMap, boolean isAdmin) {
        List<SignupTeam> teams = signupTeamMapper.selectList(new QueryWrapper<SignupTeam>().eq("event_id", event.getEventId()).eq("status", "approved"));
        if (teams.isEmpty()) return;

        List<Long> signupIds = teams.stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
        List<SignupTeamDetail> details = new ArrayList<>();
        if (!signupIds.isEmpty()) {
            details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>()
                    .in("signup_team_id", signupIds)
                    .orderByAsc("signup_team_id", "member_order", "detail_id"));
        }

        Set<Long> allUserIds = new HashSet<>();
        details.forEach(d -> allUserIds.add(d.getUserId()));

        Map<Long, Users> userMap = new HashMap<>();
        if (!allUserIds.isEmpty()) userMapper.selectBatchIds(allUserIds).forEach(u -> userMap.put(u.getUserId(), u));

        Map<Long, SignupTeam> signupMap = teams.stream().collect(Collectors.toMap(SignupTeam::getSignupId, s -> s));

        BiConsumer<Long, SignupTeam> createVO = (uid, st) -> {
            if (rankMap.containsKey(uid)) return;
                RankItemVO v = new RankItemVO();
                v.setItemId(uid);
                v.setMemberIds(Collections.singletonList(uid));
                Users u = userMap.get(uid);
            String name = "Unknown";
            String org = "CWNU";
            String avatar = null;
            if (u != null) {
                name = u.getRealName();
                if (u.getAvatarFileId() != null) avatar = "/api/file/download/" + u.getAvatarFileId();
                if (isAdmin) {
                    RankItemVO.MemberInfo info = new RankItemVO.MemberInfo();
                    info.setName(u.getRealName());
                    info.setNumberId(u.getNumberId());
                    v.setMemberInfos(Collections.singletonList(info));
                }
            }
            v.setName(name);
            v.setAvatar(avatar);
            v.setOrganization(org);
            v.setGroup(st.getType());
            v.setAdvisor(st.getAdvisor());
            v.setIsStar("star".equals(st.getType()) || (st.getIsRanking() != null && st.getIsRanking() == 0));
            v.setIsGirl(u != null && u.getGender() != null && u.getGender() == 2);
            v.setTotalScore(0);
            v.setPenaltyMillis(0L);
            v.setProblemStatus(new HashMap<>());
            rankMap.put(uid, v);
        };

        for (SignupTeamDetail d : details) {
            SignupTeam st = signupMap.get(d.getSignupTeamId());
            if (st != null) createVO.accept(d.getUserId(), st);
        }
    }

    private void calculateGPLTPersonalStats(BoardVO vo, List<SubmitRecord> records, ExternalBoardConfigDTO config, LocalDateTime nowLimit, List<RankItemVO> rows) {
        Map<String, BoardVO.ProblemInfo> pMap = vo.getProblems().stream().collect(Collectors.toMap(BoardVO.ProblemInfo::getId, p -> p));

        for (BoardVO.ProblemInfo p : vo.getProblems()) {
            p.setSubmitted(0);
            p.setAttempted(0);
            p.setAccepted(0);
            p.setMaxScore(0);
            p.setMinScore(Integer.MAX_VALUE);
            p.setAvgScore(0.0);
        }

        Map<String, List<Integer>> problemScores = new HashMap<>();
        LocalDateTime freezeTime = vo.getFreezeTime() != null ? LocalDateTime.parse(vo.getFreezeTime()) : null;
        boolean isUnfrozen = "ENDED".equals(vo.getStatus()) || Boolean.TRUE.equals(config.getUnfrozen());

        for (SubmitRecord r : records) {
            if (freezeTime != null && !isUnfrozen && r.getSubmitTime().isAfter(freezeTime)) continue;
            BoardVO.ProblemInfo p = pMap.get(r.getProblemId());
            if (p == null) continue;
            p.setSubmitted(p.getSubmitted() + 1);
        }

        if (rows != null) {
            for (RankItemVO row : rows) {
                Map<String, RankItemVO.ProblemStatus> map = row.getProblemStatus();
                if (map == null) continue;
                for (Map.Entry<String, RankItemVO.ProblemStatus> en : map.entrySet()) {
                    String pid = en.getKey();
                    Integer score = en.getValue().getScore();
                    BoardVO.ProblemInfo p = pMap.get(pid);
                    if (p != null) {
                        problemScores.putIfAbsent(pid, new ArrayList<>());
                        problemScores.get(pid).add(score);
                    }
                }
            }
        }

        for (BoardVO.ProblemInfo p : vo.getProblems()) {
            List<Integer> scores = problemScores.getOrDefault(p.getId(), new ArrayList<>());
            p.setAttempted(scores.size());
            if (!scores.isEmpty()) {
                int max = Collections.max(scores);
                int min = Collections.min(scores);
                double avg = scores.stream().mapToInt(Integer::intValue).average().orElse(0.0);
                p.setMaxScore(max);
                p.setMinScore(min);
                p.setAvgScore(Math.round(avg * 100.0) / 100.0);
            } else {
                p.setMinScore(0);
            }
        }
    }

    private void calculateProblemStatsXCPC(Event event, BoardVO vo, List<SubmitRecord> records) {
        Map<String, BoardVO.ProblemInfo> pMap = vo.getProblems().stream().collect(Collectors.toMap(BoardVO.ProblemInfo::getId, p -> p));
        
        // Initialize
        for (BoardVO.ProblemInfo p : vo.getProblems()) {
            p.setAttempted(0); // Total attempts (AC + errors) excluding CE
            p.setAccepted(0);  // AC count
            p.setSubmitted(0); // Total submissions (raw count including CE)
            p.setFirstSolved(-1L); // min time (minutes)
            p.setLastSolved(-1L);  // max time (minutes)
        }

        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();

        // Process records to calculate stats directly
        // "Attempted是只计算已经通过这个题目的人的提交记录，未通过这个题目的人的错误提交记录不算在Attempted里面"
        // "Accepted是通过的提交记录数量" (All AC submissions count)
        // "Submitted" (Total submissions including CE)

        // 1. First pass: Calculate Submitted and Accepted (raw counts)
        for (SubmitRecord r : records) {
            BoardVO.ProblemInfo p = pMap.get(r.getProblemId());
            if (p == null) continue;
            
            p.setSubmitted(p.getSubmitted() + 1); // Total submissions (including CE)
            
            if (isAc(r.getResult())) {
                p.setAccepted(p.getAccepted() + 1); // Total AC submissions
            }
        }

        // 2. Second pass: Calculate Attempted and Solved Times (per user/team logic)
        Map<Long, Map<String, ProblemState>> userStates = new HashMap<>();
        
        for (SubmitRecord r : records) {
            Long id = getParticipantId(event, r);
            if (id == null) continue;

            userStates.putIfAbsent(id, new HashMap<>());
            Map<String, ProblemState> uMap = userStates.get(id);
            uMap.putIfAbsent(r.getProblemId(), new ProblemState());
            ProblemState state = uMap.get(r.getProblemId());

            if (state.solved) continue; // Stop counting for Attempted/Time after first AC

            if (isAc(r.getResult())) {
                 if (!state.solved) {
                     state.solved = true;
                     long minutes = Duration.between(start, r.getSubmitTime()).toMinutes();
                     if (minutes < 0) minutes = 0;
                     state.solveTime = minutes;
                 }
            } else if (!"Compile Error".equals(r.getResult()) && !"CE".equals(r.getResult())) {
                state.preFreezeErrors++;
            }
        }

        // Aggregation for Attempted and Times
        Map<String, Long> minTimeMap = new HashMap<>();
        Map<String, Long> maxTimeMap = new HashMap<>();

        for (Map<String, ProblemState> uMap : userStates.values()) {
            for (Map.Entry<String, ProblemState> en : uMap.entrySet()) {
                String pid = en.getKey();
                ProblemState ps = en.getValue();
                BoardVO.ProblemInfo p = pMap.get(pid);
                if (p == null) continue;

                if (ps.solved) {
                    // Attempted logic: (1 if AC) + errors (excluding CE)
                    // ONLY calculate for those who SOLVED the problem
                    long attempts = 1 + ps.preFreezeErrors;
                    p.setAttempted((int) (p.getAttempted() + attempts));
                    
                    long t = ps.solveTime;
                    
                    // First Solved (min time)
                    if (!minTimeMap.containsKey(pid) || t < minTimeMap.get(pid)) {
                        minTimeMap.put(pid, t);
                        p.setFirstSolved(t);
                    }
                    
                    // Last Solved (max time)
                    if (!maxTimeMap.containsKey(pid) || t > maxTimeMap.get(pid)) {
                        maxTimeMap.put(pid, t);
                        p.setLastSolved(t);
                    }
                }
            }
        }
    }

    private boolean isXcpc(Event event) {
        return !StringUtils.hasText(event.getType()) || "XCPC".equals(event.getType());
    }

    private void constrainBoardRecords(QueryWrapper<SubmitRecord> query, Event event) {
        query.apply("""
                EXISTS (SELECT 1 FROM event_problem ep WHERE ep.board_id = submit_record.board_id AND ep.active = TRUE
                    AND (ep.relation_id = submit_record.problem_relation_id
                        OR (submit_record.problem_relation_id IS NULL AND ep.display_id = submit_record.problem_id)))
                """);
        // Cancelled runs are retractions, not a latest zero-point CE run.
        if ("LANQIAO".equals(event.getType())) query.and(w -> w.isNull("result").or().ne("result", "Cancelled"));
        if (!isXcpc(event)) return;
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        if (start != null) query.ge("submit_time", start);
        if (end != null) query.le("submit_time", end);
    }

    private Long getParticipantId(Event event, SubmitRecord record) {
        if (record.getExternalParticipantId() != null) return -record.getExternalParticipantId();
        return isTeamEvent(event) ? record.getSignupTeamId() : record.getUserId();
    }

    private Long getGPLTPersonalParticipantId(Event event, SubmitRecord record) {
        if (record.getExternalParticipantId() == null) return record.getUserId();
        Long importedId = isTeamEvent(event) ? record.getExternalMemberId() : record.getExternalParticipantId();
        return importedId == null ? null : -importedId;
    }

    private boolean isTeamEvent(Event event) {
        return Integer.valueOf(1).equals(event.getIsTeam());
    }

    private String organizationDisplay(ExternalBoard board) {
        return "university".equals(board.getOrganizationDisplay()) ? "university" : "school";
    }

    /** Resolve all participants together, so logo lookup does not add a query per row. */
    /** Public signup cards follow the formal board, then an open board, then the first configured board. */
    public void enrichSignupOrganizations(Long eventId, Map<EventSignupVO, Long> participants) {
        List<ExternalBoard> boards = externalBoardMapper.selectList(new QueryWrapper<ExternalBoard>()
                .eq("event_id", eventId).orderByAsc("board_id"));
        ExternalBoard selected = boards.stream().filter(board -> "正式赛".equals(board.getName())).findFirst()
                .orElseGet(() -> boards.stream().filter(board -> Boolean.TRUE.equals(board.getExternalOpen())).findFirst()
                        .orElse(boards.isEmpty() ? null : boards.get(0)));
        String display = selected == null ? "school" : selected.getOrganizationDisplay();
        List<EventSignupVO> signups = new ArrayList<>();
        List<RankItemVO> identities = new ArrayList<>();
        participants.forEach((signup, userId) -> {
            if (userId == null) return;
            RankItemVO identity = new RankItemVO();
            identity.setMemberIds(List.of(userId));
            identity.setOrganization(signup.getSchoolName());
            identities.add(identity);
            signups.add(signup);
        });
        enrichOrganizations(identities, display);
        for (int index = 0; index < signups.size(); index++) {
            signups.get(index).setOrganization(identities.get(index).getOrganization());
            signups.get(index).setOrganizationLogo(identities.get(index).getOrganizationLogo());
        }
    }

    private void enrichOrganizations(List<RankItemVO> rows, String display) {
        Set<Long> ids = rows.stream().map(RankItemVO::getMemberIds).filter(Objects::nonNull)
                .filter(members -> !members.isEmpty()).map(members -> members.get(0))
                .filter(id -> id != null && id > 0).collect(Collectors.toSet());
        if (ids.isEmpty()) return;
        List<Users> users = userMapper.selectBatchIds(ids);
        if (users == null || users.isEmpty()) return;
        Map<Long, Users> byUser = users.stream().collect(Collectors.toMap(Users::getUserId, u -> u));
        Set<Long> majorIds = users.stream().map(Users::getMajorId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (majorIds.isEmpty()) return;
        List<Major> majors = majorMapper.selectBatchIds(majorIds);
        if (majors == null || majors.isEmpty()) return;
        Map<Long, Major> byMajor = majors.stream().collect(Collectors.toMap(Major::getMajorId, m -> m));
        Set<Long> schoolIds = majors.stream().map(Major::getSchoolId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (schoolIds.isEmpty()) return;
        List<School> schools = schoolMapper.selectBatchIds(schoolIds);
        if (schools == null || schools.isEmpty()) return;
        Map<Long, School> bySchool = schools.stream().collect(Collectors.toMap(School::getSchoolId, school -> school));
        Set<Long> universityIds = schools.stream().map(School::getUniversityId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, University> byUniversity = new HashMap<>();
        if (!universityIds.isEmpty()) {
            List<University> universities = universityMapper.selectBatchIds(universityIds);
            if (universities != null) universities.forEach(u -> byUniversity.put(u.getUniversityId(), u));
        }
        boolean universityMode = "university".equals(display);
        for (RankItemVO row : rows) {
            if (row.getMemberIds() == null || row.getMemberIds().isEmpty()) continue;
            Users user = byUser.get(row.getMemberIds().get(0));
            Major major = user == null ? null : byMajor.get(user.getMajorId());
            School school = major == null ? null : bySchool.get(major.getSchoolId());
            if (school == null) continue;
            University university = byUniversity.get(school.getUniversityId());
            row.setOrganization(universityMode && university != null ? university.getUniversityName() : school.getSchoolName());
            Long logoId = !universityMode ? school.getLogoFileId() : null;
            if (logoId == null && university != null) logoId = university.getLogoFileId();
            row.setOrganizationLogo(logoId == null ? null : "/api/file/image/" + logoId);
        }
    }

    private boolean isAc(String result) {
        return result != null && (result.equalsIgnoreCase("Accepted") || result.equalsIgnoreCase("AC") || result.equalsIgnoreCase("Correct"));
    }

    private boolean isFrozenTime(LocalDateTime now, LocalDateTime end, LocalDateTime freezeTime) {
        if (freezeTime != null) return now.isAfter(freezeTime) && now.isBefore(end);
        return now.isAfter(end.minusHours(1)) && now.isBefore(end);
    }

    private void calculateFirstAcXCPC(Map<Long, Map<String, ProblemState>> userStates) {
        Map<String, Long> minTimeMillis = new HashMap<>();
        for (Map<String, ProblemState> pMap : userStates.values()) {
            for (Map.Entry<String, ProblemState> en : pMap.entrySet()) {
                if (en.getValue().solved) {
                    String pid = en.getKey();
                    long t = en.getValue().solveTimeMillis;
                    if (!minTimeMillis.containsKey(pid) || t < minTimeMillis.get(pid)) {
                        minTimeMillis.put(pid, t);
                    }
                }
            }
        }
        for (Map<String, ProblemState> pMap : userStates.values()) {
            for (Map.Entry<String, ProblemState> en : pMap.entrySet()) {
                if (en.getValue().solved && Objects.equals(en.getValue().solveTimeMillis, minTimeMillis.get(en.getKey()))) {
                    en.getValue().isFirstAc = true;
                }
            }
        }
    }

    private void prepareParticipantInfo(Event event, Map<Long, RankItemVO> rankMap, boolean isAdmin) {
        prepareParticipantInfo(event, rankMap, isAdmin, null);
    }

    private void prepareParticipantInfo(Event event, Map<Long, RankItemVO> rankMap, boolean isAdmin,
                                        Map<Long, CaptureSeats> captureSeats) {
        boolean isTeam = Integer.valueOf(1).equals(event.getIsTeam());
        if (isTeam) {
            List<SignupTeam> signups = signupTeamMapper.selectList(new QueryWrapper<SignupTeam>().eq("event_id", event.getEventId()).eq("status", "approved"));
            if (signups.isEmpty()) return;

            List<Long> signupIds = signups.stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
            List<SignupTeamDetail> details = new ArrayList<>();
            if (!signupIds.isEmpty())
                details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>()
                        .in("signup_team_id", signupIds)
                        .orderByAsc("signup_team_id", "member_order", "detail_id"));
            Map<Long, List<SignupTeamDetail>> detailsMap = details.stream().collect(Collectors.groupingBy(SignupTeamDetail::getSignupTeamId));

            Set<Long> personIds = new HashSet<>();
            details.forEach(d -> personIds.add(d.getUserId()));

            Map<Long, Users> userMap = new HashMap<>();
            if (!personIds.isEmpty())
                userMapper.selectBatchIds(personIds).forEach(u -> userMap.put(u.getUserId(), u));

            for (SignupTeam s : signups) {
                RankItemVO v = new RankItemVO();
                v.setItemId(s.getSignupId());
                String name = StringUtils.hasText(s.getTeamName()) ? s.getTeamName() : "Unknown Team";
                String org = "CWNU";
                String avatar = null;

                List<String> mNames = new ArrayList<>();
                List<RankItemVO.MemberInfo> memberInfos = new ArrayList<>();
                List<SignupTeamDetail> ds = detailsMap.getOrDefault(s.getSignupId(), new ArrayList<>());

                if (captureSeats != null) {
                    var assigned = new LinkedHashSet<String>();
                    String primary = StringUtils.hasText(s.getSeatNumber()) ? s.getSeatNumber().strip() : null;
                    if (primary != null) assigned.add(primary);
                    for (SignupTeamDetail detail : ds) {
                        if (StringUtils.hasText(detail.getSeatNumber())) assigned.add(detail.getSeatNumber().strip());
                    }
                    captureSeats.put(s.getSignupId(), new CaptureSeats(primary, List.copyOf(assigned)));
                }

                for (int i = 0; i < ds.size(); i++) {
                    SignupTeamDetail d = ds.get(i);
                    Users u = userMap.get(d.getUserId());
                    if (u == null) continue;
                    if (v.getMemberIds() == null) v.setMemberIds(new ArrayList<>());
                    v.getMemberIds().add(u.getUserId());
                    mNames.add(u.getRealName());
                    if (isAdmin) {
                        memberInfos.add(new RankItemVO.MemberInfo(u.getRealName(), u.getNumberId()));
                    }
                    if (i == 0) {
                        if (u.getAvatarFileId() != null) avatar = "/api/file/download/" + u.getAvatarFileId();
                    }
                }

                v.setMembers(String.join(", ", mNames));
                if (isAdmin) v.setMemberInfos(memberInfos);

                v.setName(name);
                v.setGroup(s.getType());
                v.setAdvisor(s.getAdvisor());
                v.setIsStar("star".equalsIgnoreCase(s.getType()) || (s.getIsRanking() != null && s.getIsRanking() == 0));
                v.setIsGirl("girl".equalsIgnoreCase(s.getType()));
                v.setOrganization(org);
                v.setAvatar(avatar);
                v.setSolved(0);
                v.setPenalty(0L);
                v.setPenaltyMillis(0L);
                v.setTotalScore(0);
                v.setProblemStatus(new HashMap<>());
                rankMap.put(s.getSignupId(), v);
            }
        } else {
            List<SignupPersonal> signups = signupPersonalMapper.selectList(new QueryWrapper<SignupPersonal>().eq("event_id", event.getEventId()).eq("status", "approved"));
            Set<Long> userIds = signups.stream().map(SignupPersonal::getUserId).collect(Collectors.toSet());
            Map<Long, Users> userInfo = new HashMap<>();
            if (!userIds.isEmpty()) userMapper.selectBatchIds(userIds).forEach(u -> userInfo.put(u.getUserId(), u));
            for (SignupPersonal s : signups) {
                if (captureSeats != null && StringUtils.hasText(s.getSeatNumber())) {
                    String seat = s.getSeatNumber().strip();
                    captureSeats.put(s.getUserId(), new CaptureSeats(seat, List.of(seat)));
                }
                RankItemVO v = new RankItemVO();
                v.setItemId(s.getUserId());
                v.setMemberIds(Collections.singletonList(s.getUserId()));
                Users user = userInfo.get(s.getUserId());
                String name = "Unknown";
                String org = "CWNU";
                String avatar = null;
                if (user != null) {
                    name = user.getRealName();
                    if (user.getAvatarFileId() != null) avatar = "/api/file/download/" + user.getAvatarFileId();
                    if (isAdmin) {
                        RankItemVO.MemberInfo info = new RankItemVO.MemberInfo();
                        info.setName(user.getRealName());
                        info.setNumberId(user.getNumberId());
                        v.setMemberInfos(Collections.singletonList(info));
                    }
                    v.setIsGirl(user.getGender() != null && user.getGender() == 2);
                }
                v.setIsStar("star".equalsIgnoreCase(s.getType()) || (s.getIsRanking() != null && s.getIsRanking() == 0));
                v.setGroup(s.getType());
                v.setAdvisor(s.getAdvisor());
                v.setName(name);
                v.setOrganization(org);
                v.setAvatar(avatar);
                v.setSolved(0);
                v.setPenalty(0L);
                v.setPenaltyMillis(0L);
                v.setTotalScore(0);
                v.setProblemStatus(new HashMap<>());
                rankMap.put(s.getUserId(), v);
            }
        }
    }

    private void assignXCPCMedals(List<RankItemVO> list, ExternalBoardConfigDTO.MedalConfig medals) {
        assignRanks(list, true);

        if (medals == null) return;
        int gold = medals.getGold() != null ? medals.getGold() : 0;
        int silver = medals.getSilver() != null ? medals.getSilver() : 0;
        int bronze = medals.getBronze() != null ? medals.getBronze() : 0;

        for (RankItemVO item : list) {
            if (Boolean.TRUE.equals(item.getIsStar())) continue;

            if (gold > 0) {
                item.setMedal("Gold");
                gold--;
            } else if (silver > 0) {
                item.setMedal("Silver");
                silver--;
            } else if (bronze > 0) {
                item.setMedal("Bronze");
                bronze--;
            }
        }
    }

    private List<RankItemVO> assignGroupMedals(List<RankItemVO> allList) {
        Map<String, List<RankItemVO>> groups = allList.stream().collect(Collectors.groupingBy(item -> item.getGroup() != null ? item.getGroup() : "Default"));

        List<RankItemVO> result = new ArrayList<>();

        for (Map.Entry<String, List<RankItemVO>> entry : groups.entrySet()) {
            List<RankItemVO> groupList = entry.getValue();
            groupList.sort((a, b) -> {
                int cmp = Boolean.compare(b.getHasSubmission(), a.getHasSubmission());
                if (cmp != 0) return cmp;
                cmp = b.getTotalScore().compareTo(a.getTotalScore());
                if (cmp != 0) return cmp;
                Long aPenalty = a.getPenaltyMillis() != null ? a.getPenaltyMillis() : 0L;
                Long bPenalty = b.getPenaltyMillis() != null ? b.getPenaltyMillis() : 0L;
                return aPenalty.compareTo(bPenalty);
            });

            assignRanks(groupList, false);

            long officialCount = groupList.stream().filter(i -> !Boolean.TRUE.equals(i.getIsStar())).count();
            int goldCount = (int) Math.round(officialCount * 0.1);
            if (goldCount == 0 && officialCount > 0) goldCount = 1;
            
            int silverCount = goldCount * 2;
            int bronzeCount = goldCount * 3;

            int remainingGold = goldCount;
            int remainingSilver = silverCount;
            int remainingBronze = bronzeCount;

            for (RankItemVO item : groupList) {
                if (Boolean.TRUE.equals(item.getIsStar())) continue;

                if (remainingGold > 0) {
                    item.setMedal("Gold");
                    remainingGold--;
                } else if (remainingSilver > 0) {
                    item.setMedal("Silver");
                    remainingSilver--;
                } else if (remainingBronze > 0) {
                    item.setMedal("Bronze");
                    remainingBronze--;
                }
            }
            result.addAll(groupList);
        }

        result.sort((a, b) -> {
            int cmp = Boolean.compare(b.getHasSubmission(), a.getHasSubmission());
            if (cmp != 0) return cmp;
            cmp = b.getTotalScore().compareTo(a.getTotalScore());
            if (cmp != 0) return cmp;
            Long aPenalty = a.getPenaltyMillis() != null ? a.getPenaltyMillis() : 0L;
            Long bPenalty = b.getPenaltyMillis() != null ? b.getPenaltyMillis() : 0L;
            return aPenalty.compareTo(bPenalty);
        });
        return result;
    }

    private void assignRanks(List<RankItemVO> list, boolean isXCPC) {
        int currentRank = 1;
        RankItemVO prevOfficial = null;

        for (RankItemVO item : list) {
            if (Boolean.TRUE.equals(item.getIsStar())) {
                item.setRank(-1);
                continue;
            }

            if (prevOfficial != null && ExternalBoardAwardStandings.sameStanding(item, prevOfficial, isXCPC)) {
                item.setRank(prevOfficial.getRank());
            } else {
                item.setRank(currentRank);
            }

            prevOfficial = item;
            currentRank++;
        }
    }

    // ========== 以下为新增的批量处理代码 ========== //

    private record ProblemUpdate(String displayId, String title, String sourceId, Integer score, Integer timeLimit,
                                 Integer memoryLimit, boolean colorProvided, String sourceColor) {}

    @Transactional
    public int processExternalProblemsBatch(Long boardId, List<Map<String, Object>> problems, boolean fullSnapshot) {
        lockBoard(boardId);
        var board = requireBoard(boardId);
        var incoming = problems.stream().map(item -> {
            if (item == null) throw new IllegalArgumentException("题目列表中存在空项");
            return new ProblemUpdate(problemDisplayId(item.get("display_id")), problemTitle(item.get("title")),
                    sourceProblemId(item.get("source_problem_id")), readProblemInt(item.get("score"), null),
                    readProblemInt(item.get("time_limit"), null), readProblemInt(item.get("memory_limit"), null),
                    item.containsKey("color"), sourceProblemColor(item.get("color")));
        }).toList();
        synchronizeProblems(boardId, board.getEventId(), incoming, fullSnapshot);
        return incoming.size();
    }

    private void synchronizeProblems(Long boardId, Long eventId, List<ProblemUpdate> incoming, boolean fullSnapshot) {
        Set<String> displayIds = new HashSet<>();
        Set<String> sourceIds = new HashSet<>();
        for (ProblemUpdate item : incoming) {
            if (!displayIds.add(item.displayId())) throw new IllegalArgumentException("题号重复：" + item.displayId());
            if (item.sourceId() != null && !sourceIds.add(item.sourceId())) throw new IllegalArgumentException("来源题目 ID 重复：" + item.sourceId());
        }

        List<EventProblem> stored = eventProblemMapper.selectList(new QueryWrapper<EventProblem>().eq("board_id", boardId));
        List<EventProblem> active = stored.stream().filter(p -> Boolean.TRUE.equals(p.getActive())).toList();
        Map<String, EventProblem> bySource = new HashMap<>();
        for (EventProblem problem : stored)
            if (problem.getSourceProblemId() != null) bySource.put(problem.getSourceProblemId(), problem);

        Map<ProblemUpdate, EventProblem> matches = new HashMap<>();
        Set<Long> matched = new HashSet<>();
        for (ProblemUpdate item : incoming) {
            EventProblem problem = item.sourceId() == null ? null : bySource.get(item.sourceId());
            if (problem != null) {
                matches.put(item, problem);
                matched.add(problem.getRelationId());
            }
        }
        if (fullSnapshot) {
            var titleCounts = incoming.stream().collect(Collectors.groupingBy(ProblemUpdate::title, Collectors.counting()));
            for (ProblemUpdate item : incoming) {
                if (!matches.containsKey(item) && titleCounts.get(item.title()) == 1)
                    matchLegacyProblem(active, matches, matched, item, p -> item.title().equals(p.getProblem()));
            }
        }
        for (ProblemUpdate item : incoming) {
            if (!matches.containsKey(item))
                matchLegacyProblem(active, matches, matched, item, p -> item.displayId().equals(p.getDisplayId()));
        }

        if (!fullSnapshot && active.stream().anyMatch(p -> displayIds.contains(p.getDisplayId()) && !matched.contains(p.getRelationId())))
            throw new IllegalArgumentException("题号已被其他题目使用，请推送完整题目列表");

        if (fullSnapshot) {
            for (EventProblem problem : active) {
                if (matched.contains(problem.getRelationId())) continue;
                // Bind old imports before this number can be reused by another problem.
                updateSubmissionProblem(boardId, problem, problem.getDisplayId(), problem.getProblem());
                eventProblemMapper.update(null, new UpdateWrapper<EventProblem>().eq("relation_id", problem.getRelationId()).set("active", false));
            }
        }
        for (ProblemUpdate item : incoming) {
            EventProblem problem = matches.get(item);
            if (problem == null) {
                problem = new EventProblem();
                problem.setBoardId(boardId);
                problem.setEventId(eventId);
                problem.setScore(DEFAULT_PROBLEM_SCORE);
            } else {
                boolean changed = !Objects.equals(problem.getDisplayId(), item.displayId()) || !Objects.equals(problem.getProblem(), item.title());
                if (changed) updateSubmissionProblem(boardId, problem, item.displayId(), item.title());
                if (!changed && Boolean.TRUE.equals(problem.getActive())
                        && (item.sourceId() == null || Objects.equals(problem.getSourceProblemId(), item.sourceId()))
                        && (!item.colorProvided() || Objects.equals(problem.getSourceColor(), item.sourceColor()))
                        && (item.score() == null || Objects.equals(problem.getScore(), item.score()))
                        && (item.timeLimit() == null || Objects.equals(problem.getTimeLimit(), item.timeLimit()))
                        && (item.memoryLimit() == null || Objects.equals(problem.getMemoryLimit(), item.memoryLimit()))) continue;
            }
            problem.setDisplayId(item.displayId());
            problem.setProblem(item.title());
            problem.setActive(true);
            if (item.sourceId() != null) problem.setSourceProblemId(item.sourceId());
            if (item.colorProvided()) problem.setSourceColor(item.sourceColor());
            if (item.score() != null) problem.setScore(item.score());
            if (item.timeLimit() != null) problem.setTimeLimit(item.timeLimit());
            if (item.memoryLimit() != null) problem.setMemoryLimit(item.memoryLimit());
            if (problem.getRelationId() == null) eventProblemMapper.insert(problem);
            else eventProblemMapper.updateById(problem);
        }
    }

    private void matchLegacyProblem(List<EventProblem> active, Map<ProblemUpdate, EventProblem> matches, Set<Long> matched,
                                    ProblemUpdate item, java.util.function.Predicate<EventProblem> same) {
        var candidates = active.stream().filter(p -> !matched.contains(p.getRelationId()) && same.test(p)
                && (item.sourceId() == null || p.getSourceProblemId() == null)).limit(2).toList();
        if (candidates.size() == 1) {
            var problem = candidates.getFirst();
            matches.put(item, problem);
            matched.add(problem.getRelationId());
        }
    }

    private void updateSubmissionProblem(Long boardId, EventProblem problem, String displayId, String title) {
        var query = new UpdateWrapper<SubmitRecord>().eq("board_id", boardId)
                .and(w -> {
                    w.eq("problem_relation_id", problem.getRelationId());
                    if (Boolean.TRUE.equals(problem.getActive()))
                        w.or(legacy -> legacy.isNull("problem_relation_id").eq("problem_id", problem.getDisplayId()));
                })
                .set("problem_relation_id", problem.getRelationId()).set("problem_id", displayId).set("problem_name", title);
        submitRecordMapper.update(null, query);
    }

    private static String problemDisplayId(Object raw) {
        String id = raw instanceof String text ? text.trim() : raw instanceof Number ? raw.toString() : "";
        if (id.isEmpty() || id.length() > 10) throw new IllegalArgumentException("题号须为 1–10 个字符");
        return id;
    }

    private static String problemTitle(Object raw) {
        if (!(raw instanceof String title) || title.isBlank() || title.length() > 200)
            throw new IllegalArgumentException("题目名称须为 1–200 个字符");
        return title;
    }

    private static String sourceProblemId(Object raw) {
        if (raw == null) return null;
        String id = raw instanceof String text ? text.trim() : raw instanceof Number ? raw.toString() : "";
        if (id.isEmpty() || id.length() > 200) throw new IllegalArgumentException("来源题目 ID 无效");
        return id;
    }

    private static String sourceProblemColor(Object raw) {
        if (raw == null || raw instanceof String text && text.isBlank()) return null;
        if (!(raw instanceof String text) || !EventProblem.BALLOON_COLOR.matcher(text.trim()).matches())
            throw new IllegalArgumentException("题目颜色须为 #RRGGBB");
        return text.trim().toUpperCase(Locale.ROOT);
    }

    private static Integer readProblemInt(Object raw, Integer fallback) {
        if (raw != null) {
            try { return new BigDecimal(raw.toString()).intValueExact(); }
            catch (NumberFormatException | ArithmeticException ignored) {}
        }
        return fallback;
    }

    private static BigDecimal readSubmissionScore(Object value) {
        if (value == null) return null;
        try {
            BigDecimal score = new BigDecimal(value.toString().strip());
            return score.precision() <= 32 && Math.abs((long) score.scale()) <= 16 ? score : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Transactional
    public int processExternalSubmissionsBatch(Long boardId, List<Map<String, Object>> submissions) {
        lockBoard(boardId);
        Event event = boardEvent(boardId);
        Long eventId = event.getEventId();

        // 1. 缓存该赛事所有的题目信息，避免循环查库
        List<EventProblem> problems = eventProblemMapper.selectList(new QueryWrapper<EventProblem>().eq("board_id", boardId));
        Map<Long, EventProblem> problemsByRelation = new HashMap<>();
        Map<String, EventProblem> problemsBySource = new HashMap<>();
        Map<String, EventProblem> problemsByLabel = new HashMap<>();
        Map<String, EventProblem> problemsByTitle = new HashMap<>();
        Set<String> repeatedTitles = new HashSet<>();
        for (EventProblem ep : problems) {
            problemsByRelation.put(ep.getRelationId(), ep);
            if (ep.getSourceProblemId() != null) problemsBySource.put(ep.getSourceProblemId(), ep);
            if (Boolean.TRUE.equals(ep.getActive())) {
                problemsByLabel.put(ep.getDisplayId(), ep);
                if (problemsByTitle.put(ep.getProblem(), ep) != null) repeatedTitles.add(ep.getProblem());
            }
        }
        repeatedTitles.forEach(problemsByTitle::remove);

        // 2. 只读取当前补传批次的身份和时间，避免反复载入历史代码。
        Map<String, SubmitRecord> existingRecords = new HashMap<>();
        List<String> incomingIds = submissions.stream().map(p -> p.get("rid"))
                .filter(String.class::isInstance).map(String.class::cast).filter(StringUtils::hasText)
                .distinct().collect(Collectors.toList());
        for (int offset = 0; offset < incomingIds.size(); offset += 256) {
            List<String> ids = incomingIds.subList(offset, Math.min(incomingIds.size(), offset + 256));
            List<SubmitRecord> matches = submitRecordMapper.selectList(new QueryWrapper<SubmitRecord>()
                    .eq("board_id", boardId).in("rid", ids)
                    .select("submit_record_id", "rid", "user_id", "signup_team_id",
                            "external_participant_id", "external_member_id", "problem_relation_id", "submit_time"));
            for (SubmitRecord r : matches) {
                if (StringUtils.hasText(r.getRid())) existingRecords.put(r.getRid(), r);
            }
        }

        // 3. 缓存参赛人员的账号映射关系
        Map<String, Long> accountUserIdMap = new HashMap<>();
        Map<String, Long> accountSignupTeamIdMap = new HashMap<>();

        if (Integer.valueOf(1).equals(event.getIsTeam())) {
            List<SignupTeam> signupTeams = signupTeamMapper.selectList(new QueryWrapper<SignupTeam>()
                    .eq("event_id", eventId).eq("status", "approved"));
            for (SignupTeam st : signupTeams) {
                if (StringUtils.hasText(st.getContestAccount())) {
                    accountSignupTeamIdMap.put(st.getContestAccount().strip(), st.getSignupId());
                }
            }
            List<Long> signupTeamIds = signupTeams.stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
            if (!signupTeamIds.isEmpty()) {
                List<SignupTeamDetail> details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>()
                        .in("signup_team_id", signupTeamIds));
                for (SignupTeamDetail d : details) {
                    if (StringUtils.hasText(d.getContestAccount())) {
                        accountUserIdMap.put(d.getContestAccount().strip(), d.getUserId());
                        accountSignupTeamIdMap.put(d.getContestAccount().strip(), d.getSignupTeamId());
                    }
                }
            }
        } else {
            List<SignupPersonal> personals = signupPersonalMapper.selectList(new QueryWrapper<SignupPersonal>()
                    .eq("event_id", eventId).eq("status", "approved"));
            for (SignupPersonal p : personals) {
                if (StringUtils.hasText(p.getContestAccount())) {
                    accountUserIdMap.put(p.getContestAccount().strip(), p.getUserId());
                }
            }
        }

        Map<String, ExternalBoardRosterService.AccountMatch> importedAccounts = externalBoardRosterService.accounts(boardId);

        DateTimeFormatter formatter = new java.time.format.DateTimeFormatterBuilder()
                .appendPattern("yyyy-MM-dd HH:mm:ss")
                .optionalStart()
                .appendFraction(java.time.temporal.ChronoField.MILLI_OF_SECOND, 1, 3, true)
                .optionalEnd()
                .toFormatter();
        int savedCount = 0;

        // 4. 遍历处理所有提交记录并在内存中匹配
        for (Map<String, Object> payload : submissions) {
            String contestAccount = (String) payload.get("username");
            String problem = (String) payload.get("problem");
            String status = (String) payload.get("status");
            String rid = (String) payload.get("rid");

            SubmitRecord record = null;
            boolean isUpdate = false;
            
            if (StringUtils.hasText(rid) && existingRecords.containsKey(rid)) {
                record = existingRecords.get(rid);
                isUpdate = true;
            } else {
                record = new SubmitRecord();
                record.setRid(rid);
            }

            String cleanAccount = contestAccount != null ? contestAccount.strip() : "";
            Long userId = accountUserIdMap.get(cleanAccount);
            Long signupTeamId = accountSignupTeamIdMap.get(cleanAccount);
            Long importedId = record.getExternalParticipantId();
            if (importedId != null) {
                userId = null;
                signupTeamId = null;
            } else if (isUpdate) {
                if (userId == null) userId = record.getUserId();
                if (signupTeamId == null) signupTeamId = record.getSignupTeamId();
            }
            if (importedId == null && userId == null && signupTeamId == null) {
                ExternalBoardRosterService.AccountMatch imported = importedAccounts.get(cleanAccount);
                if (imported != null) {
                    importedId = imported.participantId();
                    record.setExternalParticipantId(importedId);
                    record.setExternalMemberId(imported.memberId());
                }
            }
            if (importedId == null && (isTeamEvent(event) ? signupTeamId == null : userId == null)) continue;

            String sourceId = sourceProblemId(payload.get("source_problem_id"));
            EventProblem ep;
            if (record.getProblemRelationId() != null) {
                ep = problemsByRelation.get(record.getProblemRelationId());
                if (ep == null || (sourceId != null && !sourceId.equals(ep.getSourceProblemId()))) continue;
            } else {
                ep = sourceId != null ? problemsBySource.get(sourceId) : problemsByLabel.getOrDefault(problem, problemsByTitle.get(problem));
                if (ep == null || !Boolean.TRUE.equals(ep.getActive())) continue;
            }

            BigDecimal score = readSubmissionScore(payload.get("score"));
            BigDecimal rawScore = readSubmissionScore(payload.get("raw_score"));
            BigDecimal rawMaximum = readSubmissionScore(payload.get("raw_max_score"));
            boolean hasRawScore = rawScore != null && rawMaximum != null && rawMaximum.signum() > 0;

            String code = (String) payload.get("code");
            String lang = (String) payload.get("language");
            // New rows need non-null source columns. For rejudges, null leaves the stored source intact.
            if (!isUpdate) {
                code = Objects.requireNonNullElse(code, "");
                lang = Objects.requireNonNullElse(lang, "");
            }

            Integer timeUsage = parseTimeOrMemory(String.valueOf(payload.get("runtime")));
            Integer memoryUsage = parseTimeOrMemory(String.valueOf(payload.get("memory")));

            LocalDateTime submitTime = record.getSubmitTime();
            String submitTimeStr = (String) payload.get("submit_time");
            if (submitTimeStr != null && !submitTimeStr.trim().isEmpty()) {
                try {
                    submitTime = LocalDateTime.parse(submitTimeStr.trim(), formatter);
                } catch (Exception ignored) {}
            }
            if (submitTime == null) submitTime = LocalDateTime.now();

            record.setEventId(eventId);
            record.setBoardId(boardId);
            record.setUserId(userId);
            record.setSignupTeamId(signupTeamId);
            record.setProblemRelationId(ep.getRelationId());
            record.setProblemId(ep.getDisplayId());
            record.setProblemName(ep.getProblem());
            record.setResult(status);
            record.setScore(Objects.requireNonNullElse(score, BigDecimal.ZERO));
            record.setRawScore(hasRawScore ? rawScore : null);
            record.setRawMaxScore(hasRawScore ? rawMaximum : null);
            record.setCodeContent(code);
            record.setLanguage(lang);
            record.setSubmitTime(submitTime);
            record.setTimeUsage(timeUsage);
            record.setMemoryUsage(memoryUsage);
            record.setCodeLength(code != null ? code.length() : null);

            if (isUpdate) {
                submitRecordMapper.updateById(record);
            } else {
                try {
                    submitRecordMapper.insert(record);
                } catch (DuplicateKeyException e) {
                    SubmitRecord existing = submitRecordMapper.selectOne(
                        new QueryWrapper<SubmitRecord>()
                            .eq("board_id", boardId)
                            .eq("rid", rid));
                    if (existing != null) {
                        record.setSubmitRecordId(existing.getSubmitRecordId());
                        submitRecordMapper.updateById(record);
                    }
                }
                if (StringUtils.hasText(rid)) existingRecords.put(rid, record);
            }
            
            savedCount++;
        }

        return savedCount;
    }

    // 辅助正则提取数字方法（原类中的parseInt，改个名字避免冲突）
    private Integer parseTimeOrMemory(String str) {
        if (str == null || str.isEmpty()) return 0;
        try {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^(\\d+)").matcher(str.trim());
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static class ProblemState {
        boolean solved = false;
        int preFreezeErrors = 0;
        int pendingCount = 0;
        long solveTime = 0; // minutes
        long solveTimeMillis = 0; // milliseconds, for First AC check
        long lastSubmitTime = 0;
        boolean isFirstAc = false;
    }
}
