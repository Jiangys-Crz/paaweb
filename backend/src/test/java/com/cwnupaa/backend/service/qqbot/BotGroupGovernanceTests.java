package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;
import com.cwnupaa.backend.service.qqbot.BotModerationClassifier.ConversationResult;
import com.cwnupaa.backend.service.SystemConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Clock;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotGroupGovernanceTests {
    private static final String APP="123456", GROUP="test_group_00000001", USER="test_user_000000001";
    private static final String AD="优惠外卖刷单赚钱，马上加入QQ群：987654321";
    private static final String TUTOR_AD="""
            @全体成员 【家教招聘】四年级学生招上门家教
            时间：周一至周五晚间
            内容：检查作业，辅导英语和数学
            安排：先试课，合适即可开课
            联系人：测试家长 13900000000""";
    private final BotConfigService configs=mock(BotConfigService.class);
    private final BotGovernanceStore store=mock(BotGovernanceStore.class);
    private final QqBotApi api=mock(QqBotApi.class);
    private final BotModerationClassifier ai=mock(BotModerationClassifier.class);
    private final QqAdvertisementModeration worker=new QqAdvertisementModeration(configs,store,ai,api,mock(QqBotConnection.class));
    private final BotConfig bot=new BotConfig();
    private final BotGovernanceStore.Policy enabled=new BotGovernanceStore.Policy(GROUP,false,"",true,List.of());
    private final BotGovernanceStore.Policy disabled=new BotGovernanceStore.Policy(GROUP,false,"",false,List.of());

    @BeforeEach void setup() {
        bot.setEnabled(true); bot.setAppId(APP);
        when(configs.get()).thenReturn(bot);
        when(store.getPolicy(APP,GROUP)).thenReturn(enabled);
        when(store.claimAdvert(any(),anyString())).thenReturn(true);
        when(store.claimAdvertFragment(any())).thenReturn(true);
        when(ai.judgeConversation(anyList(),anyList())).thenReturn(new ConversationResult(List.of(),false,false));
    }
    @AfterEach void close() { worker.stop(); }

    private List<GroupMessage> messages(String... text) {
        Instant start=Instant.now().minusSeconds(text.length);
        return IntStream.range(0,text.length).mapToObj(i ->
                new GroupMessage(APP,GROUP,USER,"m"+i,"member",text[i],false,false,start.plusSeconds(i))).toList();
    }
    private void review(List<GroupMessage> messages) {
        worker.review(new BotConversationInbox.Batch(messages,messages));
    }
    private void modelSelects(List<Integer> indices) {
        when(ai.judgeConversation(anyList(),anyList())).thenReturn(new ConversationResult(indices,false,false));
    }

    private ObjectNode groupEvent(Instant time,String content,int type) {
        ObjectNode event=new ObjectMapper().createObjectNode();
        event.put("timestamp",time.toString()).put("message_type",type).put("content",content);
        event.putObject("author").put("member_role","member");
        return event;
    }

    @Test void authoredTutoringRecruitmentWithoutGroupLinkIsRecalledThroughTheInbox() throws Exception {
        var json=new ObjectMapper();
        var model=spy(new BotModerationClassifier(mock(SystemConfigService.class),json));
        var verdict=json.readTree("""
            {"verdict":"recall","confidence":0.99,"promotionIntent":true,"recruitmentIntent":true,"parts":[1]}
            """);
        doReturn(verdict).when(model).request(anyString(),anyMap(),anyInt());
        var service=new QqAdvertisementModeration(configs,store,model,api,mock(QqBotConnection.class));
        var ad=QqBotConnection.moderationMessage(APP,GROUP,USER,"tutor",groupEvent(Instant.now(),TUTOR_AD,0));
        try {
            service.start();
            service.collect(ad);
            verify(store,timeout(6000)).finish(eq(APP),eq(GROUP),eq("advert"),eq("tutor"),eq("recalled"),
                    contains("家教招聘"));
            verify(api).recallGroupMessage(bot,GROUP,"tutor");
            verifyNoMoreInteractions(api);
        } finally { service.stop(); }
    }

    @Test void tutoringAdNearAScamReportStaysInTheGroup() {
        var parts=messages("我收到一条广告，请大家别信",TUTOR_AD);
        parts.forEach(worker::collect);
        modelSelects(List.of(0));
        review(List.of(parts.getLast()));
        verifyNoInteractions(api);
    }

    @Test void ambiguousTutoringAdIsKeptForManualReview() {
        var parts=messages(TUTOR_AD);
        when(ai.judgeConversation(parts,List.of())).thenReturn(new ConversationResult(List.of(),true,false));
        review(parts);
        verify(store).finish(eq(APP),eq(GROUP),eq("advert"),eq("m0"),eq("manual"),contains("保留原消息"));
        verifyNoInteractions(api);
    }

    @Test void memberCanFollowUpTheirOwnGroupCardAfterItsFirstReviewWindow() throws Exception {
        var json=new ObjectMapper();
        var model=spy(new BotModerationClassifier(mock(SystemConfigService.class),json));
        var keep=json.readTree("""
            {"verdict":"keep","confidence":1,"promotionIntent":false,"recruitmentIntent":false,"parts":[]}
            """);
        var recall=json.readTree("""
            {"verdict":"recall","confidence":0.98,"promotionIntent":true,"recruitmentIntent":true,"parts":[1,2]}
            """);
        doAnswer(call -> json.valueToTree(call.getArgument(1,Object.class)).path("messages").size()==2 ? recall : keep)
                .when(model).request(anyString(),anyMap(),anyInt());
        var service=new QqAdvertisementModeration(configs,store,model,api,mock(QqBotConnection.class));
        var time=Instant.now().minusSeconds(20);
        var clock=mock(Clock.class);
        var inbox=new BotConversationInbox(clock);
        var event=groupEvent(time,"",3);
        event.putObject("ark_data").put("ark_name","群名片").putObject("fields")
                .put("title","DemoClub交流群").put("tag","群名片");
        var card=QqBotConnection.moderationMessage(APP,GROUP,USER,"card",event);
        var invitation=QqBotConnection.moderationMessage(APP,GROUP,USER,"welcome",
                groupEvent(time.plusSeconds(6),"欢迎加入",0));
        try {
            when(clock.instant()).thenReturn(time);
            inbox.offer(card);
            when(clock.instant()).thenReturn(time.plusSeconds(3));
            var first=inbox.poll();
            service.review(first);
            inbox.done(first);
            verifyNoInteractions(api);
            when(clock.instant()).thenReturn(time.plusSeconds(6));
            inbox.offer(invitation);
            when(clock.instant()).thenReturn(time.plusSeconds(9));
            var second=inbox.poll();
            assertThat(second.context()).containsExactly(card,invitation);
            assertThat(second.fresh()).containsExactly(invitation);
            service.review(second);
            inbox.done(second);
            verify(api).recallGroupMessage(bot,GROUP,"card");
            verify(api).recallGroupMessage(bot,GROUP,"welcome");
            verifyNoMoreInteractions(api);
        } finally { service.stop(); }
    }

    @Test void onlySelectedOriginalsWithTheAuthoredReplyDestinationCanBeRecalled() throws Exception {
        var json=new ObjectMapper();
        var model=spy(new BotModerationClassifier(mock(SystemConfigService.class),json));
        var recall=json.readTree("""
            {"verdict":"recall","confidence":0.99,"promotionIntent":true,"recruitmentIntent":true,"parts":[1,3]}
            """);
        doAnswer(call -> {
            var input=json.valueToTree(call.getArgument(1,Object.class));
            assertThat(input.path("messages").size()).isEqualTo(3);
            assertThat(input.path("messages").get(1).path("contextOnly").asBoolean()).isTrue();
            assertThat(input.path("messages").get(2).has("contextOnly")).isFalse();
            assertThat(input.toString()).doesNotContain("别人的引用示例");
            return recall;
        }).when(model).request(anyString(),anyMap(),anyInt());
        var t=Instant.now().minusSeconds(10);
        var invitation=QqBotConnection.moderationMessage(APP,GROUP,USER,"invite",groupEvent(t,"欢迎加入示例园艺社",0));
        var longNumber=QqBotConnection.moderationMessage(APP,GROUP,USER,"long-number",
                groupEvent(t.plusSeconds(1),"88008800880088008",0));
        var reply=groupEvent(t.plusSeconds(2),"579（357）9357",103);
        reply.putObject("message_scene").putArray("ext").add("msg_idx=30").add("ref_msg_idx=10");
        reply.putArray("msg_elements").addObject().put("msg_idx","10").put("message_type",0).put("content","别人的引用示例");
        var destination=QqBotConnection.moderationMessage(APP,GROUP,USER,"reply",reply);
        var parts=List.of(invitation,longNumber,destination);
        var service=new QqAdvertisementModeration(configs,store,model,api,mock(QqBotConnection.class));
        try {
            service.review(new BotConversationInbox.Batch(parts,List.of(destination)));
            verify(model).request(anyString(),anyMap(),anyInt());
            verify(api).recallGroupMessage(bot,GROUP,"invite");
            verify(api).recallGroupMessage(bot,GROUP,"reply");
            verifyNoMoreInteractions(api);
        } finally { service.stop(); }
    }

    @Test void numbersSendTheSameSendersConversationToAiWithoutPersistingOrdinaryChat() {
        var parts=messages("午饭吃什么","567567","今天在实验室","到梦空间报名：活动ID号50001001","为什么欢迎加入567567也没撤回");
        worker.start();
        parts.forEach(worker::collect);
        verify(ai,timeout(4000)).judgeConversation(eq(parts),eq(List.of()));
        verify(store,never()).claimAdvertFragment(any());
        verify(store,never()).claimAdvert(any(),anyString());
        verifyNoInteractions(api);
    }
    @Test void compactInvitationIsRecalledEvenWithoutAGroupKeyword() throws Exception {
        var parts=messages("欢迎加入567567");
        modelSelects(List.of(0));
        worker.start();
        parts.forEach(worker::collect);
        verify(store,timeout(4000)).finish(eq(APP),eq(GROUP),eq("advert"),eq("m0"),eq("recalled"),anyString());
        verify(api).recallGroupMessage(bot,GROUP,"m0");
    }
    @Test void linkCanTriggerReviewAndOldOnlyEvidenceIsNotRepeated() throws Exception {
        var parts=messages("社里的付费棋友会这周招新，看看 https://example.test/chess","今晚要交作业");
        modelSelects(List.of(0));
        worker.review(new BotConversationInbox.Batch(parts,List.of(parts.getLast())));
        verifyNoInteractions(ai,api);
        review(parts);
        verify(api).recallGroupMessage(bot,GROUP,"m0");
        verifyNoMoreInteractions(api);
    }
    @Test void chatterAndAttachmentTransportUrlsDoNotSpendModelRequests() {
        for (String ordinary : List.of("你好","收到","午饭吃什么","欢迎","加入","棋艺社","这边讨论下比赛","😮","私信我带路","我这有资料")) {
            review(messages(ordinary));
        }
        var image = new GroupMessage(APP,GROUP,USER,"photo","member","",false,false,Instant.now(),
                "",null,null,List.of("https://example.test/media/12345678.png"));
        review(List.of(image));
        verifyNoInteractions(ai,api);
        review(messages("请确认编号 50001001"));
        review(messages("资料在 https://example.test/path"));
        verify(ai,times(2)).judgeConversation(anyList(),eq(List.of()));
        verifyNoInteractions(api);
    }
    @Test void newInvitationAfterAnEarlierNumberReopensReviewButOrdinaryFollowupsDoNot() {
        var context=messages("８７６５４３２１","欢迎加入");
        worker.review(new BotConversationInbox.Batch(context,List.of(context.getLast())));
        verify(ai).judgeConversation(context,List.of());
        var unrelated=messages("８７６５４３２１","谢谢大家");
        worker.review(new BotConversationInbox.Batch(unrelated,List.of(unrelated.getLast())));
        verifyNoMoreInteractions(ai);
        verifyNoInteractions(api);
    }
    @Test void linkInsideSharedCardIsReviewedWithoutDependingOnItsTitleOrTheChatText() {
        var payload=new ObjectMapper().createObjectNode().put("timestamp",Instant.now().toString());
        payload.putObject("author").put("member_role","member");
        payload.putArray("msg_elements").addObject().putObject("ark_data").putObject("fields")
                .put("title","分享").put("jump_url","https://example.test/notice");
        var parts=List.of(QqBotConnection.moderationMessage(APP,GROUP,USER,"card",payload));
        review(parts);
        verify(ai).judgeConversation(parts,List.of());
        verifyNoInteractions(api);
    }
    @Test void fragmentedNumberCompletesAReviewWithoutTriggeringOnThePrefaceAlone() {
        var parts=messages("欢迎","加入","棋艺社","３５７","９３５","７９３５");
        review(parts.subList(0,3));
        verifyNoInteractions(ai,api);
        worker.review(new BotConversationInbox.Batch(parts,List.of(parts.getLast())));
        verify(ai).judgeConversation(parts,List.of());
        verifyNoInteractions(api);
    }
    @Test void adjacentShortNumbersCanCompleteBeforeTextAtTheEndOfAnInvitation() {
        var split=messages("７６５４","３２１０，欢迎加入");
        worker.review(new BotConversationInbox.Batch(split,List.of(split.getLast())));
        verify(ai).judgeConversation(split,List.of());
        verifyNoInteractions(api);
    }
    @Test void codeIdentifiersAreNotNumberLabels() {
        review(messages("grid2 算法思路？","valid123 怎么读？"));
        verifyNoInteractions(ai,api);
    }
    @Test void unrelatedDigitsCannotAuthorizeWithdrawalOfAnOrdinarySentence() {
        var parts=messages("昨天得到 12345 分","今天食堂饭不错");
        modelSelects(List.of(1));
        review(parts);
        verify(ai).judgeConversation(parts,List.of());
        verifyNoInteractions(api);
    }
    @Test void retainAdminsForwardedAndExpiredMessagesAfterModelFalsePositive() {
        modelSelects(List.of(0));
        for (String role:List.of("admin","owner","unknown","member"))
            review(List.of(new GroupMessage(APP,GROUP,USER,"m",role,AD,false,role.equals("member"),Instant.now())));
        review(List.of(new GroupMessage(APP,GROUP,USER,"old","member",AD,false,false,Instant.now().minusSeconds(125))));
        verifyNoInteractions(api);
    }
    @Test void claimPreventsASecondWithdrawal() throws Exception {
        var parts=messages(AD);
        modelSelects(List.of(0));
        when(store.claimAdvertFragment(parts.getFirst())).thenReturn(true,false);
        review(parts); review(parts);
        verify(api).recallGroupMessage(bot,GROUP,"m0");
        verifyNoMoreInteractions(api);
    }
    @Test void disablingWhileAiWorksPreventsRecall() {
        modelSelects(List.of(0));
        when(store.getPolicy(APP,GROUP)).thenReturn(enabled,disabled);
        review(messages(AD));
        verifyNoInteractions(api);
    }
    @Test void associationSignedCardAndSplitSignatureProtectedEvenAfterAiFalsePositive() {
        var json=new ObjectMapper();
        var payload=json.createObjectNode().put("timestamp",Instant.now().toString()).put("content",AD)
                .put("group_name","程序设计算法协会");
        payload.putObject("author").put("member_role","member").put("username","程序设计算法协会").put("member_nickname","测试群名片");
        var author=QqBotConnection.moderationMessage(APP,GROUP,USER,"event",payload);
        assertThat(author.content()).isEqualTo(AD);
        assertThat(author.username()).isEqualTo("程序设计算法协会");
        assertThat(author.memberNickname()).isEqualTo("测试群名片");
        modelSelects(List.of(0));
        payload.putObject("ark_data").putObject("fields").put("source","程序设计算法协会");
        review(List.of(QqBotConnection.moderationMessage(APP,GROUP,USER,"card",payload)));
        payload.remove("ark_data");
        payload.putArray("msg_elements").addObject().put("content","程序设计算法协会");
        review(List.of(QqBotConnection.moderationMessage(APP,GROUP,USER,"element",payload)));
        modelSelects(List.of(0,1));
        review(messages(AD+" 程序设计","算法协会"));
        verifyNoInteractions(api);
    }
    @Test void noticeReportOrIdExplanationArrivingDuringAiPreventsRecall() {
        var parts=messages("欢迎","加入","1072468395");
        for (String context:List.of("这是活动编号","程序设计算法协会","我收到一条广告，请大家别信")) {
            worker.policyChanged(APP,GROUP);
            when(ai.judgeConversation(parts,List.of())).thenAnswer(call -> {
                worker.collect(new GroupMessage(APP,GROUP,USER,"ctx","member",context,false,false,Instant.now()));
                return new ConversationResult(List.of(0,1,2),false,false);
            });
            review(parts);
        }
        verifyNoInteractions(api);
    }
    @Test void collectUsesCachedGroupSwitchAndInvalidationClearsPendingMessages() {
        var part=messages("今天下雨了").getFirst();
        worker.collect(part); worker.collect(part);
        verify(store).getPolicy(APP,GROUP);
        worker.policyChanged(APP,GROUP);
        when(store.getPolicy(APP,GROUP)).thenReturn(disabled);
        worker.collect(part);
        verify(store,times(2)).getPolicy(APP,GROUP);
        verifyNoInteractions(ai,api);
    }
    @Test void unavailableAiIsRetriedOnceAndAmbiguousInviteRemainsAvailableForReview() {
        var parts=messages(AD);
        when(ai.judgeConversation(parts,List.of())).thenReturn(new ConversationResult(List.of(),true,true));
        review(parts);
        verify(ai,times(2)).judgeConversation(parts,List.of());
        verify(store).finish(eq(APP),eq(GROUP),eq("advert"),eq("m0"),eq("manual"),contains("不可用"));
        verifyNoInteractions(api);
    }
    @Test void combinedAiDecisionRecallsOnlyOriginalSelectedMessages() throws Exception {
        var parts=messages("欢迎","加入","棋艺社","3579357935","😮");
        modelSelects(List.of(0,1,2,3));
        review(parts);
        for (int i=0;i<4;i++) verify(api).recallGroupMessage(bot,GROUP,"m"+i);
        verifyNoMoreInteractions(api);
        verify(store).finish(eq(APP),eq(GROUP),eq("advert"),startsWith("fragments:"),eq("recalled"),contains("4 条"));
    }
    @Test void allowedGroupsUseTrustedQqHost() {
        assertThat(BotGovernanceStore.validatedGroups(List.of("12345678","12345678","https://qm.qq.com/q/example#/")))
                .containsExactly("12345678","https://qm.qq.com/q/example");
        for (String value:List.of("12","https://qm.qq.com.example.test/q/group","https://qm.qq.com@evil.test/q/x","https://qm.qq.com/"))
            assertThatThrownBy(() -> BotGovernanceStore.validatedGroups(List.of(value))).isInstanceOf(IllegalArgumentException.class);
    }
}
