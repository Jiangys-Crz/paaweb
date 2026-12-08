package com.cwnupaa.backend.service.qqbot;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.ExternalBoardService;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Strict, non-executable command grammar. Only public website data and two Hydro read APIs are exposed. */
@Service
public class BotQueryService {
    private static final String WEBSITE = com.cwnupaa.backend.utils.DeploymentUrls.site();
    private static final int PUSH_BYTES = QqMessageText.MAX_BYTES - QqMessageText.byteLength(QqBotApi.EVERYONE_PREFIX);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter COUNTDOWN_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm[:ss]");
    private static final String ONLINE_HEADING = "协会 OJ 线上赛提醒\n比赛名称：";
    private static final Pattern ONLINE_ANNOUNCEMENT = Pattern.compile(Pattern.quote(ONLINE_HEADING)
            + "([^\n]*)\n比赛时间：(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}(?::\\d{2})?) 至 ([^\n]*)"
            + "\n开始倒计时：[^\n]*\n报名链接：(https?://[a-zA-Z0-9.-]+(?::[0-9]+)?(?:/[a-zA-Z0-9_-]+)*/contest/[A-Za-z0-9_-]{1,100})");
    private static final Comparator<LocalDateTime> NEWEST_FIRST = Comparator.nullsLast(Comparator.reverseOrder());
    private static final Pattern LIST_COMMAND = Pattern.compile("^/(offline|training|online|notice|news|publicity|board)(?:[ \t]+(-?[0-9]+))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern USER_COMMAND = Pattern.compile("^/(ojrating|rating|tracker)[ \t]+([A-Za-z0-9_][A-Za-z0-9_.-]{0,63})$", Pattern.CASE_INSENSITIVE);
    private static final String HELP = "协会机器人指令（时间均为北京时间）\n"
            + "/help　查看全部指令\n"
            + "/offline　查询近期线下赛\n"
            + "/online　查询近期线上赛\n"
            + "/training　查询近期培训\n"
            + "/notice　查看最近 5 条通知\n"
            + "/news　查看最近 5 条新闻\n"
            + "/publicity　查看最近 5 条公示\n"
            + "/board　查看最近 5 条公开外榜\n"
            + "/Rating 官网用户名　查询官网校内线下赛 Rating 资料卡\n"
            + "/OJRating 官网用户名　查询协会 OJ Rating 资料卡\n"
            + "/tracker 官网用户名　查询五个平台解题资料卡\n"
            + "列表可带页码，如 /online 2。用户名请填写官网账号。";

    private final EventMapper events;
    private final TrainingMapper trainings;
    private final TrainingTeacherMapper teachers;
    private final NoticeMapper notices;
    private final ExternalBoardMapper boards;
    private final ExternalBoardService publicBoardList;
    private final OjRecentContestMapper recent;
    private final OjPlatformMapper platforms;
    private final UserMapper users;
    private final OjPracticeRecordMapper practice;
    private final RatingCompositionMapper ratings;
    private final HydroBotClient hydro;
    private final BotCardRenderer renderer;

    public BotQueryService(EventMapper events, TrainingMapper trainings, TrainingTeacherMapper teachers,
                           NoticeMapper notices, ExternalBoardMapper boards, ExternalBoardService publicBoardList, OjRecentContestMapper recent,
                           OjPlatformMapper platforms, UserMapper users, OjPracticeRecordMapper practice,
                           RatingCompositionMapper ratings, HydroBotClient hydro, BotCardRenderer renderer) {
        this.events = events; this.trainings = trainings; this.teachers = teachers; this.notices = notices;
        this.boards = boards; this.publicBoardList = publicBoardList; this.recent = recent; this.platforms = platforms; this.users = users;
        this.practice = practice; this.ratings = ratings; this.hydro = hydro; this.renderer = renderer;
    }

    /** Check whether the message attempts a slash command, including invalid commands that need help. */
    public boolean recognized(String command) {
        return command != null && command.stripLeading().startsWith("/");
    }

    public BotReply reply(String command) {
        if (command == null || command.length() > 256) return text(HELP);
        String normalized = command.strip();
        // No multiline payloads, CQ escapes, JSON commands, prompt interpretation or fuzzy username lookup.
        if (normalized.indexOf('\n') >= 0 || normalized.indexOf('\r') >= 0 || normalized.indexOf('[') >= 0) return text(HELP);
        if ("/help".equalsIgnoreCase(normalized)) return text(HELP);
        Matcher list = LIST_COMMAND.matcher(normalized);
        if (list.matches()) return text(listReply(list.group(1).toLowerCase(Locale.ROOT), pageNumber(list.group(2)), LocalDateTime.now(ZONE)));
        Matcher match = USER_COMMAND.matcher(normalized);
        if (!match.matches()) return text(HELP);
        String account = match.group(2);
        // An exact equality with a bound parameter cannot become an SQL selector or privileged operation.
        Users user = users.selectOne(new QueryWrapper<Users>().eq("user_account", account).last("LIMIT 1"));
        if (user == null || !account.equals(user.getUserAccount())) return text("未找到该官网账号。请使用 /" + match.group(1).toLowerCase(Locale.ROOT) + " 官网用户名，用户名须完全一致。");
        if ("rating".equalsIgnoreCase(match.group(1))) {
            return new BotReply("官网校内线下赛 Rating · " + safe(user.getUserAccount()),
                    renderer.siteRating(user, ratings.selectById(user.getUserId())));
        }
        if ("ojrating".equalsIgnoreCase(match.group(1))) {
            try { return new BotReply("协会 OJ Rating · " + safe(user.getUserAccount()), renderer.rating(user, hydro.profile(user.getEmail()))); }
            catch (HydroBotClient.HydroUnavailableException e) { return text(e.getMessage()); }
        }
        Map<Long, Set<String>> solved = new HashMap<>();
        for (OjPracticeRecord row : practice.selectList(new QueryWrapper<OjPracticeRecord>().eq("user_id", user.getUserId()))) {
            if (row.getSourceId() == null || row.getSourceId() < 1 || row.getSourceId() > 5 || row.getProblemId() == null) continue;
            solved.computeIfAbsent(row.getSourceId(), ignored -> new HashSet<>()).add(row.getProblemId());
        }
        Map<Long, Long> counts = new LinkedHashMap<>();
        for (long source = 1; source <= 5; source++) counts.put(source, (long) solved.getOrDefault(source, Set.of()).size());
        return new BotReply("CP Tracker · " + safe(user.getUserAccount()), renderer.tracker(user, counts));
    }

    private String listReply(String key, int page, LocalDateTime now) {
        String command = "/" + key;
        if (page < 1) return "页码从 1 开始。发送 " + command + " 查看第 1 页。";
        return switch (key) {
            case "offline" -> QqMessageText.page(command, "近期线下赛", offlineEntries(now), page);
            case "training" -> QqMessageText.page(command, "近期培训", trainingEntries(now), page);
            case "online" -> online(now, page);
            case "board" -> QqMessageText.page(command, "最近公开外榜", recentBoards(), page);
            case "notice", "news", "publicity" -> notices(key, now, page);
            default -> HELP;
        };
    }

    private static int pageNumber(String value) {
        if (value == null) return 1;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return value.startsWith("-") ? 0 : Integer.MAX_VALUE;
        }
    }

