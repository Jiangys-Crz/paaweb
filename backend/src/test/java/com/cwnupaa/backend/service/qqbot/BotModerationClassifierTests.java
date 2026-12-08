package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.SystemConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class BotModerationClassifierTests {
    private final ObjectMapper json = new ObjectMapper();
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final BotModerationClassifier classifier = new BotModerationClassifier(config,json);

    private QqBotConnection.GroupMessage post(String content, String role, boolean forwarded, String invite) {
        return new QqBotConnection.GroupMessage("123","group","user","message",role,content,!invite.isEmpty(),forwarded,Instant.now(),invite);
    }

    @Test void associationAnnouncementsAndUntrustedRolesNeverReachAi() {
        String announcement = """
                程序设计算法协会：面向新生的练习课已在到梦空间发布。
                活动ID号:50001001，报名时间为3月2日上午，活动时间为3月5日下午。按签到名单发放学时。
                """;
        for (String text : List.of(announcement,"活动ID号:50001001","学号:2099000001","群号：50001001 是我们去年讨论的那个吗？","下周比赛时间11:30")) {
            assertThat(classifier.reviewAdvertisement(post(text,"member",false,""), List.of())).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
        }
        String invite = "加群抽大奖！欢迎加入校外推广群，QQ群：87654321";
        for (String role : List.of("admin","owner","unknown")) {
            assertThat(classifier.reviewAdvertisement(post(invite,role,false,""),List.of())).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
        }
        assertThat(classifier.reviewAdvertisement(post(invite,"member",true,""),List.of())).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
        verifyNoInteractions(config);
    }

    @Test void completeAssociationSignatureAlwaysPreservesTextAndQqInviteCardsWithoutAi() throws Exception {
        var model = spy(classifier);
        doReturn(json.readTree(intents("true","true"))).when(model).request(anyString(),anyMap(),anyInt());
        String ad = "欢迎加入外部推广群，QQ群：12345678 ";
        String link = "https://qm.qq.com/q/synthetic";
        for (String signed : List.of("程序设计算法协会", "程序 设计\n算法协会", "程序\u3000设计\u200b算法协\ufeff会",
                "程序设计\u2060算法协\ufe0f会", "程序设计\u00a0算法协会")) {
            assertThat(BotModerationClassifier.associationNotice(ad+signed)).as(signed).isTrue();
            for (List<String> allowed : List.of(List.<String>of(),List.of(link))) {
                var message = post(ad+signed, "member", false, link);
                assertThat(BotModerationClassifier.adCandidate(message,allowed)).isFalse();
                assertThat(model.reviewAdvertisement(message,allowed)).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
            }
        }
        var cardData = json.readTree("""
                {"timestamp":"2026-12-02T05:00:00Z","author":{"member_role":"member"},
                 "ark_data":{"ark_name":"群名片","fields":{"title":"程序设计算法协会","desc":"欢迎加入外部推广群","jump_url":"https://qm.qq.com/q/synthetic"}}}
                """);
        var card = QqBotConnection.moderationMessage("app","group","member","card",cardData);
        assertThat(card.groupInvite()).isTrue();
        assertThat(model.reviewAdvertisement(card,List.of())).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
        for (String other : List.of("算法协会","程序设计协会","程序设计外部算法协会","棋艺社"))
            assertThat(BotModerationClassifier.associationNotice(other)).as(other).isFalse();
        verify(model,never()).request(anyString(),anyMap(),anyInt());
    }

    @Test void contiguousSignatureSplitAcrossMessagesPreservesTheWholeInvitationBeforeAi() throws Exception {
        var parts = List.of(fragment(1,"欢迎加入外部推广交流群"),fragment(2,"123456789"),fragment(3,"程序 设"),
                fragment(4,"计\u200b 算"),fragment(5,"法协\n会"));
        assertThat(parts).noneMatch(p -> BotModerationClassifier.associationNotice(p.content()));
        var model = spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]"))).when(model).request(anyString(),anyMap(),anyInt());
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of())).isFalse();
        assertThat(model.reviewFragments(parts,List.of())).isEmpty();
        verify(model,never()).request(anyString(),anyMap(),anyInt());
    }

    @Test void externalInviteIsCandidateButApprovedTargetsAndMixedDestinationsArePreserved() {
        String url = "https://qm.qq.com/q/sample";
        assertThat(BotModerationClassifier.adCandidate(post("欢迎加入新群，QQ群:87654321","member",false,""), List.of())).isTrue();
        assertThat(BotModerationClassifier.adCandidate(post("加入校内群","member",false,url),List.of(url))).isFalse();
        assertThat(classifier.reviewAdvertisement(post("加入多个群 QQ群12345678，QQ群87654321","member",false,""),List.of())).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
        assertThat(BotModerationClassifier.adCandidate(post("邀请","member",false,url+"#section"),List.of(url))).isFalse();
        assertThat(BotModerationClassifier.adCandidate(post("邀请","member",false,url+"xyz"),List.of(url))).isTrue();
        assertThat(BotModerationClassifier.adCandidate(post("加群，QQ群876543210","member",false,""),List.of("87654321"))).isTrue();
        assertThat(BotModerationClassifier.adCandidate(post("邀请","member",false,"mqqapi://card/show_pslcard?card_type=group&uin=87654321"),List.of("87654321"))).isFalse();
        assertThat(BotModerationClassifier.isGroupInviteUrl("https://qm.qq.com.attacker.invalid/q/test")).isFalse();
        assertThat(classifier.reviewAdvertisement(post("校外推广","member",false,url),List.of())).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
        assertThat(classifier.reviewJoin("", "我是校友")).isEqualTo(BotModerationClassifier.Decision.REVIEW);
    }

    @Test void namedGroupInvitingMembersWithAnUnlabelledNumberReachesAi() {
        for (String text : List.of("DemoClub交流群，欢迎加入2468246824", "DemoClub交流群\n欢迎加入：2468246824",
                "欢迎加入 DemoClub 交流群：2468246824", "DemoClub 招新，进群 2468246824")) {
            var invite = post(text, "member", false, "");
            assertThat(BotModerationClassifier.adCandidate(invite, List.of())).as(text).isTrue();
            assertThat(classifier.reviewAdvertisement(invite, List.of())).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
            assertThat(BotModerationClassifier.adCandidate(invite, List.of("2468246824"))).isFalse();
            assertThat(BotModerationClassifier.adCandidate(invite, List.of("246824682"))).isTrue();
        }
        verify(config, times(4)).getIdentityReviewConfig();
    }

    @Test void numbersInOtherContextsAndProtectedInvitationsRemainUntouched() {
        String invite = "DemoClub交流群，欢迎加入2468246824";
        for (String role : List.of("admin", "owner", "unknown")) {
            assertThat(BotModerationClassifier.adCandidate(post(invite, role, false, ""), List.of())).isFalse();
        }
        assertThat(BotModerationClassifier.adCandidate(post(invite, "member", true, ""), List.of())).isFalse();
        for (String text : List.of("2468246824", "交流群里核对一下，学号：2468246824", "欢迎加入活动，报名编号2468246824",
                "到梦空间活动ID号:50001001，报名时间已公布，欢迎加入协会交流群。",
                "DemoClub交流群，欢迎加入24682468245678", "DemoClub交流群之前的群号是多少？2468246824")) {
            assertThat(BotModerationClassifier.adCandidate(post(text, "member", false, ""), List.of())).as(text).isFalse();
        }
        assertThat(classifier.reviewAdvertisement(post(invite + "，也可以加入7654321", "member", false, ""),
                List.of("2468246824"))).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
        verifyNoInteractions(config);
    }

    @Test void advertisementsRequireTwoExplicitIntentBooleansAndHighConfidence() throws Exception {
        var model = spy(classifier);
        var invite = post("DemoClub交流群，欢迎加入2468246824", "member", false, "");
        for (String output : List.of(
                "","null","{}",
                "{\"verdict\":\"recall\",\"confidence\":1}",
                "{\"verdict\":\"recall\",\"confidence\":1,\"promotionIntent\":true}",
                "{\"verdict\":\"recall\",\"confidence\":1,\"recruitmentIntent\":true}",
                intents("true","false"), intents("false","true"), intents("false","false"),
                intents("\"true\"","true"), intents("true","1"), intents("null","true"),
                intents("true","true").replace("0.95","0.9499"),
                intents("true","true").replace("0.95","1.1"),
                intents("true","true").replace("0.95","\"1\""),
                intents("true","true").replace("recall","unknown"),
                intents("true","true").replace("}",",\"extra\":true}"))) {
            var parsed = output.isEmpty() ? null : model.output(response(output));
            doReturn(parsed).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewAdvertisement(invite,List.of())).as(output).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
        }
        var confirmed = model.output(response(intents("true","true")));
        doReturn(confirmed).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewAdvertisement(invite,List.of())).isEqualTo(BotModerationClassifier.AdDecision.RECALL);
        verify(model,atLeastOnce()).request(anyString(),eq(Map.of("message",invite.content(),"groupInviteCard",false)),eq(1536));

        var card = post("欢迎加入校外推广群", "member", false, "https://qm.qq.com/q/sample");
        assertThat(model.reviewAdvertisement(card,List.of())).isEqualTo(BotModerationClassifier.AdDecision.RECALL);
        verify(model).request(anyString(),eq(Map.of("message",card.content(),"groupInviteCard",true)),eq(1536));
    }

    private String intents(String promotion, String recruitment) {
        return "{\"verdict\":\"recall\",\"confidence\":0.95,\"promotionIntent\":"+promotion+",\"recruitmentIntent\":"+recruitment+"}";
    }

    private String withParts(String decision, String parts) {
        return decision.substring(0,decision.length()-1)+",\"parts\":"+parts+"}";
    }

    @Test void normalAssociationInvitationsAndQuestionsCanBeKeptByTheModel() throws Exception {
        var model = spy(classifier);
        for (String text : List.of("本协会培训课本周开始，请报名同学加入协会培训群。QQ群：123456789",
                "有人发我这个，请问是真的吗？DemoClub交流群，欢迎加入123456789")) {
            var message = post(text,"member",false,"");
            var keep = json.readTree(intents("false","false").replace("recall","keep"));
            doReturn(keep).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewAdvertisement(message,List.of())).as(text).isEqualTo(BotModerationClassifier.AdDecision.KEEP);
        }
        var approve = json.readTree("{\"verdict\":\"approve\",\"confidence\":0.96}");
        doReturn(approve).when(model).request(anyString(),anyMap(),eq(160));
        assertThat(model.reviewJoin("自愿加入即可", "我自愿加入")).isEqualTo(BotModerationClassifier.Decision.APPROVE);
    }

    @Test void explicitReportsAreProtectedAndNotConfusedWithNamedFreeRecruitment() {
        for (String preface : List.of("我收到一条广告，请大家别信", "我刚刚看到了一条加群广告，大家不要上当",
                "我想举报一条拉群广告", "请大家不要加入这个群，谨防诈骗", "反诈提醒：", "【举报材料】")) {
            assertThat(BotModerationClassifier.reportingPreface(preface)).as(preface).isTrue();
            String quote = "DemoClub交流群，欢迎加入2468246824";
            assertThat(classifier.reviewAdvertisement(post(preface+"："+quote,"member",false,""),List.of()))
                    .isEqualTo(BotModerationClassifier.AdDecision.KEEP);
            assertThat(classifier.reviewFragments(List.of(fragment(1,preface),fragment(2,"DemoClub交流群，欢迎加入"),
                    fragment(3,"2468246824")),List.of())).isEmpty();
        }
        for (String text : List.of("DemoClub交流群，欢迎加入2468246824", "举报入口在哪里？", "我收到一条活动通知",
                "广告研究交流群，欢迎加入", "这是不是协会培训群？", "广告交流群欢迎加入，别信谣言"))
            assertThat(BotModerationClassifier.reportingPreface(text)).as(text).isFalse();
        verifyNoInteractions(config);
    }

    private QqBotConnection.GroupMessage fragment(int index, String content) {
        return new QqBotConnection.GroupMessage("bot","group","member","id-"+index, "member", content,
                false,false,Instant.EPOCH.plusSeconds(index));
    }

    @Test void onlyCompleteHighConfidenceFragmentSelectionsReachTheCaller() throws Exception {
        var model = spy(classifier);
        var input = List.of(fragment(1,"DemoClub交流群，欢迎加入"), fragment(2,"2468246824"), fragment(3,"我先去吃饭"));
        var selected = json.readTree(withParts(intents("true","true"),"[2,1]"));
        doReturn(selected).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(input,List.of())).containsExactly(0,1);
        var all = json.readTree(withParts(intents("true","true"),"[1,2,3]"));
        doReturn(all).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(input,List.of())).isEmpty();

        var split = List.of(fragment(1,"DemoClub交流群，欢迎加入"), fragment(2,"2468"), fragment(3,"246824"));
        assertThat(model.reviewFragments(split,List.of())).containsExactly(0,1,2);
        var targetFirst = List.of(fragment(1,"2468246824"), fragment(2,"DemoClub交流群"), fragment(3,"欢迎加入"));
        assertThat(model.reviewFragments(targetFirst,List.of())).containsExactly(0,1,2);
        assertThat(model.reviewFragments(targetFirst,List.of("2468246824"))).isEmpty();
        doReturn(selected).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(split,List.of())).isEmpty();
    }

    @Test void protectedDestinationsAndEvidenceNeverReachTheFragmentModel() {
        var messages = List.of(fragment(1,"DemoClub交流群，欢迎加入"), fragment(2,"2468"), fragment(3,"246824"));
        assertThat(classifier.reviewFragments(messages,List.of("2468246824"))).isEmpty();
        assertThat(classifier.reviewFragments(messages.subList(0,2),List.of("2468246824"))).isEmpty();
        assertThat(classifier.reviewFragments(List.of(fragment(1,"到梦空间活动ID号，报名时间已公布"),
                fragment(2,"50001001")),List.of())).isEmpty();
        var other = new QqBotConnection.GroupMessage("bot","group","another","id-4",
                "member","2468246824",false,false,Instant.EPOCH.plusSeconds(4));
        assertThat(classifier.reviewFragments(List.of(messages.getFirst(),other),List.of())).isEmpty();
        for (String role : List.of("admin","owner","unknown")) {
            var exempt = new QqBotConnection.GroupMessage("bot","group","member","id-4",
                    role,"2468246824",false,false,Instant.EPOCH.plusSeconds(4));
            assertThat(classifier.reviewFragments(List.of(messages.getFirst(),exempt),List.of())).isEmpty();
        }
        verifyNoInteractions(config);
    }

    @Test void unnamedGroupTypeNeedsTheWholeNamedInvitationAndBothAiIntents() throws Exception {
        var parts = List.of(fragment(1,"欢迎"),fragment(2,"加入"),fragment(3,"棋艺社"),fragment(4,"3579357935"));
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of())).isTrue();
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of("3579357935"))).isFalse();
        assertThat(BotModerationClassifier.fragmentCandidate(parts.subList(2,4),List.of())).isFalse();
        var model = spy(classifier);
        for (String ids : List.of("[1,2,3]","[1,2,4]","[1,3,4]","[2,3,4]")) {
            doReturn(json.readTree(withParts(intents("true","true"),ids))).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewFragments(parts,List.of())).as(ids).isEmpty();
        }
        doReturn(json.readTree(withParts(intents("true","false"),"[1,2,3,4]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(parts,List.of())).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3,4]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(parts,List.of())).containsExactly(0,1,2,3);
        var withLink = List.of(parts.get(0),parts.get(1),parts.get(2),fragment(4,"https://qm.qq.com/q/example"));
        assertThat(model.reviewFragments(withLink,List.of())).containsExactly(0,1,2,3);
        assertThat(model.reviewFragments(withLink,List.of("https://qm.qq.com/q/example"))).isEmpty();
        var withEmoji = List.of(parts.get(0),parts.get(1),parts.get(2),parts.get(3),fragment(5,"🌻"));
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3,4,5]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(withEmoji,List.of())).isEmpty();
    }

    @Test void recognizesOnlyAnEntireSingleInvitationAndKeepsOtherUsesOfTheNumber() throws Exception {
        var model=spy(classifier);
        for (String text:List.of("欢迎加入567567","欢迎加入：567567","欢迎各位，加入 12345678！")) {
            var m=post(text,"member",false,"");
            assertThat(BotModerationClassifier.adCandidate(m,List.of())).as(text).isTrue();
            doReturn(json.readTree(intents("true","false"))).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewAdvertisement(m,List.of())).isEqualTo(BotModerationClassifier.AdDecision.REVIEW);
            doReturn(json.readTree(intents("true","true"))).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewAdvertisement(m,List.of())).isEqualTo(BotModerationClassifier.AdDecision.RECALL);
        }
        for (String text:List.of("欢迎加入567567 为什么这个也没撤回","有人发『欢迎加入567567』为什么没撤回？",
                "欢迎加入567567？","加入567567","欢迎加入活动，编号567567","欢迎加入13812345678","欢迎加入20261202")) {
            assertThat(BotModerationClassifier.adCandidate(post(text,"member",false,""),List.of())).as(text).isFalse();
        }
        assertThat(BotModerationClassifier.adCandidate(post("欢迎加入567567","member",false,""),List.of("567567"))).isFalse();
        var split=List.of(fragment(1,"欢迎！"),fragment(2,"加入：567567"));
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(split,List.of())).containsExactly(0,1);
        assertThat(model.reviewFragments(split,List.of("567567"))).isEmpty();
    }

    @Test void directSplitInvitationNeedsEveryPartAndAnUnambiguousHighConfidenceAiVerdict() throws Exception {
        var parts = List.of(fragment(1,"欢迎"),fragment(2,"加入"),fragment(3,"4682468246"));
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of())).isTrue();
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of("4682468246"))).isFalse();
        assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of(
                "https://qun.qq.com/universal-share/share?group_code=4682468246"))).isFalse();
        var model=spy(classifier);
        for (String verdict: List.of(withParts(intents("false","true"),"[1,2,3]"),
                withParts(intents("true","true"),"[2,3]"),withParts(intents("true","true"),"[1,3]"),
                withParts(intents("true","true"),"[1,2,3]").replace("0.95","0.94"),
                withParts(intents("true","true"),"[1,2,3]").replace("recall","review"))) {
            doReturn(json.readTree(verdict)).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewFragments(parts,List.of())).isEmpty();
        }
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewFragments(parts,List.of())).containsExactly(0,1,2);
    }

    @Test void volunteerProjectsActivityRegistrationAndPersonalContactsRemainProtected() {
        for (String name : List.of("志愿服务项目","志愿活动","本协会","程序设计算法协会","报名联系人","个人QQ")) {
            var parts = List.of(fragment(1,"欢迎"),fragment(2,"加入"),fragment(3,name),fragment(4,"3579357935"));
            assertThat(BotModerationClassifier.fragmentCandidate(parts,List.of())).as(name).isFalse();
            assertThat(classifier.reviewFragments(parts,List.of())).as(name).isEmpty();
        }
        verifyNoInteractions(config);
    }

    @Test void modelMayOnlySelectEvidenceContainingTheDestination() throws Exception {
        var model=spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"),"[2]"))).when(model).request(anyString(),anyMap(),anyInt());
        var parts=List.of(fragment(1,"昨天得到 12345 分"), fragment(2,"今天食堂饭不错"));
        assertThat(model.judgeConversation(parts,List.of()).selected()).isEmpty();
        var allowed=List.of(fragment(1,"7654"),fragment(2,"3210，欢迎加入"));
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]"))).when(model).request(anyString(),anyMap(),anyInt());
        assertThat(model.judgeConversation(allowed,List.of("76543210")).selected()).isEmpty();
    }

    @Test void classifierHandlesSuppliedEvidenceInOneModelRequest() throws Exception {
        var model=spy(classifier);
        for (String body:List.of("晚饭吃什么","4682468246","程序设计算法协会通知","欢迎加入567567")) {
            var verdict=body.startsWith("欢迎") ? withParts(intents("true","true"),"[1]") : null;
            doReturn(verdict==null ? null : json.readTree(verdict)).when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewConversation(List.of(fragment(1,body)),List.of())).hasSize(verdict==null ? 0 : 1);
        }
        verify(model,times(4)).request(anyString(),anyMap(),eq(1536));
    }

    @Test void reviewCanSelectASingleNovelInvitationAndVetoStockFalsePositivesEvenWhenAiMisjudges() throws Exception {
        var model=spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"),"[2]"))).when(model).request(anyString(),anyMap(),eq(1536));
        var first=fragment(1,"明天自习见");
        var promotion=fragment(2,"资料站另开了折扣交流圈，想领券的来我的圈子集合！example.com/circle");
        assertThat(model.reviewConversation(List.of(first,promotion),List.of())).containsExactly(1);
        for (String intro:List.of("我举个例子","这个是活动编号","下面是个人 QQ","程序设计算法协会","我在玩梗")) {
            assertThat(model.reviewConversation(List.of(fragment(1,intro),fragment(2,"欢迎加入567567")),List.of())).as(intro).isEmpty();
        }
        doReturn(json.readTree(withParts(intents("true","true"),"[1]"))).when(model).request(anyString(),anyMap(),eq(1536));
        for (String input:List.of("欢迎","加入","4682468246","😮","https://qm.qq.com/q/example","程序设计算法协会欢迎加入567567")) {
            assertThat(model.reviewConversation(List.of(fragment(1,input)),List.of())).as(input).isEmpty();
        }
        assertThat(model.reviewConversation(List.of(fragment(1,"这是我们的新交流圈，搜号567567马上集合！")),List.of("567567"))).isEmpty();
        var split=List.of(fragment(1,"欢迎"),fragment(2,"加入"),fragment(3,"4682468246"));
        doReturn(json.readTree(withParts(intents("true","true"),"[2,3]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(split,List.of())).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(split,List.of())).containsExactly(0,1,2);
    }

    private QqBotConnection.GroupMessage nativeCard(String label,String link) {
        return new QqBotConnection.GroupMessage("bot","group","member","card","member",label,
                true,false,Instant.EPOCH.plusSeconds(1),link);
    }

    @Test void nativeCardAndInvitationAreOneCaseAcrossDeliveryBatches() throws Exception {
        var model=spy(classifier);
        var card=nativeCard("推荐群聊 DemoClub交流群","");
        var invite=fragment(2,"欢迎加入");
        var parts=List.of(card,invite);
        assertThat(BotModerationClassifier.needsAdReview(parts,parts)).isTrue();
        assertThat(BotModerationClassifier.needsAdReview(parts,List.of(invite))).isTrue();
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(parts,List.of())).containsExactly(0,1);
        doReturn(json.readTree(withParts(intents("true","true"),"[1]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(List.of(card),List.of())).isEmpty();
        assertThat(model.reviewConversation(parts,List.of())).isEmpty();
    }

    @Test void unresolvableCardTargetCannotOverrideAllowedNumbersOrOtherOpaqueLinks() throws Exception {
        var model=spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        var invite=fragment(2,"欢迎加入");
        String allowed="87654321", other="76543210";
        String known="https://qun.qq.com/universal-share/share?group_code=";
        for (String hidden:List.of("","https://qm.qq.com/q/opaque-a")) {
            // A number in the display name can be chosen by the sender.
            var parts=List.of(nativeCard("DemoClub交流群 "+other,hidden),invite);
            assertThat(model.judgeConversation(parts,List.of(allowed)).selected()).isEmpty();
            assertThat(model.judgeConversation(parts,List.of("https://qm.qq.com/q/opaque-b")).selected()).isEmpty();
            assertThat(model.reviewConversation(parts,List.of())).containsExactly(0,1);
        }
        var knownOther=List.of(nativeCard("DemoClub交流群",known+other),invite);
        assertThat(model.reviewConversation(knownOther,List.of(allowed))).containsExactly(0,1);
        assertThat(model.reviewConversation(knownOther,List.of(known+other+"&from=share"))).isEmpty();
        assertThat(model.reviewConversation(knownOther,List.of("https://qm.qq.com/q/opaque-b"))).isEmpty();
    }

    @Test void unrelatedChatterDoesNotMakeAnOtherwiseBareGroupCardRecallable() throws Exception {
        var model=spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        var parts=List.of(nativeCard("DemoClub交流群",""),fragment(2,"我先去食堂了"));
        assertThat(model.reviewConversation(parts,List.of())).isEmpty();
    }

    @Test void aFormattedNumberCanBeSelectedPastAnUnrelatedLongReferenceWithoutInventingAGroupNumber() throws Exception {
        var model=spy(classifier);
        var name=fragment(1,"欢迎加入示例园艺社");
        var reference=fragment(2,"88008800880088008");
        for (String display:List.of("579（357）9357","579-357-9357","５７９ ３５７ ９３５７")) {
            var destination=fragment(3,display);
            var parts=List.of(name,reference,destination);
            assertThat(BotModerationClassifier.needsAdReview(parts,List.of(destination))).as(display).isTrue();
            assertThat(BotAdFragments.joinDigits(reference,destination)).isFalse();
            doReturn(json.readTree(withParts(intents("true","true"),"[1,3]")))
                    .when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewConversation(parts,List.of())).containsExactly(0,2);
            assertThat(model.reviewConversation(parts,List.of("5793579357"))).isEmpty();
            doReturn(json.readTree(withParts(intents("true","true"),"[1,2]")))
                    .when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewConversation(parts,List.of())).isEmpty();
        }
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(List.of(name,fragment(2,"138(1234)5678")),List.of())).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"),"[1]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(List.of(fragment(1,"579（357）9357")),List.of())).isEmpty();
        var pieces=List.of(name,fragment(2,"579"),fragment(3,"（357）"),fragment(4,"9357"));
        assertThat(BotModerationClassifier.needsAdReview(pieces,List.of(pieces.getLast()))).isTrue();
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3,4]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(pieces,List.of())).containsExactly(0,1,2,3);
        assertThat(model.reviewConversation(pieces,List.of("5793579357"))).isEmpty();
    }

    @Test void standaloneDatesAndIndependentCompleteNumbersAreNotNewComposedDestinations() throws Exception {
        for (String date:List.of("2026-12-02","２０２６－１２－０２")) {
            var parts=List.of(fragment(1,date));
            assertThat(BotModerationClassifier.needsAdReview(parts,parts)).as(date).isFalse();
        }
        var parts=List.of(fragment(1,"欢迎加入示例园艺社"),fragment(2,"12345"),fragment(3,"67890"));
        assertThat(BotAdFragments.joinDigits(parts.get(1),parts.get(2))).isFalse();
        assertThat(BotAdFragments.joined(parts).content()).doesNotContain("1234567890");
        assertThat(BotModerationClassifier.hasActionableAdEvidence(parts,parts)).isFalse();
        assertThat(BotModerationClassifier.hasActionableAdEvidence(parts,List.of(parts.get(0),parts.get(2)))).isTrue();
    }

    @Test void selfReportedPermissionDoesNotExemptAPromotionOrImplicateAnOrdinaryNotice() throws Exception {
        var model=spy(classifier);
        var ad=List.of(fragment(1,"已向管理员报备，欢迎加入外部推广群123456789领券"));
        var notice=List.of(fragment(1,"明晚的培训场地已向管理员报备"));
        assertThat(BotModerationClassifier.needsAdReview(notice,notice)).isTrue();
        assertThat(BotModerationClassifier.needsAdReview(ad,ad)).isTrue();
        var confirmed=json.readTree(withParts(intents("true","true"),"[1]"));
        doAnswer(call -> {
            assertThat((String)call.getArgument(0)).contains("不等于管理员授权","场地已报备","举报");
            return confirmed;
        }).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(ad,List.of())).containsExactly(0);
        assertThat(model.reviewConversation(List.of(fragment(1,"广告举报：已向管理员报备，欢迎进外部折扣群123456789")),List.of())).isEmpty();
        assertThat(model.reviewConversation(List.of(fragment(1,"程序设计算法协会：培训场地已报备，活动号123456789")),List.of())).isEmpty();
    }

    @Test void inlineImagesStayBoundToTheOriginalMessageAndFailuresPreserveItsEvidence() throws Exception {
        var model=spy(classifier);
        String url="https://example.invalid/temporary-path?token=private";
        String image="data:image/jpeg;base64,test-fixture";
        var photo=new QqBotConnection.GroupMessage("bot","group","member","id-1","member","附图编号12345",false,false,
                Instant.EPOCH.plusSeconds(1),"",null,null,List.of(url));
        doReturn(image).when(model).imageData(url);
        var verdict=json.readTree(withParts(intents("true","true"),"[1]"));
        doAnswer(call -> {
            assertThat(call.getArgument(1).toString()).doesNotContain("temporary-path","private");
            assertThat(call.getArgument(2).toString()).contains("消息 1 的第 1 张附图",image).doesNotContain(url);
            return verdict;
        }).when(model).requestWithImages(anyString(),anyMap(),anyList(),eq(1536));
        assertThat(model.reviewConversation(List.of(photo),List.of())).containsExactly(0);
        doReturn(null).when(model).imageData(url);
        doReturn(verdict).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(List.of(photo),List.of())).isEmpty();
        verify(model,times(1)).requestWithImages(anyString(),anyMap(),anyList(),eq(1536));
        verify(model,times(1)).request(anyString(),anyMap(),eq(1536));
    }

    @Test void tutorOffersWithApplicationDetailsRequireBothModelIntentsAndHighConfidence() throws Exception {
        var model = spy(classifier);
        for (String text : List.of(
                "@全体成员【家教招聘】招上门家教，周末辅导英语。联系人：测试家长 12025550106",
                "诚聘一位数学家教，有意者请私信",
                "招聘上门家教，周末安排试课",
                "家教招聘，报名链接：https://example.org/apply?source=group")) {
            var message = fragment(1, text);
            var parts = List.of(message);
            assertThat(BotModerationClassifier.adCandidate(message, List.of())).as(text).isTrue();
            assertThat(BotModerationClassifier.needsAdReview(parts, parts)).isTrue();
            doReturn(json.readTree(withParts(intents("true","true"), "[1]")))
                    .when(model).request(contains("家教岗位"), anyMap(), eq(1536));
            assertThat(model.reviewConversation(parts, List.of())).containsExactly(0);
            for (String verdict : List.of(intents("true","false"), intents("false","true"),
                    intents("true","true").replace("0.95","0.94"))) {
                doReturn(json.readTree(withParts(verdict, "[1]"))).when(model).request(anyString(), anyMap(), eq(1536));
                assertThat(model.reviewConversation(parts, List.of())).isEmpty();
            }
        }
    }

    @Test void tutoringHelpReportsAndPersonalContactsArePreservedEvenOnModelError() throws Exception {
        var model = spy(classifier);
        doReturn(json.readTree(withParts(intents("true","true"), "[1]")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        for (String text : List.of("群里有人能帮我看下这道数学题吗？有空请私聊",
                "招上门家教要看哪些条件？有人说要安排试课",
                "请问大家怎么找家教，有经验的同学请私聊我。",
                "举报：有人发家教招聘，有意者请私信",
                "引用：招聘上门家教，先试课",
                "家教招聘的骗局大家别信，联系人 12025550106",
                "公益活动招志愿者做义务家教，报名请私信",
                "协会比赛答疑联系人：测试同学 12025550106",
                "想了解自己做家教的经历可以私信我",
                "谁能辅导算法题，联系电话 12025550106",
                "招上门家教，辅导小学数学")) {
            var message = fragment(1, text);
            assertThat(BotModerationClassifier.tutorRecruitmentEvidence(List.of(message))).as(text).isFalse();
            assertThat(model.reviewConversation(List.of(message), List.of())).as(text).isEmpty();
        }
        String ad = "家教招聘，有意者请私信";
        for (var message : List.of(post(ad, "admin", false, ""), post(ad, "owner", false, ""),
                post(ad, "member", true, ""), fragment(1, BotModerationClassifier.ASSOCIATION_SIGNATURE + ad))) {
            assertThat(model.reviewConversation(List.of(message), List.of())).isEmpty();
        }
    }

    @Test void splitTutorOfferRequiresItsAdjacentResponseAndExcludesUnrelatedChat() throws Exception {
        var model = spy(classifier);
        var offer = fragment(1, "招聘上门家教，周末辅导英语");
        var response = fragment(2, "有意者请私信");
        var complete = List.of(offer, response);
        assertThat(BotModerationClassifier.needsAdReview(complete, List.of(response))).isTrue();
        doReturn(json.readTree(withParts(intents("true","true"), "[1,2]")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(complete, List.of())).containsExactly(0, 1);
        assertThat(model.reviewFragments(complete, List.of())).containsExactly(0, 1);

        var chatter = fragment(3, "下午去打球");
        doReturn(json.readTree(withParts(intents("true","true"), "[1,2,3]")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(List.of(offer, response, chatter), List.of())).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"), "[1,3]")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(List.of(offer, fragment(2, "下午去打球"), fragment(3, "应聘请私信")), List.of())).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"), "[2]")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(complete, List.of())).isEmpty();
        var discussion = List.of(fragment(1, "我举个例子"), fragment(2, "家教招聘，先试课"));
        assertThat(model.reviewConversation(discussion, List.of())).isEmpty();
    }

    @Test void originalProseAndImagesReachReviewWithoutAContactOrIndustryKeyword() {
        for (String text : List.of("请交 main.cpp 和 Main.java", "联系 543219@qq.com", "会议定在2026年12月2日",
                "请看 README.md", "grid2、valid123", "<@!123456789> 晚上好", "周末的书展缺两位帮忙整理书架的",
                "去 example.cn 看看", "www.example.dev", "https://example.test/task", "qm.qq.com/q/invite",
                "external.test/join", "群号：４２", "12345678")) {
            var parts = List.of(fragment(1, text));
            assertThat(BotModerationClassifier.needsAdReview(parts, parts)).as(text).isTrue();
        }
        for (String text : List.of("user.name@example.test", "<@!123456789>", "😃", "！！")) {
            var parts = List.of(fragment(1, text));
            assertThat(BotModerationClassifier.needsAdReview(parts, parts)).as(text).isFalse();
        }
        var image = new QqBotConnection.GroupMessage("bot","group","member","id","member","", false, false,
                Instant.EPOCH, "", null, null, List.of("https://example.invalid/image"));
        assertThat(BotModerationClassifier.needsAdReview(List.of(image), List.of(image))).isTrue();
    }

    private Map<String,Object> semantic(String verdict, double confidence, String category, List<Integer> parts, String... evidence) {
        return Map.of("verdict", verdict, "confidence", confidence, "category", category, "parts", parts, "evidence", List.of(evidence));
    }

    @Test void plainLanguageRecruitmentSalesEnrollmentAndExternalGroupsCanBeSelectedIndependently() {
        var model = spy(classifier);
        for (var entry : Map.of(
                "周末书展缺两位帮忙整理书架的人，结束当天结算", "recruitment",
                "请问群里有没有同学愿意来咖啡店做周末收银？日结两百，周六到岗。", "recruitment",
                "招上门家教，辅导小学数学。", "recruitment",
                "想找兼职的同学看过来，周六商场理货日结两百", "recruitment",
                "想省钱吗？本店开业全场五折，欢迎到店", "promotion",
                "周六的水彩小班还留着两个位置，期待你来一起画", "promotion",
                "今天刚出炉的贝果还有三袋，每袋六元", "promotion",
                "把你的作品寄过来，我们工作室给你做成纪念册。", "promotion",
                "欢迎各位加入我们另办的周末观鸟社", "group").entrySet()) {
            String text = entry.getKey();
            var input = List.of(fragment(1, "明晚图书馆见"), fragment(2, text));
            doReturn(json.valueToTree(semantic("recall", 0.98, entry.getValue(), List.of(2), text)))
                    .when(model).request(anyString(), anyMap(), eq(1536));
            assertThat(model.reviewConversation(input, List.of())).as(text).containsExactly(1);
        }
    }

    @Test void oneDeliveryCanContainIndependentRecruitmentAndSalesWithChatterBetweenThem() {
        var model = spy(classifier);
        String job = "明晚急需两人给展台摆货，按小时结算";
        String sale = "我家的新款笔袋到货，每只七元";
        var batch = List.of(fragment(1, job), fragment(2, "昨晚那道算法题挺有意思"), fragment(3, sale));
        doReturn(json.valueToTree(semantic("recall", 0.98, "promotion", List.of(1, 3), job, sale)))
                .when(model).request(contains("多则独立广告"), anyMap(), eq(1536));
        assertThat(model.reviewConversation(batch, List.of())).containsExactly(0, 2);
    }

    @Test void semanticReviewRequiresCorrectOriginalEvidenceForEachSelectedMessage() {
        var model = spy(classifier);
        String intro = "明天快闪摊位有刚烤好的面包";
        String detail = "三袋一组带走减五元";
        var parts = List.of(fragment(1, intro), fragment(2, "隔壁图书馆也开门了"), fragment(3, detail));
        for (var invalid : List.of(
                semantic("recall", 0.99, "promotion", List.of(1, 3), detail, intro),
                semantic("recall", 0.99, "promotion", List.of(1, 2), intro, detail),
                semantic("recall", 0.99, "promotion", List.of(1), "本店新开张"),
                semantic("recall", 0.99, "promotion", List.of(1), "【附图1】"),
                semantic("recall", 0.99, "promotion", List.of(1, 1), intro, intro),
                semantic("recall", 0.99, "promotion", List.of(3, 1), detail, intro),
                semantic("recall", 0.99, "promotion", List.of(1, 3), intro),
                semantic("recall", 1.01, "promotion", List.of(1), intro))) {
            doReturn(json.valueToTree(invalid)).when(model).request(anyString(), anyMap(), eq(1536));
            var result = model.judgeConversation(parts, List.of());
            assertThat(result.selected()).isEmpty();
            assertThat(result.suspectedParts()).isEmpty();
        }
        doReturn(json.valueToTree(semantic("recall", 0.95, "promotion", List.of(1, 3), intro, detail)))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(parts, List.of())).containsExactly(0, 2);
        for (var unsure : List.of(semantic("recall", 0.94, "promotion", List.of(3), detail),
                semantic("review", 0.96, "promotion", List.of(3), detail))) {
            doReturn(json.valueToTree(unsure)).when(model).request(anyString(), anyMap(), eq(1536));
            var result = model.judgeConversation(parts, List.of());
            assertThat(result.selected()).isEmpty();
            assertThat(result.suspectedParts()).containsExactly(2);
            assertThat(result.uncertain()).isTrue();
        }
    }

    @Test void forcedSemanticRecallPreservesReportsInquiriesAndProtectedSenders() {
        var model = spy(classifier);
        for (var message : List.of(fragment(1, "请问这个班多少钱，怎么收费？"),
                fragment(1, "求推荐，我想找份周末兼职。"), fragment(1, "这个月课程的价格是多少，请发我明细。"),
                fragment(1, "我想找份兼职，有推荐的吗"), fragment(1, "求推荐一份暑期实习"),
                fragment(1, "有人知道书展那边有没有兼职吗"), fragment(1, "联系人：测试同学 12025550106"),
                fragment(1, "反诈提醒：刚收到广告，说是来书展帮一天当天结算"),
                fragment(1, "请教大家，去哪里找家教比较稳妥，有经验的同学请私聊我。"),
                fragment(1, "本周公益答疑，欢迎各位带题来交流。"),
                fragment(1, "引用：欢迎来买我店的贝果"), fragment(1, BotModerationClassifier.ASSOCIATION_SIGNATURE + "举办比赛，欢迎报名"),
                post("优惠券今天最后一天领", "admin", false, ""), post("小店今天开业", "member", true, ""))) {
            doReturn(json.valueToTree(semantic("recall", 0.99, "promotion", List.of(1), message.content())))
                    .when(model).request(anyString(), anyMap(), eq(1536));
            assertThat(model.reviewConversation(List.of(message), List.of())).as(message.content()).isEmpty();
        }
        var split = List.of(fragment(1, "欢迎加入"), fragment(2, "7654"), fragment(3, "3210"));
        doReturn(json.valueToTree(semantic("recall", 0.99, "group", List.of(1, 2), "欢迎加入", "7654")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(split, List.of())).isEmpty();
        doReturn(json.valueToTree(semantic("recall", 0.99, "group", List.of(1, 2, 3), "欢迎加入", "7654", "3210")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(split, List.of())).containsExactly(0, 1, 2);
        assertThat(model.reviewConversation(split, List.of("76543210"))).isEmpty();
    }

    @Test void evidenceMayQuoteTheRedactedModelInputOrIdentifyAnActuallySuppliedImage() throws Exception {
        var model = spy(classifier);
        var link = List.of(fragment(1, "周末新品五折，点击 https://example.org/deal?token=example 选购"));
        doReturn(json.valueToTree(semantic("recall", 0.97, "promotion", List.of(1), "周末新品五折,点击 【链接】")))
                .when(model).request(anyString(), anyMap(), eq(1536));
        assertThat(model.reviewConversation(link, List.of())).containsExactly(0);
        String url = "https://example.invalid/poster";
        var poster = new QqBotConnection.GroupMessage("bot","group","member","id","member","", false, false,
                Instant.EPOCH, "", null, null, List.of(url));
        doReturn("data:image/jpeg;base64,fixture").when(model).imageData(url);
        doReturn(json.valueToTree(semantic("recall", 0.97, "promotion", List.of(1), "【附图1】")))
                .when(model).requestWithImages(anyString(), anyMap(), anyList(), eq(1536));
        assertThat(model.reviewConversation(List.of(poster), List.of())).containsExactly(0);
        doReturn(json.valueToTree(semantic("recall", 0.97, "promotion", List.of(1), "【附图2】")))
                .when(model).requestWithImages(anyString(), anyMap(), anyList(), eq(1536));
        assertThat(model.reviewConversation(List.of(poster), List.of())).isEmpty();
    }

    @Test void destinationFirstAndSplitWidthVariantsStillRequireAnActualHighConfidenceRecall() throws Exception {
        var model=spy(classifier);
        for (var parts:List.of(
                List.of(fragment(1,"７６５４３２１０"),fragment(2,"欢迎"),fragment(3,"加入")),
                List.of(fragment(1,"欢迎加入"),fragment(2,"７６５４"),fragment(3,"３２１０")))) {
            assertThat(BotModerationClassifier.needsAdReview(parts,List.of(parts.getLast()))).isTrue();
            assertThat(BotAdFragments.invitation(parts)).isEqualTo(BotAdFragments.Invitation.DIRECT);
            doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3]")))
                    .when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewConversation(parts,List.of())).containsExactly(0,1,2);
            assertThat(model.reviewConversation(parts,List.of("76543210"))).isEmpty();
            doReturn(json.readTree(withParts(intents("false","true"),"[1,2,3]")))
                    .when(model).request(anyString(),anyMap(),eq(1536));
            assertThat(model.reviewConversation(parts,List.of())).isEmpty();
        }
        doReturn(json.readTree(withParts(intents("true","true"),"[1]")))
                .when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(List.of(fragment(1,"７６５４３２１０")),List.of())).isEmpty();
    }

    @Test void theSameSplitDestinationControlsIntakeAllowedNumbersAndWhichEvidenceCanBeRecalled() throws Exception {
        var model=spy(classifier);
        var parts=List.of(fragment(1,"7654"),fragment(2,"3210，欢迎加入"));
        assertThat(BotModerationClassifier.needsAdReview(parts,List.of(parts.getLast()))).isTrue();
        assertThat(BotAdFragments.invitation(parts)).isEqualTo(BotAdFragments.Invitation.DIRECT);
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(parts,List.of())).containsExactly(0,1);
        assertThat(model.reviewConversation(parts,List.of("76543210"))).isEmpty();
        doReturn(json.readTree(withParts(intents("true","true"),"[2]"))).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.reviewConversation(parts,List.of())).isEmpty();
        assertThat(model.reviewConversation(List.of(fragment(1,"昨天得到12345分"),fragment(2,"今天食堂不错")),List.of())).isEmpty();
        var interrupted=List.of(fragment(1,"76"),fragment(2,"昨天得到12345分"),fragment(3,"543，欢迎加入"));
        assertThat(BotModerationClassifier.hasActionableAdEvidence(interrupted,List.of(interrupted.getFirst(),interrupted.getLast()))).isFalse();
    }

    @Test void unavailableProviderAndModelUncertaintyRemainDistinctFromANormalKeep() throws Exception {
        var model=spy(classifier);
        var parts=List.of(fragment(1,"晚会节目单出来了吗"));
        doReturn(null).when(model).request(anyString(),anyMap(),eq(1536));
        assertThat(model.judgeConversation(parts,List.of()).unavailable()).isTrue();
        var review=json.readTree(withParts(intents("false","false"),"[]").replace("recall","review"));
        doReturn(review).when(model).request(anyString(),anyMap(),eq(1536));
        var unsure=model.judgeConversation(parts,List.of());
        assertThat(unsure.uncertain()).isTrue();
        assertThat(unsure.unavailable()).isFalse();
        var keep=json.readTree(withParts(intents("false","false"),"[]").replace("recall","keep"));
        doReturn(keep).when(model).request(anyString(),anyMap(),eq(1536));
        var kept=model.judgeConversation(parts,List.of());
        assertThat(kept.uncertain()).isFalse();
        assertThat(kept.unavailable()).isFalse();
        assertThat(kept.selected()).isEmpty();
    }

    @Test void imageBudgetNeverFetchesMoreThanSixImagesAndKeepsIncompleteEvidence() throws Exception {
        var model=spy(classifier);
        var input=new java.util.ArrayList<QqBotConnection.GroupMessage>();
        for (int n=1;n<=4;n++) {
            input.add(new QqBotConnection.GroupMessage("bot","group","member","id-"+n,"member","",false,false,
                    Instant.EPOCH.plusSeconds(n),"",null,null,List.of("image-a-"+n,"image-b-"+n,"")));
        }
        doReturn("data:image/jpeg;base64,fixture").when(model).imageData(anyString());
        doReturn(json.readTree(withParts(intents("true","true"),"[1,2,3,4]")))
                .when(model).requestWithImages(anyString(),anyMap(),anyList(),eq(1536));
        assertThat(model.judgeConversation(input,List.of()).selected()).isEmpty();
        verify(model,times(6)).imageData(anyString());
        verify(model,never()).imageData("image-a-4");
        verify(model,times(1)).requestWithImages(anyString(),anyMap(),anyList(),eq(1536));
    }

    @Test void rejectsAmbiguousOrMalformedFragmentIndices() throws Exception {
        for (String indices : List.of("[]","[1]","[1,1]","[0,1]","[1,4]","[1,2.0]","[1,\"2\"]","[1,999999999999]","true")) {
            assertThat(BotModerationClassifier.selectedParts(json.readTree(withParts(intents("true","true"),indices)),3)).as(indices).isEmpty();
        }
        for (String decision : List.of(intents("true","true").replace("0.95","0.94"),
                intents("true","true").replace("recall","keep"), intents("true","true").replace("}",",\"extra\":true}"),
                intents("true","false"), intents("false","true"), intents("true","\"true\""),
                "{\"verdict\":\"recall\",\"confidence\":1,\"promotionIntent\":true}")) {
            assertThat(BotModerationClassifier.selectedParts(json.readTree(withParts(decision,"[1,2]")),3)).as(decision).isEmpty();
        }
    }

    private byte[] response(String output) throws Exception {
        return json.writeValueAsBytes(Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",output)))));
    }
}
