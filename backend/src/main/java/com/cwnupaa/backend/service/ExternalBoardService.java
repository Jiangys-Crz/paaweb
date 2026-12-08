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
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class ExternalBoardService {
    static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> LANQIAO_ZERO_VERDICTS = Set.of("CE", "COMPILE ERROR", "COMPILATION ERROR", "WAITING", "QUEUEING", "JUDGING", "COMPILING", "PENDING");
    private static final int DEFAULT_PROBLEM_SCORE = 100;
    private static final BigDecimal PERCENT_MAXIMUM = BigDecimal.valueOf(100);
    private static final Comparator<RankItemVO> SCORED_STANDING_ORDER = Comparator
            .comparing((RankItemVO row) -> !row.getHasSubmission())
            .thenComparing(RankItemVO::getTotalScore, Comparator.reverseOrder())
            .thenComparingLong(row -> Objects.requireNonNullElse(row.getPenaltyMillis(), 0L));

    private final ConcurrentMap<LiveBoardKey, CompletableFuture<BoardVO>> liveBoards = new ConcurrentHashMap<>();
    private final ConcurrentMap<LiveBoardKey, CompletableFuture<BoardStatsVO>> liveStatistics = new ConcurrentHashMap<>();

    private record LiveBoardKey(Long boardId, Long eventId, String title, String type, Integer team, int scorePrecision,
                                LocalDateTime start, LocalDateTime end, LocalDateTime freeze, boolean unfrozen,
                                boolean beforeStart, boolean afterEnd, boolean frozen, boolean personal) {}

    private final ObjectMapper jsonMapper = new ObjectMapper();
    @Autowired
    private EventMapper eventMapper;
    @Autowired
    private ExternalBoardMapper externalBoardMapper;
    @Autowired
    private TermMapper termMapper;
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
    @Autowired private BoardAdmissionTicketService boardTickets;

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
        if (board.getEventId() == null) return board.toStandaloneEvent();
        Event event = new Event();
        BeanUtils.copyProperties(requireRegistrationEvent(board.getEventId()), event);
        event.setExternalBoardScorePrecision(board.getScorePrecision());
        event.setExternalOpen(board.getExternalOpen());
        event.setUnfrozen(board.getUnfrozen());
        event.setActualStartTime(board.getActualStartTime());
        event.setActualEndTime(board.getActualEndTime());
        event.setFreezeTime(board.getFreezeTime());
        event.setMedalConfig(board.getMedalConfig());
        return event;
    }

    private Event requireRegistrationEvent(Long eventId) {
        Event event = eventMapper.selectById(eventId);
        if (event == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "赛事不存在");
        return event;
    }

    private String validateBoardName(String name) {
        if (!StringUtils.hasText(name) || name.trim().length() > 200) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "外榜场次须为 1-200 个字符");
        }
        return name.trim();
    }

    private String normalizePracticeUrl(String value) {
        String url = value.strip();
        if (url.isEmpty()) return null;
        if (url.length() <= 2048) {
            try {
                URI uri = URI.create(url);
                if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getUserInfo() == null && uri.getPort() <= 65535) {
                    return url;
                }
            } catch (IllegalArgumentException ignored) {
                // Malformed URLs use the same validation response as unsupported schemes.
            }
        }
        throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "补题链接须为有效的 HTTP 或 HTTPS 地址，不含账号密码且不超过 2048 个字符");
    }

    @Transactional
    public ExternalBoardConfigDTO createBoard(Long eventId, String name, LocalDateTime start, LocalDateTime end,
                                              LocalDateTime freezeTime) {
        String season = start == null ? null : ExternalBoardSeason.forDate(start.toLocalDate(), termMapper.selectList(null));
        return createBoard(eventId, name, null, null, null, season, start, end, freezeTime);
    }

    @Transactional
    public ExternalBoardConfigDTO createBoard(Long eventId, String name, String type, Integer isTeam, String practiceUrl,
                                              String season, LocalDateTime start, LocalDateTime end, LocalDateTime freezeTime) {
        Event registration = eventId == null ? null : requireRegistrationEvent(eventId);
        if (registration == null) {
            if (type == null || !Set.of("XCPC", "GPLT", "LANQIAO").contains(type)) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请选择外榜赛制");
            }
            if (isTeam == null || isTeam != 0 && isTeam != 1) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请选择个人或团队参赛");
            }
        }
        String boardType = registration == null ? type : registration.getType();
        String boardName = validateBoardName(name);
        boolean xcpc = "XCPC".equals(boardType);
        if (start == null || end == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请设置实际开始时间和实际结束时间");
        }
        if (xcpc && freezeTime == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "XCPC 外榜必须设置封榜时间");
        }
        LocalDateTime freeze = xcpc ? freezeTime : null;
        validateBoardTimes(start, end, freeze);

        ExternalBoard board = new ExternalBoard();
        board.setEventId(eventId);
        board.setName(boardName);
        board.setSeason(ExternalBoardSeason.require(season));
        if (registration == null) {
            board.setType(type);
            board.setIsTeam(isTeam);
        }
        if (practiceUrl != null) board.setPracticeUrl(normalizePracticeUrl(practiceUrl));
        board.setActualStartTime(start);
        board.setActualEndTime(end);
        board.setFreezeTime(freeze);
        board.setExternalOpen(false);
        board.setUnfrozen("GPLT".equals(boardType) || "LANQIAO".equals(boardType));
        board.setMedalConfig("{}");
        externalBoardMapper.insert(board);
        return getConfig(board.getBoardId());
    }

    private void validateBoardTimes(LocalDateTime start, LocalDateTime end, LocalDateTime freeze) {
        if (start == null || end == null || !start.isBefore(end)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
        if (freeze != null && (freeze.isBefore(start) || freeze.isAfter(end))) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "封榜时间须在比赛时间内");
        }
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
        List<ExternalBoardSummaryVO> boards = queryBoardSummaries(eventId, publicOnly, boardId).stream()
                .filter(board -> matchesBoardKeyword(board, keyword)).toList();
        addSignupCounts(boards);
        return boards;
    }

    public record BoardListPage(List<ExternalBoardSummaryVO> boards, List<String> seasons, String season,
                                String resolvedSeason, int page, int pageSize, int total) {}

    public BoardListPage listPublicBoards(String season, String keyword, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "分页参数无效，每页最多100条");
        }
        String selected = StringUtils.hasText(season) ? season.strip() : "latest";
        if (!"latest".equals(selected) && !"all".equals(selected)) ExternalBoardSeason.require(selected);

        List<ExternalBoardSummaryVO> publicBoards = queryBoardSummaries(null, true, null);
        List<String> seasons = publicBoards.stream().map(ExternalBoardSummaryVO::getSeason).filter(Objects::nonNull)
                .distinct().sorted(Comparator.reverseOrder()).toList();
        String resolved = switch (selected) {
            case "latest" -> seasons.isEmpty() ? null : seasons.getFirst();
            case "all" -> null;
            default -> selected;
        };
        List<ExternalBoardSummaryVO> filtered = publicBoards.stream()
                .filter(board -> resolved == null || resolved.equals(board.getSeason()))
                .filter(board -> matchesBoardKeyword(board, keyword)).toList();

        long offset = (long) (page - 1) * pageSize;
        List<ExternalBoardSummaryVO> pageBoards = offset >= filtered.size()
                ? List.of() : filtered.subList((int) offset, (int) Math.min(offset + pageSize, filtered.size()));
        addSignupCounts(pageBoards);
        return new BoardListPage(pageBoards, seasons, selected, resolved, page, pageSize, filtered.size());
    }

    public record BoardSeasons(List<String> seasons, String currentSeason) {}

    public BoardSeasons listAdminSeasons() {
        List<Term> terms = termMapper.selectList(null);
        String current = ExternalBoardSeason.forDate(LocalDate.now(CONTEST_ZONE), terms);
        Set<String> seasons = new TreeSet<>(Comparator.reverseOrder());
        seasons.add(current);
        terms.stream().map(term -> ExternalBoardSeason.fromTermName(term.getTermName())).filter(Objects::nonNull)
                .forEach(seasons::add);
        externalBoardMapper.selectList(new QueryWrapper<ExternalBoard>().select("season")).stream()
                .map(ExternalBoard::getSeason).filter(Objects::nonNull).forEach(seasons::add);
        return new BoardSeasons(List.copyOf(seasons), current);
    }

    private boolean matchesBoardKeyword(ExternalBoardSummaryVO board, String keyword) {
        if (!StringUtils.hasText(keyword)) return true;
        String value = keyword.strip().toLowerCase(Locale.ROOT);
        String boardName = board.getName().strip();
        if (boardName.toLowerCase(Locale.ROOT).contains(value)) return true;
        String eventName = board.getEventName();
        if (!StringUtils.hasText(eventName)) return false;
        String title = boardName.equals(eventName.strip()) ? eventName : eventName + " - " + boardName;
        return title.toLowerCase(Locale.ROOT).contains(value);
    }

    private List<ExternalBoardSummaryVO> queryBoardSummaries(Long eventId, boolean publicOnly, Long boardId) {
        QueryWrapper<ExternalBoard> query = new QueryWrapper<>();
        if (eventId != null) query.eq("event_id", eventId);
        if (boardId != null) query.eq("board_id", boardId);
        if (publicOnly) query.eq("is_external_open", true);
        List<ExternalBoard> boards = externalBoardMapper.selectList(query);
        if (boards.isEmpty()) return List.of();
        List<Long> parentIds = boards.stream().map(ExternalBoard::getEventId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Event> events = parentIds.isEmpty() ? Map.of() : eventMapper.selectBatchIds(parentIds)
                .stream().collect(Collectors.toMap(Event::getEventId, e -> e));
        List<ExternalBoardSummaryVO> result = new ArrayList<>();
        for (ExternalBoard board : boards) {
            boolean standalone = board.getEventId() == null;
            Event event = standalone ? board.toStandaloneEvent() : events.get(board.getEventId());
            if (event == null || (publicOnly && !Integer.valueOf(1).equals(event.getStatus()))) continue;
            ExternalBoardSummaryVO vo = publicOnly ? new ExternalBoardSummaryVO() : new ExternalBoardSummaryVO.Admin();
            BeanUtils.copyProperties(board, vo);
            vo.setEventName(standalone ? null : event.getName());
            vo.setType(event.getType());
            vo.setIsTeam(event.getIsTeam());
            vo.setEventStart(event.getEventStart());
            vo.setEventEnd(event.getEventEnd());
            result.add(vo);
        }
        sortBoardsByContestTime(result);
        return result;
    }

    private void addSignupCounts(List<ExternalBoardSummaryVO> boards) {
        if (boards.isEmpty()) return;
        var counts = externalBoardRosterService.summaryStats(boards.stream().map(ExternalBoardSummaryVO::getBoardId).toList());
        for (var board : boards) {
            var row = counts.get(board.getBoardId());
            board.setSignupCount(row == null ? 0L : row.signupCount());
            if (board instanceof ExternalBoardSummaryVO.Admin admin) {
                Boolean override = row == null ? null : row.ratingOverride();
                admin.setRatingEnabledOverride(override);
                admin.setRatingEnabled(ExternalBoardRatingStaffService.ratingEnabled(override, board.getName(), board.getEventName()));
            }
        }
    }

    /**
     * 外榜列表与比赛报名列表保持同样的“未结束在前、已结束在后”结构：
     * 未开始的按实际开始时间升序（最近要开始的在最上面），进行中的紧随其后；
     * 已结束的放在最后，按实际开始时间倒序排列。
     */
    private void sortBoardsByContestTime(List<ExternalBoardSummaryVO> boards) {
        LocalDateTime now = LocalDateTime.now(CONTEST_ZONE);
        boards.sort((first, second) -> compareBoardTimes(first, second, now));
    }

    private int compareBoardTimes(ExternalBoardSummaryVO first, ExternalBoardSummaryVO second, LocalDateTime now) {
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
        if (eventId == null) return null;
        ExternalBoard board = externalBoardMapper.selectOne(new QueryWrapper<ExternalBoard>()
                .eq("event_id", eventId).eq("is_external_open", true).orderByAsc("board_id").last("LIMIT 1"));
        return board == null ? null : board.getBoardId();
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> resolverParticipants(Long boardId, UserProfileVO currentUser) {
        requireResolverManager(currentUser);
        Event event=boardEvent(boardId);
        LocalDateTime end=event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        boolean rankUnavailable=end == null || LocalDateTime.now(CONTEST_ZONE).isBefore(end);
        List<RankItemVO> rows;
        if (rankUnavailable) {
            Map<Long,RankItemVO> roster=new LinkedHashMap<>();
            prepareParticipantInfo(event,roster,false);
            roster.putAll(externalBoardRosterService.rankRows(boardId, isTeamEvent(event), false, false));
            rows=staffVisibility(boardId, event).visibleRows(new ArrayList<>(roster.values()));
            enrichOrganizations(rows,readConfig(boardId).getOrganizationDisplay());
            rows.sort(Comparator.comparing(row -> row.getName()==null ? "" : row.getName()));
        } else {
            // This method is reachable only through the contest-management route.
            // It can access a closed board, and computes the final unfrozen result.
            rows=buildBoardDetail(boardId,null,"team",null,null,true,true,false).getRows();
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
        return new CaptureRoster(event.getName(), event.getEventId() == null ? null : board.getName(),
                team, display, participants);
    }

    public ExternalBoardConfigDTO getConfig(Long boardId) {
        ExternalBoard board = requireBoard(boardId);
        ExternalBoardConfigDTO dto = readConfig(board);
        Event event = board.getEventId() == null ? board.toStandaloneEvent() : requireRegistrationEvent(board.getEventId());
        dto.setEventName(board.getEventId() == null ? null : event.getName());
        dto.setType(event.getType());
        dto.setIsTeam(event.getIsTeam());
        return dto;
    }

    private ExternalBoardConfigDTO readConfig(Long boardId) {
        return readConfig(requireBoard(boardId));
    }

    private ExternalBoardConfigDTO readConfig(ExternalBoard board) {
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
        dto.setMedalConfig(readMedalConfig(board.getMedalConfig()));
        var problems = eventProblemMapper.selectActiveBoardProblems(board.getBoardId());
        problems.forEach(problem -> problem.setScore(problemMaximum(problem.getScore())));
        dto.setProblems(problems);
        return dto;
    }

    private ExternalBoardConfigDTO.MedalConfig readMedalConfig(String value) {
        if (StringUtils.hasText(value)) {
            try {
                var config = jsonMapper.readValue(value, ExternalBoardConfigDTO.MedalConfig.class);
                if (config != null) return config;
            } catch (JsonProcessingException ignored) {
                // Older invalid configurations use the fixed zero defaults.
            }
        }
        return new ExternalBoardConfigDTO.MedalConfig();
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
            if (dto.getSeason() != null) board.setSeason(ExternalBoardSeason.require(dto.getSeason()));
            if (dto.getPracticeUrl() != null) {
                board.setPracticeUrl(normalizePracticeUrl(dto.getPracticeUrl()));
            }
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
        boolean standalone = board.getEventId() == null;
        Event event = standalone ? board.toStandaloneEvent() : requireRegistrationEvent(board.getEventId());
        if (updateBoard && dto.getScorePrecision() != null) {
            int precision = dto.getScorePrecision();
            if (!"LANQIAO".equals(event.getType()) || (precision != 0 && precision != 2)) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                        "蓝桥杯外榜的分数小数位数须为 0 或 2");
            }
            board.setScorePrecision(precision);
        }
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
                        approvedTeams(event.getEventId()).forEach(s -> approved.add(s.getSignupId()));
                    } else {
                        approvedIndividuals(event.getEventId()).forEach(s -> approved.add(s.getUserId()));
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
        if (standalone && (start == null || end == null)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "独立外榜必须设置实际开始时间和实际结束时间");
        }
        if (standalone && "XCPC".equals(event.getType()) && board.getFreezeTime() == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "XCPC 外榜必须设置封榜时间");
        }
        validateBoardTimes(start, end, board.getFreezeTime());
        if (updateResolver && (!"resolver".equals(section) || dto.getMedalConfig() != null)) {
            try {
                var medals = dto.getMedalConfig();
                if (medals != null && medals.getProportionalMedals() == null) {
                    medals.setProportionalMedals(readMedalConfig(board.getMedalConfig()).getProportionalMedals());
                }
                board.setMedalConfig(medals == null ? "{}" : jsonMapper.writeValueAsString(medals));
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

    private record SignupAccount(Long userId, Long signupTeamId) {}

    private List<SignupTeam> approvedTeams(Long eventId) {
        return eventId == null ? List.of() : signupTeamMapper.selectList(new QueryWrapper<SignupTeam>()
                .eq("event_id", eventId).eq("status", "approved"));
    }

    private List<SignupPersonal> approvedIndividuals(Long eventId) {
        return eventId == null ? List.of() : signupPersonalMapper.selectList(new QueryWrapper<SignupPersonal>()
                .eq("event_id", eventId).eq("status", "approved"));
    }

    private Map<String, SignupAccount> approvedSignupAccounts(Long boardId, Event event) {
        Long eventId = event.getEventId();
        if (eventId == null) return Map.of();
        Map<BoardAdmissionTicketService.Owner, String> scoped = boardTickets.accounts(boardId);
        Map<String, SignupAccount> legacy = new HashMap<>();
        Map<String, SignupAccount> session = new HashMap<>();
        if (isTeamEvent(event)) {
            var teams = approvedTeams(eventId);
            for (SignupTeam team : teams) {
                var owner = new BoardAdmissionTicketService.Owner(null, team.getSignupId(), null);
                addSignupAccount(scoped.get(owner), team.getContestAccount(),
                        new SignupAccount(null, team.getSignupId()), session, legacy);
            }
            if (!teams.isEmpty()) {
                var teamIds = teams.stream().map(SignupTeam::getSignupId).toList();
                var details = signupTeamDetailMapper.selectList(new QueryWrapper<SignupTeamDetail>().in("signup_team_id", teamIds));
                for (SignupTeamDetail detail : details) {
                    var owner = new BoardAdmissionTicketService.Owner(null, detail.getSignupTeamId(), detail.getDetailId());
                    var teamOwner = new BoardAdmissionTicketService.Owner(null, detail.getSignupTeamId(), null);
                    String fallback = scoped.containsKey(teamOwner) ? null : detail.getContestAccount();
                    addSignupAccount(scoped.get(owner), fallback,
                            new SignupAccount(detail.getUserId(), detail.getSignupTeamId()), session, legacy);
                }
            }
        } else {
            var signups = approvedIndividuals(eventId);
            for (SignupPersonal signup : signups) {
                var owner = new BoardAdmissionTicketService.Owner(signup.getSignupId(), null, null);
                addSignupAccount(scoped.get(owner), signup.getContestAccount(),
                        new SignupAccount(signup.getUserId(), null), session, legacy);
            }
        }
        legacy.putAll(session);
        return legacy;
    }

    private static void addSignupAccount(String scoped, String fallback, SignupAccount signup,
                                         Map<String, SignupAccount> session, Map<String, SignupAccount> legacy) {
        if (StringUtils.hasText(scoped)) session.put(scoped, signup);
        else if (StringUtils.hasText(fallback)) legacy.put(fallback.strip(), signup);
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

        String cleanAccount = contestAccount != null ? contestAccount.strip() : "";
        if (cleanAccount.isEmpty()) return false;
        SignupAccount signup = approvedSignupAccounts(boardId, event).get(cleanAccount);
        Long userId = signup == null ? null : signup.userId();
        Long signupTeamId = signup == null ? null : signup.signupTeamId();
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
        record.setSubmitTime(submitTime != null ? submitTime : LocalDateTime.now(CONTEST_ZONE));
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
        int scorePrecision = scorePrecision(event);
        eventProblemMapper.selectList(new QueryWrapper<EventProblem>().eq("board_id", boardId).eq("active", true))
                .forEach(ep -> problemMaxScores.put(ep.getDisplayId(), problemMaximum(ep.getScore())));

        QueryWrapper<SubmitRecord> query = new QueryWrapper<>();
        query.eq("board_id", boardId);
        constrainBoardRecords(query, event);
        var staff = staffVisibility(boardId, event);
        staff.constrainSubmissions(query, isTeamEvent(event), "GPLT".equals(event.getType()));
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
            query.le("submit_time", LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), CONTEST_ZONE));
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
            List<Long> userIds = eventId == null ? List.of() : userMapper.selectList(new QueryWrapper<Users>()
                    .like("real_name", keyword).select("user_id")).stream().map(Users::getUserId).toList();
            List<Long> signupTeamIds = eventId == null ? List.of() : signupTeamMapper.selectList(new QueryWrapper<SignupTeam>()
                    .eq("event_id", eventId).like("team_name", keyword).select("signup_id"))
                    .stream().map(SignupTeam::getSignupId).collect(Collectors.toList());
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
            if (staff.isStaffAuthor(r)) vo.setUserName("");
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
                BigDecimal points = scaledScore(r, max, event.getType(), scorePrecision);
                BigDecimal possible = BigDecimal.valueOf(max).setScale(scorePrecision);
                vo.setScoreDisplay(points.toPlainString() + "/" + possible.toPlainString());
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
        return Boolean.TRUE.equals(event.getUnfrozen()) && end != null && !LocalDateTime.now(CONTEST_ZONE).isBefore(end);
    }

    public String reactionFilename(Long boardId, Long submissionId) {
        Event event = requirePublicEvent(boardId);
        if (!canPublishReaction(event))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "比赛结束并解除封榜后可播放 Reaction");
        QueryWrapper<SubmitRecord> query = new QueryWrapper<SubmitRecord>().select("rid")
                .eq("board_id", boardId).eq("submit_record_id", submissionId);
        constrainBoardRecords(query, event);
        staffVisibility(boardId, event).constrainSubmissions(query, isTeamEvent(event), "GPLT".equals(event.getType()));
        SubmitRecord submission = submitRecordMapper.selectOne(query);
        if (submission == null || submission.getRid() == null)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "提交记录不存在");
        return BoardReactionService.downloadFilename(submission.getRid());
    }

    public Map<String, String> getSubmissionCode(Long submissionId) {
        SubmitRecord r = submitRecordMapper.selectById(submissionId);
        if (r == null) throw new RuntimeException("Record not found");
        Event event = requirePublicEvent(r.getBoardId());
        if (staffVisibility(r.getBoardId(), event).hidesSubmission(r, isTeamEvent(event), "GPLT".equals(event.getType())))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "提交记录不存在");
        if (r.getProblemRelationId() != null) {
            EventProblem problem = eventProblemMapper.selectById(r.getProblemRelationId());
            if (problem == null || !Boolean.TRUE.equals(problem.getActive()))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "题目已从外榜移除");
        }

        LocalDateTime now = LocalDateTime.now(CONTEST_ZONE);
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
        return getBoardDetail(boardId, timePoint, scope, groupFilter, currentUser, false);
    }

    public BoardVO getBoardDetail(Long boardId, Long timePoint, String scope, String groupFilter,
                                  UserProfileVO currentUser, boolean exportGroupAwards) {
        return buildBoardDetail(boardId, timePoint, scope, groupFilter, currentUser, null, false, exportGroupAwards);
    }

    public BoardVO getPublicLiveBoard(Long boardId, String scope) {
        Event event = requirePublicEvent(boardId);
        LocalDateTime now = LocalDateTime.now(CONTEST_ZONE);
        boolean personal = "personal".equalsIgnoreCase(scope);
        var key = liveBoardKey(boardId, event, now, personal);
        return shareLiveRead(liveBoards, key, () -> loadBoardDetail(boardId, event, now, null, scope, null, false, false));
    }

    private LiveBoardKey liveBoardKey(Long boardId, Event event, LocalDateTime now, boolean personal) {
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        boolean unfrozen = Boolean.TRUE.equals(event.getUnfrozen());
        return new LiveBoardKey(boardId, event.getEventId(), event.getName(), event.getType(), event.getIsTeam(), scorePrecision(event),
                start, end, event.getFreezeTime(), unfrozen, now.isBefore(start), now.isAfter(end),
                !unfrozen && isFrozenTime(now, end, event.getFreezeTime()), personal);
    }

    private <T> T shareLiveRead(ConcurrentMap<LiveBoardKey, CompletableFuture<T>> reads, LiveBoardKey key, Supplier<T> load) {
        // Share only overlapping work so the first request after a rejudge or edit can see the update.
        var result = new CompletableFuture<T>();
        var active = reads.putIfAbsent(key, result);
        if (active != null) {
            try {
                return active.join();
            } catch (CompletionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                if (failure.getCause() instanceof Error cause) throw cause;
                throw failure;
            }
        }
        try {
            T value = load.get();
            result.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            result.completeExceptionally(failure);
            throw failure;
        } finally {
            reads.remove(key, result);
        }
    }

    private BoardVO buildBoardDetail(Long boardId, Long timePoint, String scope, String groupFilter, UserProfileVO currentUser,
                                     Boolean unfreezeOverride, boolean allowClosedBoard, boolean exportGroupAwards) {
        Event event = allowClosedBoard ? boardEvent(boardId) : requirePublicEvent(boardId);
        if (unfreezeOverride != null) event.setUnfrozen(unfreezeOverride);
        boolean isAdmin = currentUser != null && ("supper_admin".equals(currentUser.getRole()) || "admin".equals(currentUser.getRole()));
        LocalDateTime now = timePoint == null ? LocalDateTime.now(CONTEST_ZONE)
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), CONTEST_ZONE);
        return loadBoardDetail(boardId, event, now, timePoint, scope, groupFilter, isAdmin, exportGroupAwards);
    }

    private BoardVO loadBoardDetail(Long boardId, Event event, LocalDateTime now, Long timePoint, String scope,
                                    String groupFilter, boolean isAdmin, boolean exportGroupAwards) {
        ExternalBoardConfigDTO config = readConfig(boardId);
        var query = scoringRecords(boardId, event).orderByAsc("submit_time", "submit_record_id");
        var staff = staffVisibility(boardId, event);
        staff.constrainSubmissions(query, isTeamEvent(event), "GPLT".equals(event.getType()));
        if (timePoint != null) query.le("submit_time", now);
        return assembleBoardDetail(boardId, event, config, now, scope, groupFilter, isAdmin, submitRecordMapper.selectList(query), exportGroupAwards, staff);
    }

    /** Final, in-contest results for settlement, independent of the public freeze presentation. */
    List<RankItemVO> ratingRows(Long boardId, Event event) {
        var start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        var end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        var query = scoringRecords(boardId, event).between("submit_time", start, end)
                .orderByAsc("submit_time", "submit_record_id");
        var records = submitRecordMapper.selectList(query);
        var pending = Set.of("", "PENDING", "WAITING", "QUEUED", "QUEUEING", "FROZEN", "FETCHED", "JUDGING", "COMPILING", "RUNNING");
        if (records.stream().map(ExternalBoardService::scoringVerdict).anyMatch(pending::contains)) return null;
        var ignored = Set.of("SE", "SYSTEM ERROR", "SYSTEMERROR", "UNKNOWN ERROR", "IGN", "IGNORED", "CANCELLED", "CANCELED");
        var finalRecords = records.stream().filter(r -> !ignored.contains(scoringVerdict(r))).toList();
        // boardEvent returns a detached copy; never change the persisted freeze flag.
        event.setUnfrozen(true);
        var config = readConfig(boardId);
        return switch (Objects.toString(event.getType(), "XCPC")) {
            case "GPLT" -> calculateGPLTPersonalRank(event, finalRecords, config, end, false);
            case "LANQIAO" -> calculateLanqiaoRank(event, finalRecords, config, false);
            default -> calculateXCPCRank(event, finalRecords, config, false);
        };
    }

    private QueryWrapper<SubmitRecord> scoringRecords(Long boardId, Event event) {
        var query = new QueryWrapper<SubmitRecord>().select(
                "submit_record_id", "user_id", "signup_team_id", "external_participant_id", "external_member_id",
                "problem_id", "submit_time", "result", "score", "raw_score", "raw_max_score", "rid")
                .eq("board_id", boardId);
        constrainBoardRecords(query, event);
        return query;
    }

    private ExternalBoardStaffVisibility staffVisibility(long boardId, Event event) {
        var ids = Set.copyOf(externalBoardMapper.ratingStaffUserIds(boardId));
        return ids.isEmpty() ? ExternalBoardStaffVisibility.EMPTY : externalBoardRosterService.staffVisibility(boardId, event.getEventId(), ids);
    }

    private BoardVO assembleBoardDetail(Long boardId, Event event, ExternalBoardConfigDTO config, LocalDateTime now,
            String scope, String groupFilter, boolean isAdmin, List<SubmitRecord> records, boolean exportGroupAwards, ExternalBoardStaffVisibility staff) {
        BoardVO vo = new BoardVO();
        vo.setEventId(event.getEventId());
        vo.setBoardId(boardId);
        vo.setTitle(event.getName());
        vo.setSessionName(event.getEventId() == null ? null : config.getName());
        vo.setPracticeUrl(config.getPracticeUrl());
        if (StringUtils.hasText(config.getOverallGroupName())) vo.setOverallGroupName(config.getOverallGroupName());
        vo.setIsTeam(event.getIsTeam());
        vo.setUnfrozen(Boolean.TRUE.equals(event.getUnfrozen()));
        vo.setResolverEnabled(Boolean.TRUE.equals(config.getResolverEnabled()));
        String type = event.getType();
        if (type == null || type.isEmpty()) type = "XCPC";
        vo.setType(type);
        vo.setScorePrecision(scorePrecision(event));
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

        List<RankItemVO> rows;

        boolean gplt = "GPLT".equals(type);
        boolean filterByGroup = StringUtils.hasText(groupFilter) && !"all".equals(groupFilter);
        if (gplt) {
            if ("personal".equalsIgnoreCase(scope)) {
                rows = staff.visibleRows(calculateGPLTPersonalRank(event, records, config, now, isAdmin));
                calculateGPLTPersonalStats(vo, records, config, now, rows);
            } else {
                rows = staff.visibleRows(calculateGPLTTeamRank(event, records, config, now, isAdmin));
            }
            rows.sort(SCORED_STANDING_ORDER);
            if (filterByGroup) {
                rows = rows.stream().filter(row -> groupFilter.equals(row.getGroup())).toList();
            } else if (exportGroupAwards) {
                Map<String, List<RankItemVO>> gradeRows = rows.stream().collect(Collectors.groupingBy(row ->
                        row.getGroup() != null && ExternalBoardRosterService.GPLT_TYPES.contains(row.getGroup()) ? row.getGroup() : ""));
                vo.setExportScoredGroups(gradeRows.entrySet().stream().collect(Collectors.toMap(
                        Map.Entry::getKey, entry -> ExternalBoardAwardStandings.scoredCohort(entry.getValue()))));
            }
            assignScoredStandings(rows);
        } else if ("LANQIAO".equals(type)) {
            var allRows = calculateLanqiaoRank(event, records, config, isAdmin);
            rows = staff.visibleRows(allRows);
            if (rows.size() != allRows.size()) rows = assignLanqiaoGroups(rows);
            calculateGPLTPersonalStats(vo, records, config, now, rows);
        } else {
            List<RankItemVO> allRows = calculateXCPCRank(event, records, config, isAdmin);
            // Problem aggregates must obey the same freeze boundary as the rank.
            LocalDateTime visibleUntil = freezeTime != null ? freezeTime : end.minusHours(1);
            List<SubmitRecord> visibleRecords = Boolean.TRUE.equals(event.getUnfrozen()) ? records
                    : records.stream().filter(r -> !r.getSubmitTime().isAfter(visibleUntil)).toList();
            calculateProblemStatsXCPC(event, vo, visibleRecords);
            rows = staff.visibleRows(allRows);
            if (rows.size() != allRows.size()) assignXCPCMedals(rows, config.getMedalConfig());
        }

        boolean teamEvent = isTeamEvent(event), personalRows = gplt && "personal".equalsIgnoreCase(scope);
        Map<Long, String> accounts = externalBoardRosterService.publicContestAccounts(boardId, event.getEventId(), teamEvent, personalRows);
        for (RankItemVO row : rows) {
            String account = accounts.get(row.getItemId());
            row.setContestAccount(account);
            if (teamEvent && !personalRows) row.setTeamContestAccount(account);
        }
        enrichOrganizations(rows, config.getOrganizationDisplay());

        List<RankItemVO> overallRows = rows;
        boolean xcpc = "XCPC".equals(type);
        boolean scored = gplt || "LANQIAO".equals(type);
        String awardScope = gplt && "personal".equalsIgnoreCase(scope) ? "personal" : "team";
        vo.setAwardGroups(externalBoardAwardGroupService.listPublic(boardId, awardScope).stream()
                .map(group -> {
                    var awards = group.awards();
                    List<BoardVO.AwardStanding> standings = scored
                            ? ExternalBoardAwardStandings.scoredAwardGroup(overallRows, group.participantIds(), group.rankingParticipantIds(),
                                    awards.showMedals())
                            : ExternalBoardAwardStandings.project(overallRows, group.participantIds(), group.rankingParticipantIds(), xcpc,
                                    awards.showMedals() ? group.gold() : 0, awards.showMedals() ? group.silver() : 0,
                                    awards.showMedals() ? group.bronze() : 0, awards.showMedals() && group.proportionalMedals());
                    return new BoardVO.AwardGroup(group.id(), group.name(), standings,
                            new BoardVO.GroupAwardOptions(awards.showPodium(), awards.bestFemaleTeam(),
                                    awards.firstToSolve(), awards.solvedCount(), awards.customAwards()));
                })
                .toList());

        if (exportGroupAwards && !vo.getAwardGroups().isEmpty()) {
            Map<String, Set<Long>> solveOrder = new HashMap<>();
            if (vo.getAwardGroups().stream().anyMatch(group -> group.options().firstToSolve())) {
                LocalDateTime visibleUntil = freezeTime != null ? freezeTime : end.minusHours(1);
                for (SubmitRecord record : records) {
                    if (!isAc(record.getResult()) || (!vo.isUnfrozen() && record.getSubmitTime().isAfter(visibleUntil))) continue;
                    Long participant = "personal".equals(awardScope) ? getGPLTPersonalParticipantId(event, record) : getParticipantId(event, record);
                    if (participant != null) solveOrder.computeIfAbsent(record.getProblemId(), key -> new LinkedHashSet<>()).add(participant);
                }
            }
            vo.setExportGroupAwards(ResolverEngineService.groupAwardsForExport(vo, overallRows, solveOrder, config.getResolverSettings().getAwards()));
        }

        if (filterByGroup && !gplt) {
            rows = rows.stream().filter(r -> groupFilter.equals(r.getGroup())).collect(Collectors.toList());
        }

        vo.setRows(rows);
        return vo;
    }

    private final java.util.concurrent.Semaphore resolverPasswordChecks = new java.util.concurrent.Semaphore(4);
    private final com.github.benmanes.caffeine.cache.Cache<String, Deque<Long>> resolverAttempts = com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(20000).expireAfterAccess(java.time.Duration.ofMinutes(2)).build();

    public Map<String, Object> resolveBoard(Long boardId, String password) {
        return resolveBoard(boardId,password,"internal");
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> resolveBoard(Long boardId, String password, String source) {
        return prepareResolver(boardId, password, source, false);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> previewResolver(Long boardId, UserProfileVO currentUser) {
        requireResolverManager(currentUser);
        return prepareResolver(boardId, null, null, true);
    }

    private static void requireResolverManager(UserProfileVO currentUser) {
        if (currentUser == null)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED, "未登录或会话已失效");
        if ("school_admin".equals(currentUser.getRole()) || !com.cwnupaa.backend.utils.SecurityUtils.hasPermission(currentUser, "manage_contest"))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "权限不足，无法查看比赛结果");
    }

    private Map<String, Object> prepareResolver(Long boardId, String password, String source, boolean preview) {
        Event event = preview ? boardEvent(boardId) : requirePublicEvent(boardId);
        ExternalBoard board = requireBoard(boardId);
        if (!"XCPC".equals(event.getType()) || !preview && !Boolean.TRUE.equals(board.getResolverEnabled()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "滚榜未启用");
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        if (end == null)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请先设置比赛结束时间");
        Instant requestedAt = Instant.now();
        if (!preview && LocalDateTime.ofInstant(requestedAt, CONTEST_ZONE).isBefore(end))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "比赛结束后才能滚榜");
        if (!preview && !Boolean.TRUE.equals(board.getUnfrozen())) {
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
        ExternalBoardConfigDTO resolverConfig = getConfig(boardId);
        LocalDateTime snapshotTime = LocalDateTime.ofInstant(requestedAt, CONTEST_ZONE);
        var resolverRecords = scoringRecords(boardId, event).orderByAsc("submit_time", "submit_record_id");
        var staff = staffVisibility(boardId, event);
        staff.constrainSubmissions(resolverRecords, isTeamEvent(event), "GPLT".equals(event.getType()));
        if (preview) resolverRecords.le("submit_time", snapshotTime);
        List<SubmitRecord> records = submitRecordMapper.selectList(resolverRecords);
        event.setUnfrozen(false);
        BoardVO frozen = assembleBoardDetail(boardId, event, resolverConfig, snapshotTime, "team", null, false, records, false, staff);
        event.setUnfrozen(true);
        BoardVO full = assembleBoardDetail(boardId, event, resolverConfig, snapshotTime, "team", null, false, records, false, staff);
        resolverPhotoService.attach(boardId, frozen, full);
        LocalDateTime start = event.getActualStartTime() != null ? event.getActualStartTime() : event.getEventStart();
        LocalDateTime freeze = event.getFreezeTime() != null ? event.getFreezeTime() : end.minusHours(1);
        Set<Long> participantIds=full.getRows().stream().map(RankItemVO::getItemId).collect(Collectors.toSet());
        Set<String> problemIds=full.getProblems().stream().map(BoardVO.ProblemInfo::getId).collect(Collectors.toSet());
        List<Map<String,Object>> submissions = new ArrayList<>();
        for (SubmitRecord record : records) {
            Long id=getParticipantId(event,record);
            if(id==null || !participantIds.contains(id) || !problemIds.contains(record.getProblemId())) continue;
            Map<String,Object> submission=new LinkedHashMap<>();
            submission.put("submissionId",record.getSubmitRecordId()); submission.put("participantId",id);
            submission.put("problemId",record.getProblemId()); submission.put("timeMillis",Duration.between(start,record.getSubmitTime()).toMillis());
            submission.put("result",record.getResult()); submission.put("frozen",record.getSubmitTime().isAfter(freeze));
            submission.put("penalized", XcpcScoring.verdict(record.getResult()) == XcpcScoring.Verdict.PENALIZED);
            submissions.add(submission);
        }
        return Map.of("frozenBoard", frozen, "finalBoard", full, "submissions",submissions,
                "medalConfig", resolverMedalConfig(resolverConfig.getMedalConfig(), full.getRows()),
                "resolutionSteps", resolverEngineService.generate(frozen, full, submissions, !Boolean.FALSE.equals(board.getResolverSingleStep()), resolverConfig.getResolverSettings()),
                "resolverSettings", resolverConfig.getResolverSettings(),
                "coverUrl", resolverPhotoService.coverUrl(boardId),
                "resolverSingleStep", !Boolean.FALSE.equals(board.getResolverSingleStep()),
                "resolverSpeed", board.getResolverSpeed() == null ? 1.0 : board.getResolverSpeed());
    }

    public BoardStatsVO getStatistics(Long boardId, Long timePoint) {
        Event event = requirePublicEvent(boardId);
        return loadStatistics(boardId, event, timePoint);
    }

    public BoardStatsVO getPublicLiveStatistics(Long boardId) {
        Event event = requirePublicEvent(boardId);
        return shareLiveRead(liveStatistics, liveBoardKey(boardId, event, LocalDateTime.now(CONTEST_ZONE), false),
                () -> loadStatistics(boardId, event, null));
    }

    private BoardStatsVO loadStatistics(Long boardId, Event event, Long timePoint) {
        ExternalBoardConfigDTO config = readConfig(boardId);
        BoardStatsVO stats = new BoardStatsVO();

        List<ExternalBoardConfigDTO.ProblemConfig> problems = config.getProblems();
        stats.setProblemCount(problems.size());

        LocalDateTime now = LocalDateTime.now(CONTEST_ZONE);
        if (timePoint != null) {
            now = LocalDateTime.ofInstant(Instant.ofEpochMilli(timePoint), CONTEST_ZONE);
        }

        LocalDateTime freezeTimeConf = event.getFreezeTime();
        LocalDateTime end = event.getActualEndTime() != null ? event.getActualEndTime() : event.getEventEnd();
        final LocalDateTime effectiveFreezeTime = (freezeTimeConf == null) ? end.minusHours(1) : freezeTimeConf;
        final boolean isUnfrozen = Boolean.TRUE.equals(event.getUnfrozen());

        QueryWrapper<SubmitRecord> queryWrapper = scoringRecords(boardId, event);
        var staff = staffVisibility(boardId, event);
        staff.constrainSubmissions(queryWrapper, isTeamEvent(event), "GPLT".equals(event.getType()));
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

        rankList = staff.visibleRows(rankList);
        enrichOrganizations(rankList, config.getOrganizationDisplay());
        stats.setParticipantCount(rankList.size());
        long orgCount = rankList.stream().map(RankItemVO::getOrganization).filter(Objects::nonNull).filter(s -> !s.isEmpty() && !"CWNU".equals(s)).distinct().count();
        stats.setOrganizationCount((int) orgCount);

        Map<String, int[]> problemSubStats = new HashMap<>();
        for (ExternalBoardConfigDTO.ProblemConfig p : problems) problemSubStats.put(p.getDisplayId(), new int[]{0, 0});
        Map<String, Integer> maximums = problemMaximums(config);
        boolean scored = "GPLT".equals(type) || "LANQIAO".equals(type);
        int scorePrecision = scorePrecision(event);

        for (SubmitRecord r : records) {
            if (!problemSubStats.containsKey(r.getProblemId())) continue;
            int[] counts = problemSubStats.get(r.getProblemId());

            boolean isAccepted;
            if (scored) {
                int maximum = maximums.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
                isAccepted = maximum > 0 && scaledScore(r, maximum, type, scorePrecision).compareTo(BigDecimal.valueOf(maximum)) >= 0;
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
                        BigDecimal s = en.getValue().getScore();
                        Integer max = maximums.get(en.getKey());
                        if (s != null && max != null && max > 0 && s.compareTo(BigDecimal.valueOf(max)) >= 0) solved++;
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

    private static int scorePrecision(Event event) {
        String type = event.getType();
        return "GPLT".equals(type) || ("LANQIAO".equals(type) && Integer.valueOf(2).equals(event.getExternalBoardScorePrecision())) ? 2 : 0;
    }

    private static BigDecimal scaledScore(SubmitRecord record, int maximum, String type, int scale) {
        boolean lanqiao = "LANQIAO".equals(type);
        boolean gplt = "GPLT".equals(type);
        if (lanqiao && LANQIAO_ZERO_VERDICTS.contains(scoringVerdict(record)) || gplt && isCompileError(record)) {
            return BigDecimal.ZERO.setScale(scale);
        }
        BigDecimal achieved = Objects.requireNonNullElse(record.getScore(), BigDecimal.ZERO);
        BigDecimal possible = PERCENT_MAXIMUM;
        if ((lanqiao || gplt) && record.getRawScore() != null && record.getRawMaxScore() != null && record.getRawMaxScore().signum() > 0) {
            achieved = record.getRawScore();
            possible = record.getRawMaxScore();
        }
        return achieved.max(BigDecimal.ZERO).min(possible).multiply(BigDecimal.valueOf(maximum))
                .divide(possible, scale, lanqiao || gplt ? RoundingMode.HALF_UP : RoundingMode.CEILING);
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
        int precision = scorePrecision(event);
        Map<Long, RankItemVO> rankMap = new HashMap<>();
        prepareParticipantInfo(event, rankMap, isAdmin);
        rankMap.putAll(externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), false, isAdmin));
        Map<Long, Map<String, BigDecimal>> finalScores = new HashMap<>();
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
            Map<String, BigDecimal> pScores = finalScores.get(id);
            Map<String, Long> pTimes = finalTimes.get(id);
            
            int max = maxScores.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
            BigDecimal realScore = scaledScore(r, max, "LANQIAO", precision);
            
            long currentMillis = Duration.between(start, r.getSubmitTime()).toMillis();
            if (currentMillis < 0) currentMillis = 0;

            pScores.put(r.getProblemId(), realScore);
            pTimes.put(r.getProblemId(), currentMillis);
        }

        for (Long id : rankMap.keySet()) {
            RankItemVO item = rankMap.get(id);
            Map<String, BigDecimal> scores = finalScores.getOrDefault(id, Map.of());
            Map<String, Long> times = finalTimes.getOrDefault(id, Map.of());
            BigDecimal total = BigDecimal.ZERO.setScale(precision);
            long lastTime = 0;
            for (Map.Entry<String, BigDecimal> entry : scores.entrySet()) {
                RankItemVO.ProblemStatus ps = new RankItemVO.ProblemStatus();
                ps.setPreciseScore(entry.getValue());
                ps.setStatus("Scored");
                item.getProblemStatus().put(entry.getKey(), ps);
                total = total.add(entry.getValue());
                if (entry.getValue().signum() > 0) {
                    lastTime = Math.max(lastTime, times.get(entry.getKey()));
                }
            }
            item.setPreciseTotalScore(total);
            item.setPenaltyMillis(lastTime);
        }
        List<RankItemVO> list = new ArrayList<>(rankMap.values());

        return assignLanqiaoGroups(list);
    }

    private List<RankItemVO> calculateGPLTPersonalRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, LocalDateTime nowLimit, boolean isAdmin) {
        Map<String, Integer> maxScores = problemMaximums(config);

        Map<Long, RankItemVO> rankMap = new HashMap<>();
        if (isTeamEvent(event)) prepareGPLTParticipants(event, rankMap, isAdmin);
        else prepareParticipantInfo(event, rankMap, isAdmin);
        rankMap.putAll(externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), true, isAdmin));

        Map<Long, Map<String, BigDecimal>> userBestScores = new HashMap<>();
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
            Map<String, BigDecimal> pMap = userBestScores.get(uid);
            Map<String, Long> tMap = userBestTimes.get(uid);

            int problemMax = maxScores.getOrDefault(r.getProblemId(), DEFAULT_PROBLEM_SCORE);
            BigDecimal real = scaledScore(r, problemMax, "GPLT", 2);
            
            long currentMillis = Duration.between(start, r.getSubmitTime()).toMillis();
            if (currentMillis < 0) currentMillis = 0;

            BigDecimal existingScore = pMap.get(r.getProblemId());
            if (existingScore == null || real.compareTo(existingScore) > 0) {
                pMap.put(r.getProblemId(), real);
                tMap.put(r.getProblemId(), currentMillis);
            } else if (real.compareTo(existingScore) == 0) {
                Long existingTime = tMap.get(r.getProblemId());
                if (existingTime == null || currentMillis < existingTime) {
                    tMap.put(r.getProblemId(), currentMillis);
                }
            }
        }

        for (RankItemVO item : rankMap.values()) {
            Map<String, BigDecimal> scores = userBestScores.getOrDefault(item.getItemId(), Map.of());
            Map<String, Long> times = userBestTimes.getOrDefault(item.getItemId(), Map.of());
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            long lastTime = 0;
            for (Map.Entry<String, BigDecimal> en : scores.entrySet()) {
                RankItemVO.ProblemStatus ps = new RankItemVO.ProblemStatus();
                ps.setPreciseScore(en.getValue());
                ps.setStatus("Scored");
                item.getProblemStatus().put(en.getKey(), ps);
                total = total.add(en.getValue());
                if (en.getValue().signum() > 0) {
                    lastTime = Math.max(lastTime, times.get(en.getKey()));
                }
            }
            item.setPreciseTotalScore(total);
            item.setPenaltyMillis(lastTime);
        }

        return new ArrayList<>(rankMap.values());
    }

    private List<RankItemVO> calculateGPLTTeamRank(Event event, List<SubmitRecord> records, ExternalBoardConfigDTO config, LocalDateTime nowLimit, boolean isAdmin) {
        List<RankItemVO> personalRanks = calculateGPLTPersonalRank(event, records, config, nowLimit, isAdmin);
        if (!isTeamEvent(event)) return personalRanks;
        Map<Long, RankItemVO> teamMap = new HashMap<>();
        List<SignupTeam> teams = approvedTeams(event.getEventId());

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
            tVo.setPreciseTotalScore(BigDecimal.ZERO.setScale(2));
            tVo.setProblemStatus(new HashMap<>());
            teamMap.put(s.getSignupId(), tVo);
        }

        Map<Long, Long> userSignupMap = new HashMap<>();
        for (SignupTeamDetail std : allDetails) {
            userSignupMap.put(std.getUserId(), std.getSignupTeamId());
        }
        Map<Long, RankItemVO> importedTeams = externalBoardRosterService.rankRows(config.getBoardId(), isTeamEvent(event), false, isAdmin);
        importedTeams.forEach((id, row) -> {
            row.setPreciseTotalScore(BigDecimal.ZERO.setScale(2));
            row.setHasSubmission(submittedTeamIds.contains(id));
            row.getMemberIds().forEach(memberId -> userSignupMap.put(memberId, id));
        });
        teamMap.putAll(importedTeams);

        for (RankItemVO p : personalRanks) {
            Long tid = userSignupMap.get(p.getItemId());
            if (tid != null && teamMap.containsKey(tid)) {
                RankItemVO tVo = teamMap.get(tid);
                if (p.getHasSubmission()) tVo.setHasSubmission(true);
                BigDecimal score = p.getTotalScore();
                tVo.setPreciseTotalScore(tVo.getTotalScore().add(score));
                // Display the sum of members' existing best scores without changing team ranking.
                for (Map.Entry<String, RankItemVO.ProblemStatus> entry : p.getProblemStatus().entrySet()) {
                    if (!"Scored".equals(entry.getValue().getStatus())) continue;
                    RankItemVO.ProblemStatus teamProblem = tVo.getProblemStatus().computeIfAbsent(entry.getKey(), key -> {
                        RankItemVO.ProblemStatus cell = new RankItemVO.ProblemStatus();
                        cell.setStatus("Scored");
                        cell.setPreciseScore(BigDecimal.ZERO.setScale(2));
                        int maximum = config.getProblems().stream().filter(problem -> key.equals(problem.getDisplayId()))
                                .map(problem -> problem.getScore() == null ? 100 : problem.getScore()).findFirst().orElse(100);
                        cell.setMaxScore(maximum * tVo.getMemberIds().size());
                        return cell;
                    });
                    teamProblem.setPreciseScore(teamProblem.getScore().add(entry.getValue().getScore()));
                }
                if (score.signum() > 0 && p.getPenaltyMillis() != null) {
                    if (tVo.getPenaltyMillis() == null || p.getPenaltyMillis() > tVo.getPenaltyMillis()) {
                        tVo.setPenaltyMillis(p.getPenaltyMillis());
                    }
                }
            }
        }

        return new ArrayList<>(teamMap.values());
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

            Duration elapsed = Duration.between(start, r.getSubmitTime());
            long currentMinutes = Math.max(0, elapsed.toMinutes());
            state.lastSubmitTime = currentMinutes;

            boolean isRecordFrozen = !isUnfrozen && r.getSubmitTime().isAfter(freezeTime);

            if (isRecordFrozen) {
                state.pendingCount++;
            } else {
                switch (XcpcScoring.verdict(r.getResult())) {
                    case ACCEPTED -> {
                        state.solved = true;
                        state.solveTime = currentMinutes;
                        state.solveTimeMillis = Math.max(0, elapsed.toMillis());
                    }
                    case PENALIZED -> state.preFreezeErrors++;
                    case NO_PENALTY -> { }
                }
            }
        }

        calculateFirstAcXCPC(userStates);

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
                    item.setPenalty(item.getPenalty() + ps.solveTime + (long) ps.preFreezeErrors * XcpcScoring.WRONG_ATTEMPT_MINUTES);
                    item.setPenaltyMillis(item.getPenalty() * 60_000L);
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
            return a.getPenalty().compareTo(b.getPenalty());
        });

        assignXCPCMedals(list, config.getMedalConfig());
        return list;
    }

    private void prepareGPLTParticipants(Event event, Map<Long, RankItemVO> rankMap, boolean isAdmin) {
        List<SignupTeam> teams = approvedTeams(event.getEventId());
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

        BigDecimal zero = BigDecimal.ZERO.setScale(vo.getScorePrecision());
        for (BoardVO.ProblemInfo p : vo.getProblems()) {
            p.setSubmitted(0);
            p.setAttempted(0);
            p.setAccepted(0);
            p.setPreciseMaxScore(zero);
            p.setPreciseMinScore(zero);
            p.setAvgScore(0.0);
        }

        Map<String, List<BigDecimal>> problemScores = new HashMap<>();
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
                    BigDecimal score = en.getValue().getScore();
                    BoardVO.ProblemInfo p = pMap.get(pid);
                    if (p != null) {
                        problemScores.putIfAbsent(pid, new ArrayList<>());
                        problemScores.get(pid).add(score);
                    }
                }
            }
        }

        for (BoardVO.ProblemInfo p : vo.getProblems()) {
            List<BigDecimal> scores = problemScores.getOrDefault(p.getId(), List.of());
            p.setAttempted(scores.size());
            if (!scores.isEmpty()) {
                p.setPreciseMaxScore(Collections.max(scores));
                p.setPreciseMinScore(Collections.min(scores));
                BigDecimal total = scores.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                p.setAvgScore(total.divide(BigDecimal.valueOf(scores.size()), 2, RoundingMode.HALF_UP).doubleValue());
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

            var verdict = XcpcScoring.verdict(r.getResult());
            if (verdict == XcpcScoring.Verdict.ACCEPTED) {
                state.solved = true;
                state.solveTime = Math.max(0, Duration.between(start, r.getSubmitTime()).toMinutes());
            } else if (verdict == XcpcScoring.Verdict.PENALIZED) {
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
        return XcpcScoring.verdict(result) == XcpcScoring.Verdict.ACCEPTED;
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
            List<SignupTeam> signups = approvedTeams(event.getEventId());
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
            List<SignupPersonal> signups = approvedIndividuals(event.getEventId());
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
        boolean proportional = Boolean.TRUE.equals(medals.getProportionalMedals());
        List<RankItemVO> eligible = list.stream().filter(row -> eligibleForOverallMedal(row, proportional)).toList();
        var counts = ExternalBoardAwardStandings.medalCounts(proportional, eligible.size(),
                medals.getGold(), medals.getSilver(), medals.getBronze());
        Map<Long, String> awarded = ExternalBoardAwardStandings.allocateMedals(eligible, true, counts);
        eligible.forEach(row -> row.setMedal(awarded.get(row.getItemId())));
    }

    private static boolean eligibleForOverallMedal(RankItemVO row, boolean proportional) {
        return !Boolean.TRUE.equals(row.getIsStar()) && (!proportional || Boolean.TRUE.equals(row.getHasSubmission()));
    }

    private static Map<String, Object> resolverMedalConfig(ExternalBoardConfigDTO.MedalConfig medals, List<RankItemVO> rows) {
        boolean proportional = Boolean.TRUE.equals(medals.getProportionalMedals());
        long eligibleCount = proportional ? rows.stream().filter(row -> eligibleForOverallMedal(row, true)).count() : 0;
        var counts = ExternalBoardAwardStandings.medalCounts(proportional, eligibleCount,
                medals.getGold(), medals.getSilver(), medals.getBronze());
        return Map.of("gold", counts.gold(), "silver", counts.silver(), "bronze", counts.bronze(),
                "proportionalMedals", proportional);
    }

    private static void assignScoredStandings(List<RankItemVO> rows) {
        List<BoardVO.AwardStanding> standings = ExternalBoardAwardStandings.scoredCohort(rows);
        for (int i = 0; i < rows.size(); i++) {
            rows.get(i).setRank(standings.get(i).rank());
            rows.get(i).setMedal(standings.get(i).medal());
        }
    }

    private List<RankItemVO> assignLanqiaoGroups(List<RankItemVO> allList) {
        Map<String, List<RankItemVO>> groups = allList.stream().collect(Collectors.groupingBy(item -> item.getGroup() != null ? item.getGroup() : "Default"));

        List<RankItemVO> result = new ArrayList<>();

        for (List<RankItemVO> groupList : groups.values()) {
            groupList.sort(SCORED_STANDING_ORDER);
            assignScoredStandings(groupList);
            result.addAll(groupList);
        }

        result.sort(SCORED_STANDING_ORDER);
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

        Map<String, SignupAccount> signupAccounts = approvedSignupAccounts(boardId, event);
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
            SignupAccount signup = signupAccounts.get(cleanAccount);
            Long userId = signup == null ? null : signup.userId();
            Long signupTeamId = signup == null ? null : signup.signupTeamId();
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
            if (submitTime == null) submitTime = LocalDateTime.now(CONTEST_ZONE);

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