    /** Stable per-event keys allow the delivery layer to persist deduplication separately for every group. */
    public List<BotPush> pushes(LocalDateTime now) {
        List<BotPush> result = new ArrayList<>();
        for (Event event : unfinishedEvents(now, new QueryWrapper<Event>().orderByAsc("event_start").last("LIMIT 100")).toList()) {
            if (event.getSignupStart() != null) result.add(new BotPush("offline:" + event.getEventId() + ":" + event.getSignupStart(),
                    "offline", event.getSignupStart().minusDays(1), eventAnnouncement(event)));
        }
        for (Training training : unfinishedTrainings(now, new QueryWrapper<Training>().orderByAsc("train_start").last("LIMIT 100")).toList()) {
            if (training.getSignupStart() != null) result.add(new BotPush("training:" + training.getTrainId() + ":" + training.getSignupStart(),
                    "training", training.getSignupStart().minusDays(1), trainingAnnouncement(training)));
        }
        result.addAll(boardAnnouncements(now));
        // Only the Hydro system-domain API participates in pushes. Third-party contests never do.
        try {
            for (HydroBotClient.HydroContest contest : hydro.contests()) {
                if (!contest.beginAt().isAfter(now)) continue;
                String announcement = onlineAnnouncement(contest, now);
                for (int hours : List.of(24, 3)) {
                    result.add(new BotPush("online:" + contest.id() + ":" + contest.beginAt() + ":" + hours, "online",
                            contest.beginAt().minusHours(hours), announcement));
                }
            }
        } catch (HydroBotClient.HydroUnavailableException ignored) { /* Local notifications remain available during Hydro outages. */ }
        return result;
    }

