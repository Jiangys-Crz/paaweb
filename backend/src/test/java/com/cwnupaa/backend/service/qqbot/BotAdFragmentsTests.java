package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BotAdFragmentsTests {
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW,ZoneOffset.UTC);
    private final BotAdFragments fragments = new BotAdFragments(CLOCK);

    private static GroupMessage message(String text,int offset) {
        return new GroupMessage("app","group","user","m"+offset,"member",text,false,false,NOW.plusSeconds(offset));
    }

    private static GroupMessage other(GroupMessage source,String app,String group,String user) {
        return new GroupMessage(app,group,user,source.messageId(),source.role(),source.content(),source.groupInvite(),source.forwarded(),source.sentAt());
    }

    private List<GroupMessage> add(GroupMessage m) { return fragments.add(m,List.of()); }

    @Test void aLaterSignatureProtectsQueuedEvidenceOnlyForTheSameSenderAndGroup() {
        var invitation = message("欢迎加入外部交流群3579357935",-22);
        var signed = message("比赛材料（程序设计算法协会）：请查看以下安排。",-20);
        assertThat(fragments.observeAssociationNotice(invitation)).isFalse();
        assertThat(fragments.nearAssociationNotice(invitation)).isFalse();
        assertThat(fragments.observeAssociationNotice(signed)).isTrue();
        assertThat(fragments.nearAssociationNotice(invitation)).isTrue();
        assertThat(fragments.observeAssociationNotice(message("报名群号 3579357935",-19))).isTrue();
        assertThat(fragments.nearAssociationNotice(other(invitation,"app","group","other"))).isFalse();
        assertThat(fragments.nearAssociationNotice(other(invitation,"app","other","user"))).isFalse();
        assertThat(fragments.nearAssociationNotice(other(invitation,"other","group","user"))).isFalse();
        assertThat(fragments.nearAssociationNotice(message("在途消息",-104))).isTrue();
        assertThat(fragments.nearAssociationNotice(message("超过九十秒",-111))).isFalse();
        fragments.clear("app","group");
        assertThat(fragments.nearAssociationNotice(invitation)).isFalse();
    }

    @Test void reassemblesOnlyAdjacentSignatureCharactersIncludingOutOfOrderAndAttachedText() {
        var first = message("来源：程序设",-20);
        var middle = message("计 算",-19);
        var last = message("法协会：请参加报名。",-18);
        assertThat(fragments.observeAssociationNotice(last)).isFalse();
        assertThat(fragments.observeAssociationNotice(first)).isFalse();
        assertThat(fragments.observeAssociationNotice(first)).isFalse();
        assertThat(fragments.observeAssociationNotice(middle)).isTrue();
        assertThat(fragments.nearAssociationNotice(message("活动群号",-21))).isTrue();
        fragments.clear("app","group");
        assertThat(fragments.observeAssociationNotice(first)).isFalse();
        assertThat(fragments.observeAssociationNotice(message("中间是其他话题",-19))).isFalse();
        assertThat(fragments.observeAssociationNotice(message("计算法协会：请参加报名。",-18))).isFalse();
        assertThat(fragments.nearAssociationNotice(message("活动群号",-17))).isFalse();
    }

    @Test void signaturePiecesCannotCrossActorRoleForwardedMessagesOrNinetySeconds() {
        var first = message("程序设计",-10);
        var last = message("算法协会",-8);
        assertThat(fragments.observeAssociationNotice(first)).isFalse();
        assertThat(fragments.observeAssociationNotice(other(last,"app","group","other"))).isFalse();
        assertThat(fragments.observeAssociationNotice(other(last,"app","other","user"))).isFalse();
        for (boolean forwarded : List.of(false,true)) {
            fragments.clear("app","group");
            fragments.observeAssociationNotice(first);
            var barrier = new GroupMessage("app","group","user","ineligible",forwarded?"member":"admin",
                    "算法协会",false,forwarded,NOW.minusSeconds(9));
            fragments.clear(barrier);
            assertThat(fragments.observeAssociationNotice(last)).isFalse();
        }
        fragments.clear("app","group");
        assertThat(fragments.observeAssociationNotice(message("程序设计",-90))).isFalse();
        assertThat(fragments.observeAssociationNotice(message("算法协会",1))).isFalse();
        assertThat(fragments.observeAssociationNotice(message("程序设计算法协会",-91))).isFalse();
    }

    @Test void completeNamedInvitationsNeedNoGroupKeywordAndStopBeforeEmoji() {
        for (String name : List.of("棋艺社", "星桥", "ICPC-Club")) {
            fragments.clear("app","group");
            var welcome = message("欢迎",-9);
            var join = message("加入",-8);
            var label = message(name,-7);
            var number = message("3579357935",-6);
            assertThat(add(welcome)).isEmpty();
            assertThat(add(join)).isEmpty();
            assertThat(add(label)).isEmpty();
            assertThat(add(number)).containsExactly(welcome,join,label,number);
            assertThat(add(message("😊",-5))).isEmpty();
        }
    }

    @Test void invitationWithNoGroupNameRequiresGreetingJoinAndOneDestinationFromTheSameSender() {
        var welcome=message("欢迎",-8);
        var join=message("加入",-7);
        var number=message("4682468246",-6);
        assertThat(add(welcome)).isEmpty();
        assertThat(add(join)).isEmpty();
        assertThat(add(other(number,"app","group","other-user"))).isEmpty();
        assertThat(add(other(number,"app","other-group","user"))).isEmpty();
        assertThat(add(number)).containsExactly(welcome,join,number);
        assertThat(add(number)).isEmpty();
        for (String value:List.of("20261202","13812345678","202613341209","活动号:4682468246","123/456")) {
            fragments.clear("app","group");
            add(welcome);
            add(join);
            assertThat(add(message(value,-6))).as(value).isEmpty();
        }
        fragments.clear("app","group");
        add(welcome);
        add(join);
        assertThat(fragments.add(number,List.of("4682468246"))).isEmpty();
        fragments.clear("app","group");
        assertThat(add(join)).isEmpty();
        assertThat(add(number)).isEmpty();
    }

    @Test void theNumberMayFollowTheJoinWordInTheSameOriginalMessage() {
        var welcome=message("欢迎！",-5);
        var rest=message("加入：567567",-4);
        assertThat(add(welcome)).isEmpty();
        assertThat(add(rest)).containsExactly(welcome,rest);
        fragments.observeNumberContext(message("这是培训编号",-3));
        assertThat(fragments.hasNumberContext(List.of(welcome,rest))).isTrue();
        assertThat(fragments.hasNumberContext(List.of(message("欢迎加入567567",-2)))).isTrue();
        assertThat(fragments.hasNumberContext(List.of(message("欢迎加入567567 为什么没有撤回",-2)))).isFalse();
        fragments.clear("app","group");
        var combined=message("欢迎加入",-4);
        var number=message("567567",-3);
        assertThat(add(combined)).isEmpty();
        assertThat(add(number)).containsExactly(combined,number);
    }

    @Test void businessNumberContextBeforeOrAfterAppliesOnlyToTheSameSendersBareInvites() {
        var welcome=message("欢迎",-5);
        var join=message("加入",-4);
        var number=message("4682468246",-3);
        var bare=List.of(welcome,join,number);
        var withName=List.of(welcome,join,message("街舞社",-4),number);
        for (String context: List.of("活动编号在下方","下面是个人 QQ","报名方式如下","培训ID", "我的学号")) {
            fragments.clear("app","group");
            fragments.observeNumberContext(message(context,-6));
            add(welcome);
            add(join);
            assertThat(add(number)).as(context).isEmpty();
            assertThat(fragments.hasNumberContext(withName)).isFalse();
        }
        fragments.clear("app","group");
        add(welcome);
        add(join);
        assertThat(add(number)).containsExactlyElementsOf(bare);
        var newer=message("这是活动编号",-1);
        fragments.observeNumberContext(other(newer,"app","group","other"));
        fragments.observeNumberContext(other(newer,"app","other-group","user"));
        assertThat(fragments.hasNumberContext(bare)).isFalse();
        fragments.observeNumberContext(newer);
        assertThat(fragments.hasNumberContext(bare)).isTrue();
        assertThat(fragments.hasNumberContext(List.of(number))).isFalse();
        assertThat(fragments.hasNumberContext(List.of())).isFalse();
        fragments.clear("app","group");
        fragments.observeNumberContext(message("个人QQ",-100));
        assertThat(fragments.hasNumberContext(bare)).isFalse();
    }

    @Test void namedInvitationUsesSendOrderAndKeepsOnlyEvidenceFromOneUser() {
        var welcome = message("欢迎各位！",-8);
        var join = message("加入：",-7);
        var label = message("星桥",-6);
        var number = message("3579357935",-5);
        assertThat(add(label)).isEmpty();
        assertThat(add(welcome)).isEmpty();
        assertThat(add(other(join,"app","group","another-user"))).isEmpty();
        assertThat(add(number)).isEmpty();
        assertThat(add(join)).containsExactly(welcome,join,label,number);
        assertThat(add(label)).isEmpty();
        assertThat(BotAdFragments.invitation(List.of(join,welcome,label,number))).isEqualTo(BotAdFragments.Invitation.NONE);
        assertThat(BotAdFragments.invitation(List.of(welcome,join,label,other(number,"app","another-group","user")))).isEqualTo(BotAdFragments.Invitation.NONE);
    }

    @Test void acceptsAJoinedGreetingAndProtectsAllowedNumbersSplitAcrossMessages() {
        var allow = List.of("3579357935","https://qm.qq.com/q/official");
        var greeting = message("欢迎加入",-7);
        var label = message("云舟",-6);
        var prefix = message("35793",-5);
        var suffix = message("57935",-4);
        for (var part : List.of(greeting,label,prefix,suffix)) assertThat(fragments.add(part,allow)).isEmpty();
        fragments.clear("app","group");
        assertThat(fragments.add(greeting,allow)).isEmpty();
        assertThat(fragments.add(label,allow)).isEmpty();
        assertThat(fragments.add(message(allow.getLast(),-5),allow)).isEmpty();
        fragments.clear("app","group");
        assertThat(add(greeting)).isEmpty();
        assertThat(add(label)).isEmpty();
        var link = message("https://qm.qq.com/q/other",-5);
        assertThat(add(link)).containsExactly(greeting,label,link);
    }

    @Test void missingIntentAnInterveningMessageOrAnActivityNumberCannotSupplyNamedEvidence() {
        var welcome = message("欢迎",-9);
        var join = message("加入",-8);
        var label = message("棋艺社",-7);
        var number = message("3579357935",-4);
        for (var sequence : List.of(List.of(join,label,number),List.of(welcome,label,number),
                List.of(label,number),List.of(welcome,join,label,message("那道题好难",-6),number),
                List.of(welcome,join,label,message("活动ID",-6),number),
                List.of(welcome,join,message("算法培训",-6),number),
                List.of(message("第三方交流群，欢迎加入",-7),message("那道题好难",-6),number))) {
            fragments.clear("app","group");
            for (var part : sequence) assertThat(add(part)).isEmpty();
        }
        assertThat(add(message("已转发",-3))).isEmpty();
    }

    @Test void reportContextIsBriefAndSpecificToTheSenderAndGroup() {
        var report = message("我收到一条广告，请大家别信", -20);
        var pastedInvite = message("第三方交流群，欢迎加入2468246824", -19);
        fragments.noteReport(report);
        assertThat(fragments.nearReport(pastedInvite)).isTrue();
        assertThat(fragments.nearReport(other(pastedInvite, "app", "group", "other-user"))).isFalse();
        assertThat(fragments.nearReport(other(pastedInvite, "app", "other-group", "user"))).isFalse();
        assertThat(fragments.nearReport(message("另一条邀请", -51))).isFalse();
        fragments.clear("app", "group");
        assertThat(fragments.nearReport(pastedInvite)).isFalse();
    }

    @Test void preservesOriginalMessagesAndReassemblesNumberWhenPartsArriveOutOfOrder() {
        GroupMessage group=message("DemoClub交流群；",-7), invite=message("欢迎加入：",-6);
        GroupMessage left=message("2468",-5), right=message("246824",-4);
        assertThat(add(group)).isEmpty();
        assertThat(add(left)).isEmpty();
        assertThat(add(right)).isEmpty();
        assertThat(add(invite)).containsExactly(group,invite,left,right);
        var joined=BotAdFragments.joined(List.of(group,invite,left,right));
        assertThat(joined.content()).isEqualTo("DemoClub交流群； 欢迎加入： 2468246824");
        assertThat(joined.messageId()).isEqualTo(right.messageId());
        assertThat(joined.sentAt()).isEqualTo(right.sentAt());
        assertThat(add(invite)).isEmpty();
    }

    @Test void acceptsMinimalInvitationKeepingGroupNameAndOnlyUsesOneActor() {
        var prefix=message("DemoClub",-22);
        var generic=message("交流群",-21);
        var join=message("欢迎加入",-20);
        var num=message("2468246824",-19);
        assertThat(add(prefix)).isEmpty();
        assertThat(add(generic)).isEmpty();
        assertThat(add(join)).isEmpty();
        assertThat(add(other(num,"other","group","user"))).isEmpty();
        assertThat(add(other(num,"app","other","user"))).isEmpty();
        assertThat(add(other(num,"app","group","other"))).isEmpty();
        assertThat(add(num)).containsExactly(prefix,generic,join,num);
    }

    @Test void ordinaryChatAndProtectedMessagesBreakASequence() {
        for (String barrier : List.of("今天有作业吗？","到梦空间报名时间","赛事编号2468","学号：2468","转发自：外群广告")) {
            fragments.clear("app","group");
            add(message("DemoClub交流群，欢迎加入",-4));
            assertThat(add(message(barrier,-3))).isEmpty();
            assertThat(add(message("2468246824",-2))).isEmpty();
            assertThat(add(message("DemoClub交流群，欢迎加入",-5))).isEmpty();
        }
        var start=message("DemoClub交流群，欢迎加入",-4);
        for(String role: List.of("admin","owner","unknown","member")) {
            fragments.clear("app","group");
            add(start);
            var barrier=new GroupMessage("app","group","user","admin_msg",role,"交流群",false,"member".equals(role),NOW.minusSeconds(3));
            add(barrier);
            assertThat(add(message("2468246824",-2))).isEmpty();
        }
    }

    @Test void allowedGroupsStayProtectedEvenWhenTheirNumberWouldBeValidBeforeItsLastDigits() {
        var allow=List.of("2468246824");
        for (var m:List.of(message("DemoClub交流群",-8),message("欢迎加入",-7),message("246824",-6),message("6824",-5)))
            assertThat(fragments.add(m,allow)).isEmpty();
        fragments.clear("app","group");
        assertThat(fragments.add(message("DemoClub交流群，欢迎加入",-4),allow)).isEmpty();
        assertThat(fragments.add(message("2468246827",-3),allow)).hasSize(2);
    }

    @Test void neverCollectsOldMessagesBeyondSixOrTheNinetySecondLimit() {
        assertThat(add(message("DemoClub交流群，欢迎加入",-91))).isEmpty();
        assertThat(add(message("2468246824",-3))).isEmpty();
        fragments.clear("app","group");
        add(message("DemoClub交流群，欢迎加入",-12));
        for(int i=-11;i<-5;i++) add(message("1",i));
        assertThat(add(message("234",-5))).isEmpty();
        assertThat(add(message("欢迎加入DemoClub交流群",7))).isEmpty();
    }

    @Test void subsequentDigitsCanCompleteAnApparentlyValidStandaloneNumber() {
        var left=message("DemoClub交流群，欢迎加入24682",-7);
        var right=message("46824",-6);
        assertThat(add(left)).isEmpty();
        assertThat(add(right)).containsExactly(left,right);
        assertThat(BotAdFragments.joined(List.of(left,right)).content()).isEqualTo("DemoClub交流群，欢迎加入2468246824");
        fragments.clear("app","group");
        var allowed=List.of("2468246824");
        assertThat(fragments.add(left,allowed)).isEmpty();
        assertThat(fragments.add(right,allowed)).isEmpty();
        fragments.clear("app","group");
        assertThat(add(right)).isEmpty();
        assertThat(add(left)).containsExactly(left,right);
    }

    @Test void explicitInvitationWorksWithASeparateLinkAndNumberMayComeFirst() {
        var name=message("DemoClub交流群",-6);
        var invite=message("欢迎加入",-4);
        var num=message("2468246824",-7);
        var link=message("https://qm.qq.com/q/test",-2);
        assertThat(add(num)).isEmpty();
        assertThat(add(name)).isEmpty();
        assertThat(add(invite)).containsExactly(num,name,invite);
        fragments.clear("app","group");
        assertThat(add(name)).isEmpty();
        assertThat(add(invite)).isEmpty();
        assertThat(add(link)).containsExactly(name,invite,link);
        fragments.clear("app","group");
        assertThat(fragments.add(name,List.of(link.content()))).isEmpty();
        assertThat(fragments.add(invite,List.of(link.content()))).isEmpty();
        assertThat(fragments.add(link,List.of(link.content()))).isEmpty();
    }

    @Test void singleCompleteAdvertisementIsOwnedByTheSingleMessagePath() {
        add(message("DemoClub交流群",-8));
        assertThat(add(message("DemoClub交流群，欢迎加入2468246824",-7))).isEmpty();
        assertThat(add(message("2468246824",-6))).isEmpty();
    }
}
