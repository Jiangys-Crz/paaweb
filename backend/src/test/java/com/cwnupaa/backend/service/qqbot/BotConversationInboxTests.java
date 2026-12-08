package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static com.cwnupaa.backend.service.qqbot.BotConversationInbox.Offer.*;
import static org.assertj.core.api.Assertions.*;

class BotConversationInboxTests {
    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-02T05:00:00Z");
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId ignored) { return this; }
        void advance(long milliseconds) { now = now.plusMillis(milliseconds); }
    }
    private final MutableClock clock = new MutableClock();
    private final BotConversationInbox inbox = new BotConversationInbox(clock);
    private GroupMessage message(String group, String user, int n, String text, Instant at) {
        return new GroupMessage("app",group,user,"id"+n,"member",text,false,false,at);
    }
    private GroupMessage message(String user,int n) { return message("group",user,n,"普通聊天",clock.now); }

    @Test void arbitraryMessagesAndMediaOnlyAreQueuedAndJoinedWithOnlyRecentSameSenderContext() {
        var old = message("same",1);
        assertThat(inbox.offer(old)).isEqualTo(ACCEPTED);
        clock.advance(1499);
        assertThat(inbox.poll()).isNull();
        clock.advance(1);
        var batch = inbox.poll();
        assertThat(batch.fresh()).containsExactly(old);
        var imageOnly = message("group","same",2,"",clock.now);
        var elsewhere = message("otherGroup","same",2,"",clock.now);
        assertThat(inbox.offer(imageOnly)).isEqualTo(ACCEPTED);
        assertThat(inbox.offer(elsewhere)).isEqualTo(ACCEPTED);
        clock.advance(1501);
        var outside = inbox.poll();
        assertThat(outside.context()).containsExactly(elsewhere);
        assertThat(inbox.poll()).isNull();
        inbox.done(batch);
        var following = inbox.poll();
        assertThat(following.fresh()).containsExactly(imageOnly);
        assertThat(following.context()).containsExactly(old,imageOnly);
        inbox.done(batch); // Old completion must leave the new batch in flight.
        assertThat(inbox.stats().inFlight()).isEqualTo(2);
    }

    @Test void busySenderGetsABoundedWaitAndDoesNotStarveAnotherSender() {
        var accepted = new ArrayList<GroupMessage>();
        for (int i=0;i<20;i++) {
            var m=message("busy",i);
            accepted.add(m);
            assertThat(inbox.offer(m)).isEqualTo(ACCEPTED);
            clock.advance(140);
        }
        var other=message("other",42);
        inbox.offer(other);
        clock.advance(200); // Three-second ceiling even though new pieces are still arriving.
        var first=inbox.poll();
        assertThat(first.fresh()).hasSize(6);
        assertThat(inbox.poll()).isNull();
        clock.advance(1301);
        inbox.done(first);
        var second=inbox.poll();
        assertThat(second.fresh()).containsExactly(other);
        var seen = new HashSet<>(first.fresh());
        while (seen.size()<accepted.size()) {
            var batch=inbox.poll();
            assertThat(batch).isNotNull();
            assertThat(batch.context()).hasSizeLessThanOrEqualTo(6);
            assertThat(Collections.disjoint(seen, batch.fresh())).isTrue();
            seen.addAll(batch.fresh());
            inbox.done(batch);
        }
        assertThat(seen).containsExactlyInAnyOrderElementsOf(accepted);
        inbox.done(second);
        assertThat(inbox.stats().queued()).isZero();
    }

    @Test void deduplicatesBeforeDuringAndAfterReviewIncludingOutsideTheSixMessageHistory() {
        var first=message("same",0);
        inbox.offer(first);
        assertThat(inbox.offer(first)).isEqualTo(DUPLICATE);
        clock.advance(1500);
        var batch=inbox.poll();
        assertThat(inbox.offer(first)).isEqualTo(DUPLICATE);
        inbox.done(batch);
        for (int i=1;i<=10;i++) inbox.offer(message("same",i));
        clock.advance(1500);
        for (int i=0;i<2;i++) inbox.done(inbox.poll());
        assertThat(inbox.offer(first)).isEqualTo(DUPLICATE);
        assertThat(inbox.stats().duplicates()).isEqualTo(3);
    }

    @Test void expirySaturationAndAdministrativeClearAreObservableAndRecoverable() {
        var small=new BotConversationInbox(clock,2,2);
        var a=message("a",1);
        var b=message("b",2);
        small.offer(a); small.offer(b);
        assertThat(small.offer(message("c",3))).isEqualTo(SATURATED);
        clock.advance(90001);
        assertThat(small.poll()).isNull();
        assertThat(small.offer(a)).isEqualTo(EXPIRED);
        assertThat(small.stats().expired()).isEqualTo(3);
        assertThat(small.stats().saturated()).isEqualTo(1);
        var fresh=message("a",4);
        small.offer(fresh); clock.advance(1500);
        var pending=small.poll();
        small.clear("app","group");
        var next=message("a",5);
        small.offer(next); clock.advance(1500);
        assertThat(small.poll()).isNull();
        small.done(pending);
        assertThat(small.poll().context()).containsExactly(next);
    }

    @Test void concurrentRetransmissionsAreClaimedOnce() throws Exception {
        var same=message("one",1);
        var gate=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(4)) {
            var results=new ArrayList<java.util.concurrent.Future<BotConversationInbox.Offer>>();
            for(int i=0;i<32;i++) results.add(executor.submit(() -> { gate.await(); return inbox.offer(same); }));
            gate.countDown();
            var values=new ArrayList<BotConversationInbox.Offer>();
            for (var result:results) values.add(result.get(2,TimeUnit.SECONDS));
            assertThat(Collections.frequency(values, ACCEPTED)).isOne();
            assertThat(Collections.frequency(values, DUPLICATE)).isEqualTo(31);
        }
    }
}