    private List<String> offlineEntries(LocalDateTime now) {
        return unfinishedEvents(now, new QueryWrapper<>())
                .sorted(Comparator.comparingInt((Event e) -> signupOrder(now, e.getSignupStart(), e.getSignupEnd(), e.getEventStart()))
                        .thenComparing(Event::getSignupStart, NEWEST_FIRST)
                        .thenComparing(Event::getEventId, Comparator.reverseOrder()))
                .limit(100).map(this::eventText).toList();
    }

    private List<String> trainingEntries(LocalDateTime now) {
        return unfinishedTrainings(now, new QueryWrapper<>())
                .sorted(Comparator.comparingInt((Training t) -> signupOrder(now, t.getSignupStart(), t.getSignupEnd(), t.getTrainStart()))
                        .thenComparing(Training::getSignupStart, NEWEST_FIRST)
                        .thenComparing(Training::getTrainId, Comparator.reverseOrder()))
                .limit(100).map(this::trainingText).toList();
    }

    private Stream<Event> unfinishedEvents(LocalDateTime now, QueryWrapper<Event> query) {
        return events.selectList(query.eq("status", 1).ge("event_end", now)).stream()
                .filter(e -> Integer.valueOf(1).equals(e.getStatus()) && e.getEventEnd() != null && !e.getEventEnd().isBefore(now));
    }

    private Stream<Training> unfinishedTrainings(LocalDateTime now, QueryWrapper<Training> query) {
        // Training has no draft state in the website: every saved training is publicly listed.
        return trainings.selectList(query.ge("train_end", now)).stream()
                .filter(t -> t.getTrainEnd() != null && !t.getTrainEnd().isBefore(now));
    }

    private static int signupOrder(LocalDateTime now, LocalDateTime opens, LocalDateTime closes, LocalDateTime starts) {
        // The public training and signup pages group by phase before preserving their API's order.
        if (opens != null && now.isBefore(opens)) return 2;
        if (closes != null && now.isBefore(closes)) return 1;
        if (starts != null && now.isBefore(starts)) return 3;
        return 4;
    }

