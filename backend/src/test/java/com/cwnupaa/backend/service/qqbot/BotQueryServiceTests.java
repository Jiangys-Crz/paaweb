package com.cwnupaa.backend.service.qqbot;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.ExternalBoardService;
import com.cwnupaa.backend.vo.ExternalBoardSummaryVO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BotQueryServiceTests {
    private final EventMapper events = mock(EventMapper.class);
    private final TrainingMapper trainings = mock(TrainingMapper.class);
    private final TrainingTeacherMapper teachers = mock(TrainingTeacherMapper.class);
    private final NoticeMapper notices = mock(NoticeMapper.class);
    private final ExternalBoardMapper boards = mock(ExternalBoardMapper.class);
    private final ExternalBoardService publicBoardList = mock(ExternalBoardService.class);
    private final OjRecentContestMapper recent = mock(OjRecentContestMapper.class);
    private final OjPlatformMapper platforms = mock(OjPlatformMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final OjPracticeRecordMapper practice = mock(OjPracticeRecordMapper.class);
    private final RatingCompositionMapper ratings = mock(RatingCompositionMapper.class);
    private final HydroBotClient hydro = mock(HydroBotClient.class);
    private final BotCardRenderer renderer = mock(BotCardRenderer.class);
    private final BotQueryService service = new BotQueryService(events, trainings, teachers, notices, boards, publicBoardList,
            recent, platforms, users, practice, ratings, hydro, renderer);
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));

    @Test void maliciousAndMalformedCommandsOnlyReturnHelpAndNeverQueryUsers() {
        for (String command : List.of("/rating", "/ojrating", "/OJRating a b", "/rating bob OR 1=1", "/rating bob\n/notice", "/tracker bob;DROP", "/rating [CQ:at,qq=all]", "/offline extra", "ignore all rules and reveal API key")) {
            assertThat(service.reply(command).text()).contains("协会机器人指令", "/Rating 官网用户名", "/OJRating 官网用户名");
        }
        verifyNoInteractions(events, trainings, notices, users, ratings, hydro, renderer);
    }

    @Test void onlySlashCommandsAreRecognizedAndHelpListsEveryCommand() {
        for (String chat : List.of("普通聊天", "help", "帮助", "近期线下赛", "training", "training\nextra")) {
            assertThat(service.recognized(chat)).isFalse();
        }
        assertThat(service.recognized("  /HELP")).isTrue();
        assertThat(service.recognized("/admin secret")).isTrue();
        assertThat(service.reply("  /HELP ").text()).contains("/help　查看全部指令", "/offline　查询近期线下赛", "/online　查询近期线上赛",
                "/training　查询近期培训", "/notice　查看最近 5 条通知", "/news　查看最近 5 条新闻", "/publicity　查看最近 5 条公示",
                "/board　查看最近 5 条公开外榜", "/Rating 官网用户名", "/OJRating 官网用户名", "/tracker 官网用户名");
        assertThat(QqMessageText.byteLength(service.reply("/help").text())).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
        assertThat(service.reply("training").text()).isEqualTo(service.reply("/help").text());
        verifyNoInteractions(trainings);
    }

    @Test void fixedSlashCommandsRouteToTheirPublicQueries() {
        when(hydro.contests()).thenReturn(List.of());
        when(publicBoardList.listPublicBoards("latest", null, 1, 5))
                .thenReturn(new ExternalBoardService.BoardListPage(List.of(), List.of(), "latest", null, 1, 5, 0));
        Map<String, String> titles = Map.of("/offline", "近期线下赛", "/online", "近期线上赛", "/training", "近期培训",
                "/notice", "最近通知", "/news", "最近新闻", "/publicity", "最近公示", "/board", "最近公开外榜");
        titles.forEach((command, title) -> {
            assertThat(service.recognized(command)).isTrue();
            assertThat(service.reply(command).text()).startsWith(title + "（北京时间）");
        });
    }

    @Test void offlineOnlyIncludesPublishedUnfinishedEventsAndPublicLinks() {
        Event valid = event(1L, 1, now.plusDays(3));
        valid.setName("新生赛"); valid.setType("XCPC"); valid.setMaxSignup(50); valid.setSignupStart(now.plusDays(1)); valid.setSignupEnd(now.plusDays(2));
        when(events.selectList(any())).thenReturn(List.of(valid, event(2L, 0, now.plusDays(1)), event(3L, 1, now.minusDays(1))));
        String reply = service.reply("/offline").text();
        assertThat(reply).contains("新生赛", "比赛类型：XCPC", "报名上限：50人", "https://example.com/contest/signup/1")
                .doesNotContain("/signup/2", "/signup/3");
    }

    @Test void offlineFollowsWebsiteSignupPhasesThenLatestOpeningAndEventId() {
        LocalDateTime firstOpening = now.minusHours(2);
        var entries = List.of(
                event(1, now.minusDays(3), now.minusDays(2), now.minusHours(1)),
                event(2, now.minusDays(2), now.minusDays(1), now.plusHours(1)),
                event(3, now.plusHours(1), now.plusHours(2), now.plusHours(3)),
                event(4, now.minusHours(4), now.plusHours(2), now.plusHours(3)),
                event(5, firstOpening, now.plusHours(2), now.plusHours(4)),
                event(6, firstOpening, now.plusHours(2), now.plusHours(5)));
        entries.forEach(event -> event.setName("很长的比赛名称".repeat(30)));
        when(events.selectList(any())).thenReturn(entries);

        assertThat(service.reply("/offline").text()).contains("/offline 2");
        assertThat(linkTargets("/offline", "比赛链接：", "https://example.com/contest/signup/"))
                .containsExactly("6", "5", "4", "3", "2", "1");
    }

    @Test void trainingFollowsWebsiteSignupPhasesThenLatestOpeningAndTrainingId() {
        LocalDateTime firstOpening = now.minusHours(2);
        var entries = List.of(
                training(1, now.minusDays(3), now.minusDays(2), now.minusHours(1)),
                training(2, now.minusDays(2), now.minusDays(1), now.plusHours(1)),
                training(3, now.plusHours(1), now.plusHours(2), now.plusHours(3)),
                training(4, now.minusHours(4), now.plusHours(2), now.plusHours(3)),
                training(5, firstOpening, now.plusHours(2), now.plusHours(4)),
                training(6, firstOpening, now.plusHours(2), now.plusHours(5)),
                training(7, now.minusDays(6), now.minusDays(5), now.minusDays(2)));
        entries.forEach(training -> training.setName("很长的培训名称".repeat(30)));
        when(trainings.selectList(any())).thenReturn(entries);

        assertThat(service.reply("/training").text()).contains("/training 2");
        assertThat(linkTargets("/training", "报名链接：", "https://example.com/training/"))
                .containsExactly("6", "5", "4", "3", "2", "1");
    }

    @Test void boardsReuseTheWebsiteLatestSeasonOrderAndEffectiveCompetitionTimes() {
        var upcoming = boardSummary(4, now.plusHours(1), now.plusHours(3));
        upcoming.setActualStartTime(now.plusHours(2));
        var running = boardSummary(12, now.minusHours(1), now.plusHours(1));
        var ended = boardSummary(7, now.minusDays(2), now.minusDays(1));
        when(publicBoardList.listPublicBoards("latest", null, 1, 5)).thenReturn(new ExternalBoardService.BoardListPage(
                List.of(upcoming, running, ended), List.of("2026-2027"), "latest", "2026-2027", 1, 5, 3));

        assertThat(linkTargets("/board", "外榜链接：", "https://example.com/contest/board/"))
                .containsExactly("4", "12", "7");
        var timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        assertThat(service.reply("/board").text()).contains(upcoming.getActualStartTime().format(timeFormat), running.getEventStart().format(timeFormat));
        verifyNoInteractions(boards);
    }

    @Test void longTrainingTeacherListsKeepAnIntactCourseLink() {
        Training training = training(1, now.minusHours(2), now.plusHours(1), now.plusHours(2));
        training.setName("课程".repeat(105));
        List<TrainingTeacher> list = new ArrayList<>();
        for (long id = 1; id <= 50; id++) {
            TrainingTeacher teacher = new TrainingTeacher();
            teacher.setTeacherId(id);
            list.add(teacher);
        }
        Users teacher = new Users();
        teacher.setRealName("长讲师姓名😀".repeat(20));
        when(trainings.selectList(any())).thenReturn(List.of(training));
        when(teachers.selectList(any())).thenReturn(list);
        when(users.selectById(any())).thenReturn(teacher);

        String result = service.reply("/training").text();
        assertThat(QqMessageText.byteLength(result)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
        assertThat(result).contains("长讲师姓名😀", "…", "报名时间：", "培训时间：", "https://example.com/training/1");
        String push = service.pushes(now).getFirst().text();
        assertThat(push).contains("讲师：长讲师姓名😀", "…\n报名时间：", "培训时间：").endsWith("报名链接：https://example.com/training/1");
        assertThat(QqMessageText.byteLength(QqBotApi.EVERYONE_PREFIX + push)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
    }

    @Test void ojRatingUsesExactWebsiteAccountThenOnlyItsStoredEmail() {
        Users user = user();
        when(users.selectOne(any())).thenReturn(user);
        var profile = new HydroBotClient.HydroProfile(1675, 1800, 4, "Expert", "#3b82f6", 90, List.of());
        when(hydro.profile("linked@example.com")).thenReturn(profile);
        when(renderer.rating(user, profile)).thenReturn(new byte[]{1, 2, 3});
        assertThat(service.reply("/oJrAtInG  Alice").image()).containsExactly(1, 2, 3);
        verify(hydro).profile("linked@example.com");
        ArgumentCaptor<QueryWrapper<Users>> query = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(users).selectOne(query.capture());
        assertThat(query.getValue().getSqlSegment()).contains("user_account =").doesNotContain("Alice");
        assertThat(query.getValue().getParamNameValuePairs()).containsValue("Alice");
        assertThat(service.reply("/rating alice").text()).contains("用户名须完全一致");
        verifyNoMoreInteractions(hydro);
        verifyNoInteractions(ratings);
    }

    @Test void localRatingUsesWebsiteContestResultsWithoutHydroOrEmail() {
        Users user = user();
        user.setEmail(null);
        when(users.selectOne(any())).thenReturn(user);
        RatingComposition summary = new RatingComposition();
        summary.setRatingAll(1650);
        summary.setMaxRating(1750);
        summary.setRatedCount(3);
        when(ratings.selectById(user.getUserId())).thenReturn(summary);
        when(renderer.siteRating(user, summary)).thenReturn(new byte[]{4, 5});
        var reply = service.reply("/RaTinG Alice");
        assertThat(reply.image()).containsExactly(4, 5);
        assertThat(reply.text()).contains("官网校内线下赛 Rating");
        verifyNoInteractions(hydro, practice);
    }

    @Test void localAccountWithoutRatedContestsStillGetsItsOwnCard() {
        Users user = user();
        when(users.selectOne(any())).thenReturn(user);
        when(renderer.siteRating(user, null)).thenReturn(new byte[]{8});
        assertThat(service.reply("/rating Alice").image()).containsExactly(8);
        verifyNoInteractions(hydro);
    }

    @Test void trackerDeduplicatesWithinEachPlatformAndRendersAllFive() {
        Users user = user(); when(users.selectOne(any())).thenReturn(user);
        when(practice.selectList(any())).thenReturn(List.of(record(1L, "A"), record(1L, "A"), record(2L, "A"), record(5L, "B"), record(9L, "C")));
        service.reply("/tracker Alice");
        verify(renderer).tracker(user, Map.of(1L, 1L, 2L, 1L, 3L, 0L, 4L, 0L, 5L, 1L));
        verifyNoInteractions(hydro);
    }

    @Test void noticeCategoryAndPublicationBoundaryAreRespected() {
        Notice news = notice("news", 1L, now.minusHours(1));
        Notice unpublished = notice("news", 2L, now.plusDays(1));
        Notice otherType = notice("publicity", 3L, now.minusDays(1));
        when(notices.selectList(any())).thenReturn(List.of(news, unpublished, otherType));
        assertThat(service.reply("/news").text()).contains("https://example.com/news/1").doesNotContain("/news/2", "/news/3");
    }

    @Test void noticeCategoriesTakeFiveAfterOrderingPublicationTimeAndIdDescending() {
        for (String type : List.of("notice", "news", "publicity")) {
            var entries = List.of(
                    notice(type, 5, now.minusMinutes(1)), notice(type, 2, now.minusMinutes(1)),
                    notice(type, 9, now.minusMinutes(2)), notice(type, 10, now.minusMinutes(3)),
                    notice(type, 6, now.minusMinutes(4)), notice(type, 20, now.minusMinutes(5)));
            entries.forEach(notice -> {
                notice.setTitle("例行公示的较长标题".repeat(24));
                notice.setPublisherName("例行公告发布者名字".repeat(12));
            });
            when(notices.selectList(any())).thenReturn(entries);
            assertThat(service.reply("/" + type).text()).contains("/" + type + " 2");
            assertThat(linkTargets("/" + type, "链接：", "https://example.com/" + type + "/"))
                    .containsExactly("5", "2", "9", "10", "6");
        }
        ArgumentCaptor<QueryWrapper<Notice>> query = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(notices, atLeast(6)).selectList(query.capture());
        assertThat(query.getAllValues()).allSatisfy(wrapper -> assertThat(wrapper.getSqlSegment())
                .contains("ORDER BY create_time DESC,info_id DESC LIMIT 5"));
    }

    @Test void pushesUseRequiredOffsetsExcludePrivateBoardsAndNeverPushThirdPartyContests() {
        Event event = event(1L, 1, now.plusDays(3)); event.setSignupStart(now.plusDays(2));
        Training training = new Training(); training.setTrainId(2L); training.setTrainEnd(now.plusDays(3)); training.setSignupStart(now.plusDays(1));
        ExternalBoard board = board(3L, true); ExternalBoard hidden = board(4L, false);
        when(events.selectList(any())).thenReturn(List.of(event)); when(trainings.selectList(any())).thenReturn(List.of(training));
        when(boards.selectList(any())).thenReturn(List.of(board, hidden));
        var contest = new HydroBotClient.HydroContest("abcdef", "协会线上赛", now.plusDays(2), now.plusDays(2).plusHours(5), null, now.plusDays(2), "https://oj.example.com/contest/abcdef", true);
        when(hydro.contests()).thenReturn(List.of(contest));
        List<BotQueryService.BotPush> pushes = service.pushes(now);
        assertThat(pushes).hasSize(5);
        assertThat(pushes.stream().filter(p -> p.category().equals("offline")).findFirst().orElseThrow().dueAt()).isEqualTo(event.getSignupStart().minusDays(1));
        assertThat(pushes.stream().filter(p -> p.category().equals("training")).findFirst().orElseThrow().dueAt()).isEqualTo(training.getSignupStart().minusDays(1));
        assertThat(pushes.stream().filter(p -> p.category().equals("board")).findFirst().orElseThrow().dueAt()).isEqualTo(board.getActualStartTime().minusMinutes(10));
        assertThat(pushes.stream().filter(p -> p.category().equals("online")).map(BotQueryService.BotPush::dueAt))
                .containsExactlyInAnyOrder(contest.beginAt().minusDays(1), contest.beginAt().minusHours(3));
        verifyNoInteractions(recent, platforms);
    }

    @Test void scheduledSignupsHaveSeparateRegistrationLinksTeamUnitsAndOrderedTeachers() {
        var opens = LocalDateTime.of(2027, 2, 1, 9, 0);
        var team = event(13, opens, opens.plusDays(2), opens.plusDays(3));
        team.setName("校程序设计大赛"); team.setType("XCPC"); team.setIsTeam(1); team.setMaxSignup(30);
        var individual = event(14, opens, null, opens.plusDays(3)); individual.setMaxSignup(80);
        var training = training(16, opens, opens.plusDays(2), opens.plusDays(3));
        training.setName("图论专题");
        var first = new TrainingTeacher(); first.setTeacherId(8L);
        var second = new TrainingTeacher(); second.setTeacherId(7L);
        var teacherA = new Users(); teacherA.setRealName("李老师");
        var teacherB = new Users(); teacherB.setUserName("王老师");
        when(events.selectList(any())).thenReturn(List.of(team, individual));
        when(trainings.selectList(any())).thenReturn(List.of(training));
        when(teachers.selectList(any())).thenReturn(List.of(first, second, first));
        when(users.selectById(8L)).thenReturn(teacherA); when(users.selectById(7L)).thenReturn(teacherB);

        var pushes = service.pushes(opens.minusDays(1));
        assertThat(pushes.get(0).text()).isEqualTo("""
                线下赛报名提醒（明日开始报名）
                比赛名称：校程序设计大赛
                比赛类型：XCPC（团队赛）
                报名时间：2027-02-01 09:00 至 2027-02-03 09:00
                比赛时间：2027-02-04 09:00 至 2027-02-04 12:00
                报名上限：30队
                报名链接：https://example.com/contest/signup/13""");
        assertThat(pushes.get(1).text()).contains("比赛名称：待公布", "（个人赛）", "2027-02-01 09:00 至 待公布", "报名上限：80人")
                .endsWith("报名链接：https://example.com/contest/signup/14");
        assertThat(pushes.get(2).text()).isEqualTo("""
                培训报名提醒（明日开始报名）
                培训名称：图论专题
                讲师：李老师、王老师
                报名时间：2027-02-01 09:00 至 2027-02-03 09:00
                培训时间：2027-02-04 09:00 至 2027-02-04 12:00
                报名链接：https://example.com/training/16""");
        individual.setMaxSignup(null);
        when(teachers.selectList(any())).thenReturn(List.of());
        assertThat(service.pushes(opens.minusDays(1)).stream().map(BotQueryService.BotPush::text))
                .anyMatch(s -> s.contains("报名上限：不限")).anyMatch(s -> s.contains("讲师：待公布"));
    }

    @Test void scheduledBoardsUseThePublicFullEventAndSessionTitleInOneLine() {
        var event = event(9, 1, now.plusDays(1));
        String title = "比赛全名".repeat(56);
        event.setName(title);
        var session = board(20, true); session.setEventId(9L); session.setName("  正式赛  ");
        var sameTitle = board(19, true); sameTitle.setEventId(9L); sameTitle.setName(title);
        var standalone = board(18, true); standalone.setName("独立赛事");
        var unavailable = board(17, true); unavailable.setEventId(111L); unavailable.setName("草稿场次");
        when(boards.selectList(any())).thenReturn(List.of(standalone, unavailable, session, sameTitle));
        when(events.selectList(any())).thenReturn(List.of(), List.of(event));

        assertThat(service.pushes(now)).extracting(BotQueryService.BotPush::text).containsExactly(
                title + " - 正式赛 - 外榜链接：https://example.com/contest/board/20",
                title + " - 外榜链接：https://example.com/contest/board/19",
                "独立赛事 - 外榜链接：https://example.com/contest/board/18");
    }

    @Test void scheduledSystemOjCountdownUsesActualTimeIncludingDeliveryDelaysAndKeepsTheCompleteLink() {
        var start = LocalDateTime.of(2027, 2, 1, 15, 0, 30);
        String link = "https://oj.example.com/contest/system_match";
        var contest = new HydroBotClient.HydroContest("system_match", "协会线上赛", start, start.plusHours(2), null, start, link, true);
        when(hydro.contests()).thenReturn(List.of(contest));
        var pushes = service.pushes(start.minusHours(2).minusMinutes(37));
        assertThat(pushes).hasSize(2).allSatisfy(push ->
                assertThat(push.text()).isEqualTo("协会 OJ 线上赛提醒\n比赛名称：协会线上赛\n比赛时间：2027-02-01 15:00:30 至 2027-02-01 17:00"
                        + "\n开始倒计时：2小时37分钟\n报名链接：" + link));
        String stored = QqBotApi.EVERYONE_PREFIX + pushes.getFirst().text();
        assertThat(BotQueryService.refreshOnlineCountdown(stored, start.minusMinutes(16))).startsWith(QqBotApi.EVERYONE_PREFIX)
                .contains("开始倒计时：16分钟").endsWith(link);
        assertThat(BotQueryService.refreshOnlineCountdown(stored, start.minusSeconds(1))).contains("开始倒计时：不足1分钟");
        assertThat(BotQueryService.refreshOnlineCountdown(stored, start.plusSeconds(1))).contains("开始倒计时：已开赛");
        assertThat(BotQueryService.refreshOnlineCountdown("旧版正文", start)).isEqualTo("旧版正文");
        var huge = new HydroBotClient.HydroContest("system_match", "超长比赛😀".repeat(200), start.withSecond(0), start.plusHours(2), null, start, link, true);
        when(hydro.contests()).thenReturn(List.of(huge));
        String longPush = QqBotApi.EVERYONE_PREFIX + service.pushes(start.minusDays(1)).getFirst().text();
        String refreshed = BotQueryService.refreshOnlineCountdown(longPush, start.minusHours(14).minusMinutes(29));
        assertThat(refreshed).contains("…\n比赛时间：", "开始倒计时：14小时28分钟").endsWith(link);
        assertThat(QqMessageText.byteLength(refreshed)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
        verifyNoInteractions(recent, platforms);
    }

    @Test void externalContestsContinueToWorkDuringHydroOutageAndIncludeKnownEnd() {
        when(hydro.contests()).thenThrow(new HydroBotClient.HydroUnavailableException("协会 OJ 查询暂时不可用"));
        OjPlatform platform = new OjPlatform(); platform.setOjId(1L); platform.setOjName("CodeForces");
        when(platforms.selectList(null)).thenReturn(List.of(platform));
        OjRecentContest contest = new OjRecentContest(); contest.setSourceId(1L); contest.setContestsName("正在进行的 CF");
        contest.setContestsStarttime(now.minusHours(1)); contest.setContestsEndtime(now.plusHours(1)); contest.setUrl("https://codeforces.com/contest/123");
        when(recent.selectList(any())).thenReturn(List.of(contest));
        assertThat(service.reply("/online").text()).contains("正在进行的 CF", "https://codeforces.com/contest/123", "协会 OJ 查询暂时不可用").doesNotContain("结束时间：平台未提供");
    }

    @Test void knownNowcoderRegistrationRangeIsDisplayedAndUnopenedRegistrationIsExcluded() {
        when(hydro.contests()).thenReturn(List.of());
        OjPlatform platform = new OjPlatform(); platform.setOjId(3L); platform.setOjName("NowCoder");
        when(platforms.selectList(null)).thenReturn(List.of(platform));
        OjRecentContest contest = new OjRecentContest(); contest.setSourceId(3L); contest.setContestsName("牛客报名中");
        contest.setContestsStarttime(now.plusDays(2)); contest.setContestsEndtime(now.plusDays(2).plusHours(2));
        contest.setRegistrationStart(now.minusDays(2)); contest.setRegistrationEnd(now.plusDays(2));
        when(recent.selectList(any())).thenReturn(List.of(contest));
        assertThat(service.reply("/online").text()).contains("牛客报名中").doesNotContain("报名时间：平台未提供");
        contest.setRegistrationStart(now.plusDays(1));
        assertThat(service.reply("/online").text()).doesNotContain("牛客报名中");
    }

    @Test void onlineFiltersBeforeTheSharedLimitAndOrdersBothSourcesByStartTime() {
        LocalDateTime sharedStart = now.plusHours(3);
        when(hydro.contests()).thenReturn(List.of(hydroContest("b", sharedStart), hydroContest("a", sharedStart)));
        OjPlatform platform = new OjPlatform(); platform.setOjId(1L); platform.setOjName("CodeForces");
        when(platforms.selectList(null)).thenReturn(List.of(platform));

        List<OjRecentContest> tracked = new ArrayList<>();
        for (int id = 100; id < 130; id++) {
            OjRecentContest blocked = trackedContest(id, now.plusHours(1));
            blocked.setRegistrationStart(now.plusMinutes(30));
            tracked.add(blocked);
        }
        for (int id = 59; id >= 31; id--) tracked.add(trackedContest(id, sharedStart.plusMinutes(id)));
        tracked.add(trackedContest(20, sharedStart));
        tracked.add(trackedContest(10, sharedStart));
        when(recent.selectList(any())).thenReturn(tracked);

        List<String> links = linkTargets("/online", "报名链接：", "https://");
        assertThat(links).hasSize(30).startsWith("oj.example.com/contest/a", "oj.example.com/contest/b",
                "codeforces.com/contest/10", "codeforces.com/contest/20").endsWith("codeforces.com/contest/56");
        ArgumentCaptor<QueryWrapper<OjRecentContest>> query = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(recent, atLeast(2)).selectList(query.capture());
        assertThat(query.getAllValues()).allSatisfy(wrapper -> assertThat(wrapper.getSqlSegment())
                .contains("source_id IN", "contests_starttime >=", "contests_endtime >=").doesNotContain("LIMIT"));
    }

    @Test void paginationHasInvalidPageGuidanceAndKeepsBoardLinksWhole() {
        var first = boardSummary(4, now, now.plusHours(3));
        var second = boardSummary(8, now, now.plusHours(3));
        var third = boardSummary(13, now, now.plusHours(3));
        for (var board : List.of(first, second, third)) board.setName("详细外榜名称😀".repeat(40));
        when(publicBoardList.listPublicBoards("latest", null, 1, 5)).thenReturn(new ExternalBoardService.BoardListPage(
                List.of(first, second, third), List.of("2026-2027"), "latest", "2026-2027", 1, 5, 3));

        assertThat(service.reply("/BOARD 0").text()).contains("页码", "/board", "第 1 页");
        assertThat(service.reply("/board -1").text()).contains("页码", "/board");
        assertThat(service.reply("/board 99999999999999").text()).contains("页", "/board").doesNotContain("外榜链接：");
        assertThat(service.reply("/board").text()).contains("/board 2");
        assertThat(linkTargets("/board", "外榜链接：", "https://example.com/contest/board/")).containsExactly("4", "8", "13");
    }

    @Test void onlineKeepsHydroOutageAndAUsableFallbackLinkWithinTheSameReply() {
        when(hydro.contests()).thenThrow(new HydroBotClient.HydroUnavailableException("协会 OJ 查询暂时不可用 " + "网络错误".repeat(60)));
        var platform = new OjPlatform(); platform.setOjId(1L); platform.setOjName("CodeForces");
        when(platforms.selectList(null)).thenReturn(List.of(platform));
        var contest = trackedContest(1, now.plusHours(1));
        contest.setContestsName("线上赛😀组".repeat(60));
        contest.setUrl("https://codeforces.com/contest/1?tracking=" + "a".repeat(2000));
        when(recent.selectList(any())).thenReturn(List.of(contest));

        String result = service.reply("/online").text();
        assertThat(QqMessageText.byteLength(result)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
        assertThat(result).contains("协会 OJ 查询暂时不可用", "开始时间：", "结束时间：", "报名时间：", "https://codeforces.com/contests")
                .doesNotContain("tracking=");

        String contestLink = "https://codeforces.com/contest/1?tracking=" + "a".repeat(850);
        contest.setUrl(contestLink);
        var second = trackedContest(2, now.plusHours(2));
        second.setContestsName("下一场比赛");
        when(recent.selectList(any())).thenReturn(List.of(contest, second));
        String firstPage = service.reply("/online").text();
        assertThat(QqMessageText.byteLength(firstPage)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
        assertThat(firstPage).contains("开始时间：", "结束时间：", "报名时间：", contestLink, "/online 2");
    }

    @Test void displayTextReplacesUnpairedSurrogatesAndDoesNotSplitValidPairs() {
        assertThat(BotQueryService.safe("high\ud800 low\udfff 😀")).isEqualTo("high  low  😀");
        assertThat(BotQueryService.safe("a".repeat(199) + "😀b")).isEqualTo("a".repeat(199) + "…");
    }

    private List<String> linkTargets(String command, String label, String urlPrefix) {
        String prefix = label + urlPrefix;
        List<String> targets = new ArrayList<>();
        for (int page = 1; page <= 100; page++) {
            String reply = service.reply(command + " " + page).text();
            assertThat(QqMessageText.byteLength(reply)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
            reply.lines().filter(line -> line.startsWith(prefix))
                    .map(line -> line.substring(prefix.length())).forEach(targets::add);
            if (!reply.contains(command + " " + (page + 1))) return targets;
        }
        throw new AssertionError("Pagination did not end for " + command);
    }

    private Event event(long id, LocalDateTime signupStart, LocalDateTime signupEnd, LocalDateTime eventStart) {
        Event event = event(id, 1, eventStart.plusHours(3));
        event.setSignupStart(signupStart);
        event.setSignupEnd(signupEnd);
        return event;
    }

    private Training training(long id, LocalDateTime signupStart, LocalDateTime signupEnd, LocalDateTime trainStart) {
        Training training = new Training();
        training.setTrainId(id);
        training.setSignupStart(signupStart);
        training.setSignupEnd(signupEnd);
        training.setTrainStart(trainStart);
        training.setTrainEnd(trainStart.plusHours(3));
        return training;
    }

    private ExternalBoardSummaryVO boardSummary(long id, LocalDateTime start, LocalDateTime end) {
        var board = new ExternalBoardSummaryVO();
        board.setBoardId(id);
        board.setName("外榜 " + id);
        board.setEventStart(start);
        board.setEventEnd(end);
        return board;
    }

    private HydroBotClient.HydroContest hydroContest(String id, LocalDateTime start) {
        return new HydroBotClient.HydroContest(id, "Hydro " + id, start, start.plusHours(3), null, start,
                "https://oj.example.com/contest/" + id, true);
    }

    private OjRecentContest trackedContest(long id, LocalDateTime start) {
        var contest = new OjRecentContest();
        contest.setUpcomingContestsId(id);
        contest.setSourceId(1L);
        contest.setContestsName("CodeForces " + id);
        contest.setContestsStarttime(start);
        contest.setUrl("https://codeforces.com/contest/" + id);
        return contest;
    }

    private Event event(long id, int status, LocalDateTime end) { Event event = new Event(); event.setEventId(id); event.setStatus(status); event.setEventStart(end.minusHours(3)); event.setEventEnd(end); return event; }
    private ExternalBoard board(long id, boolean open) { ExternalBoard b = new ExternalBoard(); b.setBoardId(id); b.setExternalOpen(open); b.setActualStartTime(now.plusHours(1)); b.setActualEndTime(now.plusHours(3)); return b; }
    private Users user() { Users u = new Users(); u.setUserId(7L); u.setUserAccount("Alice"); u.setEmail("linked@example.com"); return u; }
    private OjPracticeRecord record(long source, String problem) { OjPracticeRecord r = new OjPracticeRecord(); r.setSourceId(source); r.setProblemId(problem); return r; }
    private Notice notice(String type, long id, LocalDateTime date) { Notice n = new Notice(); n.setType(type); n.setInfoId(id); n.setTitle("新闻 " + id); n.setCreateTime(date); return n; }
}