    private List<BotPush> boardAnnouncements(LocalDateTime now) {
        var upcoming = boards.selectList(new QueryWrapper<ExternalBoard>().eq("is_external_open", true).orderByDesc("board_id").last("LIMIT 100"))
                .stream().filter(b -> Boolean.TRUE.equals(b.getExternalOpen()) && b.getActualStartTime() != null
                        && b.getActualStartTime().isAfter(now)).sorted(Comparator.comparing(ExternalBoard::getBoardId).reversed()).toList();
        var eventIds = upcoming.stream().map(ExternalBoard::getEventId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Event> parents = eventIds.isEmpty() ? Map.of() : events.selectList(new QueryWrapper<Event>()
                        .select("event_id", "name").eq("status", 1).in("event_id", eventIds)).stream()
                .collect(Collectors.toMap(Event::getEventId, event -> event));
        List<BotPush> result = new ArrayList<>();
        for (ExternalBoard board : upcoming) {
            String title = board.getName();
            if (board.getEventId() != null) {
                Event parent = parents.get(board.getEventId());
                if (parent == null) continue; // The public website excludes boards attached to unpublished or removed events.
                String eventName = parent.getName();
                if (eventName != null && !eventName.isBlank()) {
                    title = title == null || title.isBlank() || title.strip().equals(eventName.strip())
                            ? eventName.strip() : eventName.strip() + " - " + title.strip();
                }
            }
            String body = fitAnnouncement("", cleanText(title), " - 外榜链接：" + WEBSITE + "/contest/board/" + board.getBoardId());
            result.add(new BotPush("board:" + board.getBoardId() + ":" + board.getActualStartTime(), "board",
                    board.getActualStartTime().minusMinutes(10), body));
        }
        return result;
    }

    private List<String> recentBoards() {
        return publicBoardList.listPublicBoards("latest", null, 1, 5).boards().stream()
                .map(board -> boardText(board.getBoardId(), board.getName(),
                        board.getActualStartTime() != null ? board.getActualStartTime() : board.getEventStart(),
                        board.getActualEndTime() != null ? board.getActualEndTime() : board.getEventEnd())).toList();
    }

    private String notices(String type, LocalDateTime now, int page) {
        String title = switch (type) { case "news" -> "新闻"; case "publicity" -> "公示"; default -> "通知"; };
        List<Notice> rows = notices.selectList(new QueryWrapper<Notice>().eq("type", type).le("create_time", now)
                .orderByDesc("create_time", "info_id").last("LIMIT 5"));
        List<String> entries = rows.stream().filter(n -> type.equals(n.getType()) && n.getCreateTime() != null && !n.getCreateTime().isAfter(now))
                .limit(5).map(n -> safe(n.getTitle()) + "\n发布时间：" + at(n.getCreateTime()) + "\n发布者："
                        + safe(n.getPublisherName()) + "\n链接：" + WEBSITE + "/" + type + "/" + n.getInfoId()).toList();
        return QqMessageText.page("/" + type, "最近" + title, entries, page);
    }

    private String eventText(Event event) {
        return safe(event.getName()) + "\n比赛类型：" + safe(event.getType()) + (Integer.valueOf(1).equals(event.getIsTeam()) ? "（团队赛）" : "（个人赛）")
                + "\n报名时间：" + range(event.getSignupStart(), event.getSignupEnd()) + "\n比赛时间：" + range(event.getEventStart(), event.getEventEnd())
                + "\n报名上限：" + limit(event.getMaxSignup(), Integer.valueOf(1).equals(event.getIsTeam()) ? "队" : "人")
                + "\n比赛链接：" + WEBSITE + "/contest/signup/" + event.getEventId();
    }

    private String eventAnnouncement(Event event) {
        boolean team = Integer.valueOf(1).equals(event.getIsTeam());
        String details = "\n比赛类型：" + safe(event.getType()) + (team ? "（团队赛）" : "（个人赛）")
                + "\n报名时间：" + range(event.getSignupStart(), event.getSignupEnd())
                + "\n比赛时间：" + range(event.getEventStart(), event.getEventEnd())
                + "\n报名上限：" + limit(event.getMaxSignup(), team ? "队" : "人")
                + "\n报名链接：" + WEBSITE + "/contest/signup/" + event.getEventId();
        return fitAnnouncement("线下赛报名提醒（明日开始报名）\n比赛名称：", cleanText(event.getName()), details);
    }

    private String trainingText(Training training) {
        return safe(training.getName()) + "\n主讲人：" + teacherNames(training)
                + "\n报名时间：" + range(training.getSignupStart(), training.getSignupEnd())
                + "\n培训时间：" + range(training.getTrainStart(), training.getTrainEnd()) + "\n报名上限：" + limit(training.getMaxCount(), "人")
                + "\n报名链接：" + WEBSITE + "/training/" + training.getTrainId();
    }

    private String trainingAnnouncement(Training training) {
        String heading = "培训报名提醒（明日开始报名）\n培训名称：" + safe(training.getName()) + "\n讲师：";
        String details = "\n报名时间：" + range(training.getSignupStart(), training.getSignupEnd())
                + "\n培训时间：" + range(training.getTrainStart(), training.getTrainEnd())
                + "\n报名链接：" + WEBSITE + "/training/" + training.getTrainId();
        return fitAnnouncement(heading, teacherNames(training), details);
    }

    private String teacherNames(Training training) {
        List<Long> ids = new ArrayList<>(teachers.selectList(new QueryWrapper<TrainingTeacher>().eq("train_id", training.getTrainId()).orderByAsc("sort_order"))
                .stream().map(TrainingTeacher::getTeacherId).filter(Objects::nonNull).distinct().toList());
        if (ids.isEmpty() && training.getTeacherId() != null) ids.add(training.getTeacherId());
        String names = ids.stream().map(users::selectById).filter(Objects::nonNull)
                .map(u -> safe(u.getRealName() == null || u.getRealName().isBlank() ? u.getUserName() : u.getRealName())).collect(Collectors.joining("、"));
        return names.isEmpty() ? "待公布" : names;
    }

    private String boardText(Long boardId, String name, LocalDateTime start, LocalDateTime end) {
        return safe(name) + "\n比赛时间：" + range(start, end) + "\n外榜链接：" + WEBSITE + "/contest/board/" + boardId;
    }

    private String online(LocalDateTime now, int page) {
        List<TimedText> entries = new ArrayList<>();
        String title = "近期线上赛";
        try {
            hydro.contests().stream().filter(c -> !c.endAt().isBefore(now))
                    .forEach(c -> entries.add(new TimedText(c.beginAt(), null, c.id(), hydroText(c))));
        } catch (HydroBotClient.HydroUnavailableException e) {
            title += " · " + abbreviate(safe(e.getMessage()), 150);
        }
        Map<Long, String> names = new HashMap<>();
        for (OjPlatform source : platforms.selectList(null)) {
            String supported = platform(source.getOjName());
            if (supported != null) names.put(source.getOjId(), supported);
        }
        List<OjRecentContest> tracked = names.isEmpty() ? List.of() : recent.selectList(new QueryWrapper<OjRecentContest>()
                .in("source_id", names.keySet()).and(q -> q.ge("contests_starttime", now).or().ge("contests_endtime", now)));
        for (OjRecentContest contest : tracked) {
            String platform = names.get(contest.getSourceId());
            if (platform == null || contest.getContestsStarttime() == null || (contest.getContestsStarttime().isBefore(now)
                    && (contest.getContestsEndtime() == null || contest.getContestsEndtime().isBefore(now)))) continue;
            if (contest.getContestsStarttime().isAfter(now) && ((contest.getRegistrationStart() != null && contest.getRegistrationStart().isAfter(now))
                    || (contest.getRegistrationEnd() != null && contest.getRegistrationEnd().isBefore(now)))) continue;
            String link = publicContestUrl(contest.getUrl(), platform);
            entries.add(new TimedText(contest.getContestsStarttime(), contest.getUpcomingContestsId(), contest.getContestsId(),
                    "平台：" + platform + "\n" + safe(contest.getContestsName())
                    + "\n开始时间：" + at(contest.getContestsStarttime()) + "\n结束时间：" + (contest.getContestsEndtime() == null ? "平台未提供，请查看报名链接" : at(contest.getContestsEndtime()))
                    + "\n报名时间：" + (contest.getRegistrationStart() == null && contest.getRegistrationEnd() == null ? "平台未提供，请查看报名链接"
                    : range(contest.getRegistrationStart(), contest.getRegistrationEnd())) + "\n报名链接：" + link));
        }
        List<String> ordered = entries.stream().sorted(Comparator.comparing(TimedText::time)
                .thenComparing(TimedText::trackerId, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(TimedText::contestId, Comparator.nullsLast(Comparator.naturalOrder())))
                .limit(30).map(TimedText::text).toList();
        return QqMessageText.page("/online", title, ordered, page);
    }

    private String hydroText(HydroBotClient.HydroContest contest) {
        return "平台：协会 OJ\n" + safe(contest.title()) + "\n开始时间：" + at(contest.beginAt()) + "\n结束时间：" + at(contest.endAt())
                + "\n报名时间：" + (contest.registrationStart() == null ? "开放报名" : at(contest.registrationStart())) + " 至 " + at(contest.registrationEnd())
                + "\n报名链接：" + contest.url();
    }

    private String onlineAnnouncement(HydroBotClient.HydroContest contest, LocalDateTime now) {
        String start = contest.beginAt().getSecond() == 0 ? at(contest.beginAt()) : contest.beginAt().format(COUNTDOWN_TIME);
        return formatOnlineAnnouncement(cleanText(contest.title()), start, at(contest.endAt()), contest.url(),
                Duration.between(now, contest.beginAt()));
    }

    static String refreshOnlineCountdown(String text, LocalDateTime now) {
        if (text == null) return null;
        String mention = text.startsWith(QqBotApi.EVERYONE_PREFIX) ? QqBotApi.EVERYONE_PREFIX : "";
        Matcher fields = ONLINE_ANNOUNCEMENT.matcher(text.substring(mention.length()));
        if (!fields.matches()) return text; // Preserve persisted notifications written before the structured template.
        try {
            LocalDateTime start = LocalDateTime.parse(fields.group(2), COUNTDOWN_TIME);
            return mention + formatOnlineAnnouncement(fields.group(1), fields.group(2), fields.group(3), fields.group(4),
                    Duration.between(now, start));
        } catch (java.time.format.DateTimeParseException ignored) {
            return text;
        }
    }

    private static String formatOnlineAnnouncement(String title, String start, String end, String link, Duration remaining) {
        String countdown = remaining.isNegative() || remaining.isZero() ? "已开赛" : remaining.toMinutes() == 0 ? "不足1分钟" :
                (remaining.toDays() > 0 ? remaining.toDays() + "天" : "")
                + (remaining.toHoursPart() > 0 ? remaining.toHoursPart() + "小时" : "")
                + (remaining.toMinutesPart() > 0 ? remaining.toMinutesPart() + "分钟" : "");
        String details = "\n比赛时间：" + start + " 至 " + end + "\n开始倒计时：" + countdown + "\n报名链接：" + link;
        return fitAnnouncement(ONLINE_HEADING, title, details);
    }

    private static String fitAnnouncement(String heading, String field, String details) {
        int room = PUSH_BYTES - QqMessageText.byteLength(heading) - QqMessageText.byteLength(details);
        return heading + abbreviate(field, room) + details;
    }

    private static String platform(String source) {
        if (source == null) return null;
        return switch (source.toLowerCase(Locale.ROOT).replace(" ", "")) {
            case "codeforces", "cf" -> "CodeForces";
            case "atcoder" -> "AtCoder";
            case "nowcoder", "牛客" -> "牛客";
            default -> null;
        };
    }

    private static String publicContestUrl(String value, String platform) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            String allowed = switch (platform) { case "CodeForces" -> "codeforces.com"; case "AtCoder" -> "atcoder.jp"; default -> "nowcoder.com"; };
            // Leave space for the contest title, dates, registration details and page navigation.
            if ("https".equals(uri.getScheme()) && uri.getUserInfo() == null && host != null && QqMessageText.byteLength(value) <= QqMessageText.MAX_BYTES - 600
                    && (host.equals(allowed) || host.endsWith("." + allowed))) return value;
        } catch (Exception ignored) { }
        return switch (platform) { case "CodeForces" -> "https://codeforces.com/contests"; case "AtCoder" -> "https://atcoder.jp/contests/"; default -> "https://ac.nowcoder.com/acm/contest/vip-index"; };
    }

    private static String range(LocalDateTime start, LocalDateTime end) { return at(start) + " 至 " + at(end); }
    private static String at(LocalDateTime time) { return time == null ? "待公布" : time.format(TIME); }
    private static String limit(Integer number, String unit) { return number == null || number <= 0 ? "不限" : number + unit; }
    private static String cleanText(String value) {
        if (value == null || value.isBlank()) return "待公布";
        return value.replaceAll("[\\p{Cntrl}\\p{Cs}\\u202A-\\u202E\\u2066-\\u2069]", " ").replace('[', '【').replace(']', '】');
    }
    static String safe(String value) {
        String text = cleanText(value);
        if (text.length() <= 200) return text;
        int end = Character.isHighSurrogate(text.charAt(199)) ? 199 : 200;
        return text.substring(0, end) + "…";
    }
    private static String abbreviate(String value, int maxBytes) {
        return QqMessageText.byteLength(value) <= maxBytes ? value : QqMessageText.prefix(value, maxBytes - 3) + "…";
    }
    private static BotReply text(String value) { return new BotReply(value, null); }
    private record TimedText(LocalDateTime time, Long trackerId, String contestId, String text) {}
    public record BotReply(String text, byte[] image) {}
    public record BotPush(String key, String category, LocalDateTime dueAt, String text) {}
}
