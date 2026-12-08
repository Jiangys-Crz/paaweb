package com.cwnupaa.backend.service.qqbot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class BotRuntimeTests {
    private static final String GROUP = "B2C3D4E5F6A1B2C3D4E5F6A1B2C3D4E5";
    private static final String OTHER_GROUP = "A1B2C3D4E5F6A1B2C3D4E5F6A1B2C3D4";
    private static final String USER = "C3D4E5F6A1B2C3D4E5F6A1B2C3D4E5F6";
    private static final String APP_ID = "123456789";
    private final BotConfigService config = mock(BotConfigService.class);
    private final QqBotConnection connection = mock(QqBotConnection.class);
    private final QqBotApi api = mock(QqBotApi.class);
    private final BotQueryService queries = mock(BotQueryService.class);
    private final BotTaskService tasks = mock(BotTaskService.class);
    private final BotDeliveryStore deliveries = mock(BotDeliveryStore.class);
    private final BotScheduledImageService images = mock(BotScheduledImageService.class);
    private final BotConfig settings = new BotConfig();
    private BotRuntime runtime;

    @BeforeEach
    void setup() {
        settings.setEnabled(true);
        settings.setAppId(APP_ID);
        settings.setMinReplyDelayMillis(0);
        settings.setMaxReplyDelayMillis(0);
        settings.setTypingMillisPerChar(0);
        when(config.get()).thenReturn(settings);
        when(connection.connected()).thenReturn(true);
        when(queries.recognized(anyString())).thenAnswer(invocation -> invocation.<String>getArgument(0).startsWith("/"));
        when(queries.reply(anyString())).thenAnswer(invocation -> new BotQueryService.BotReply("reply:" + invocation.getArgument(0), null));
        runtime = new BotRuntime(config, connection, api, queries, tasks, deliveries, images, mock(BotIdentityDirectory.class));
    }

    @AfterEach
    void cleanup() {
        runtime.close();
    }

    private QqBotConnection.Message event(String group, String user, String id, String command) {
        return new QqBotConnection.Message(APP_ID, group, user, "ROBOT1.0_" + id, "", command);
    }

    @Test
    void queuedGroupAndDirectRepliesKeepTheirOriginalDestinationsAndMessageIds() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(queries.reply("/notice")).thenAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(3, TimeUnit.SECONDS)).isTrue();
            return new BotQueryService.BotReply("notice result", null);
        });
        runtime.onMessage(event(GROUP, USER, "group", " /notice "));
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        runtime.onMessage(event(null, USER, "direct", "/help"));
        release.countDown();
        verify(api, timeout(2000)).send(settings, GROUP, USER, "ROBOT1.0_group", 1, "notice result", null);
        verify(api, timeout(2000)).send(settings, null, USER, "ROBOT1.0_direct", 1, "reply:/help", null);
    }

    @Test
    void unknownSlashCommandsCanGetHelpWhileOrdinaryChatAndExcludedGroupsAreIgnored() throws Exception {
        settings.setQueryGroups(List.of(GROUP));
        runtime.onMessage(event(OTHER_GROUP, USER, "outside", "/help"));
        runtime.onMessage(event(GROUP, USER, "chat", "bad command"));
        runtime.onMessage(new QqBotConnection.Message("different-app", GROUP, USER, "wrong", "", "/help"));
        var unknown = event(GROUP, USER, "unknown", "/bad");
        runtime.onMessage(unknown);
        runtime.onMessage(unknown);
        verify(api, timeout(2000).times(1)).send(settings, GROUP, USER, "ROBOT1.0_unknown", 1, "reply:/bad", null);
        verify(queries, never()).reply("bad command");
        verify(queries, never()).reply("/help");
    }

    @Test
    void imageReplyUploadsToTheSameConversationWithTheNextSequence() throws Exception {
        byte[] png = {1, 2, 3};
        when(queries.reply("/rating alice")).thenReturn(new BotQueryService.BotReply("Alice", png));
        when(api.uploadImage(settings, GROUP, USER, png)).thenReturn("test-file-info");
        runtime.onMessage(event(GROUP, USER, "image", "/rating alice"));
        verify(api, timeout(2000)).send(settings, GROUP, USER, "ROBOT1.0_image", 2, null, "test-file-info");
        var ordered = inOrder(api);
        ordered.verify(api).send(settings, GROUP, USER, "ROBOT1.0_image", 1, "Alice", null);
        ordered.verify(api).uploadImage(settings, GROUP, USER, png);
        ordered.verify(api).send(settings, GROUP, USER, "ROBOT1.0_image", 2, null, "test-file-info");
    }

    @Test
    void discoveryQueuesOnlyConfiguredCategoriesAndOfficialTargetsInTheDueWindow() {
        var now = LocalDateTime.now(BotTaskService.ZONE);
        settings.setPushGroups(List.of(GROUP));
        settings.setPushOnline(true);
        var oldTask = new BotTask();
        oldTask.setGroupId("12345");
        when(tasks.due(any())).thenReturn(List.of(oldTask));
        when(queries.pushes(any())).thenReturn(List.of(
                new BotQueryService.BotPush("oj1", "online", now.minusMinutes(1), "OJ"),
                new BotQueryService.BotPush("of1", "offline", now.minusMinutes(1), "offline"),
                new BotQueryService.BotPush("oj2", "online", now.plusMinutes(1), "future"),
                new BotQueryService.BotPush("oj3", "online", now.minusHours(1), "stale")));
        runtime.discover();
        verify(deliveries).enqueue(startsWith("push:oj1:"), eq(GROUP), isNull(), eq("online"),
                argThat(payload -> payload.text().equals(QqBotApi.EVERYONE_PREFIX+"OJ")));
        verify(deliveries, times(1)).enqueue(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void queuedLegacyTargetIsCancelledBeforeSending() {
        var now = LocalDateTime.now(BotTaskService.ZONE);
        var delivery = new BotDeliveryStore.Delivery("key", "12345", "task", null,
                new BotDeliveryStore.Payload("old", List.of(), now, "rev"), 1);
        when(deliveries.claim(any())).thenReturn(delivery);
        runtime.deliver();
        verify(deliveries, timeout(2000)).cancel(delivery);
        verifyNoInteractions(api);
    }

    @Test
    void publicPushUsesTheProactiveOfficialGroupApi() throws Exception {
        settings.setPushGroups(List.of(GROUP));
        settings.setPushBoard(true);
        var now = LocalDateTime.now(BotTaskService.ZONE);
        var delivery = new BotDeliveryStore.Delivery("key", GROUP, null, "board",
                new BotDeliveryStore.Payload("board", List.of(), now, null), 1);
        when(deliveries.claim(any())).thenReturn(delivery);
        when(deliveries.recordProgress(eq(delivery), eq(1), any())).thenReturn(true);
        runtime.deliver();
        verify(deliveries, timeout(2000)).complete(eq(delivery), any());
        verify(api).sendAnnouncement(settings, GROUP, "board");
    }

    @Test void automaticAnnouncementBudgetsTheMarkerAndUsesItOnlyOnTheFirstChunk() throws Exception {
        settings.setPushGroups(List.of(GROUP));
        settings.setPushTraining(true);
        var now = LocalDateTime.now(BotTaskService.ZONE);
        String notice = "赛".repeat(510);
        var payload = new BotDeliveryStore.Payload(QqBotApi.EVERYONE_PREFIX+notice,List.of(),now,null);
        var delivery = new BotDeliveryStore.Delivery("key",GROUP,null,"training",payload,1);
        when(deliveries.claim(any())).thenReturn(delivery);
        when(deliveries.recordProgress(eq(delivery),anyInt(),any())).thenReturn(true);
        when(api.sendAnnouncement(any(),any(),any())).thenReturn(QqBotApi.MentionResult.SENT);
        runtime.deliver();
        verify(deliveries,timeout(2000)).complete(eq(delivery),any());
        var first=ArgumentCaptor.forClass(String.class);
        var second=ArgumentCaptor.forClass(String.class);
        verify(api).sendAnnouncement(eq(settings),eq(GROUP),first.capture());
        verify(api).send(eq(settings),eq(GROUP),isNull(),isNull(),eq(0),second.capture(),isNull());
        assertThat(first.getValue()+second.getValue()).isEqualTo(notice);
        assertThat(QqMessageText.byteLength(QqBotApi.EVERYONE_PREFIX+first.getValue())).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
    }

    @Test
    void retriedScheduledDeliveryResumesAtTheFirstUnsentPart() throws Exception {
        var now = LocalDateTime.now(BotTaskService.ZONE);
        String url = "https://example.com/image.png";
        var task = new BotTask();
        task.setEnabled(true);
        task.setGroupId(GROUP);
        task.setRevision("rev");
        task.setContent("sent text");
        task.setImages(List.of(url));
        task.setDueAt(now);
        var delivery = new BotDeliveryStore.Delivery("key", GROUP, "task", null,
                new BotDeliveryStore.Payload(task.getContent(), task.getImages(), now, "rev", 1), 2);
        byte[] image = {1, 2, 3};
        when(tasks.find("task")).thenReturn(task);
        when(images.prepare(List.of(url))).thenReturn(List.of(image));
        when(api.uploadImage(settings, GROUP, null, image)).thenReturn("file-info");
        when(deliveries.claim(any())).thenReturn(delivery);
        when(deliveries.recordProgress(eq(delivery), eq(2), any())).thenReturn(true);
        runtime.deliver();
        verify(deliveries, timeout(2000)).complete(eq(delivery), any());
        verify(api).send(settings, GROUP, null, null, 0, null, "file-info");
        verify(api, never()).send(settings, GROUP, null, null, 0, "sent text", null);
    }

    @Test
    void longDirectReplyReservesOneOfFourMessagesForItsImage() throws Exception {
        String reply = "汉😀".repeat(QqMessageText.MAX_BYTES);
        byte[] png = {1, 2, 3};
        when(queries.reply("/rating alice")).thenReturn(new BotQueryService.BotReply(reply, png));
        when(api.uploadImage(settings, null, USER, png)).thenReturn("file-info");
        runtime.onMessage(event(null, USER, "long", "/rating alice"));

        verify(api, timeout(2000)).send(settings, null, USER, "ROBOT1.0_long", 4, null, "file-info");
        var text = org.mockito.ArgumentCaptor.forClass(String.class);
        var ordered = inOrder(api);
        for (int sequence = 1; sequence <= 3; sequence++) {
            ordered.verify(api).send(eq(settings), isNull(), eq(USER), eq("ROBOT1.0_long"), eq(sequence), text.capture(), isNull());
        }
        ordered.verify(api).uploadImage(settings, null, USER, png);
        ordered.verify(api).send(settings, null, USER, "ROBOT1.0_long", 4, null, "file-info");
        ordered.verifyNoMoreInteractions();
        assertThat(text.getAllValues()).allSatisfy(part -> assertThat(QqMessageText.byteLength(part)).isLessThanOrEqualTo(QqMessageText.MAX_BYTES));
        assertThat(text.getValue()).endsWith("…结果过长，请到协会网站查看。");
    }

    @Test
    void resumedLegacyDeliverySendsOnlyTheRemainingTextInByteSizedParts() throws Exception {
        settings.setPushGroups(List.of(GROUP));
        settings.setPushBoard(true);
        var now = LocalDateTime.now(BotTaskService.ZONE);
        String confirmed = "已".repeat(1500);
        String remaining = "文".repeat(QqMessageText.MAX_BYTES / 3) + "😀";
        var delivery = new BotDeliveryStore.Delivery("key", GROUP, null, "board",
                new BotDeliveryStore.Payload(confirmed + remaining, List.of(), now, null, 1, null), 2);
        when(deliveries.claim(any())).thenReturn(delivery);
        when(deliveries.recordProgress(eq(delivery), anyInt(), any())).thenReturn(true);

        runtime.deliver();

        verify(deliveries, timeout(2000)).complete(eq(delivery), any());
        var ordered = inOrder(api, deliveries);
        ordered.verify(api).send(settings, GROUP, null, null, 0, "文".repeat(QqMessageText.MAX_BYTES / 3), null);
        ordered.verify(deliveries).recordProgress(eq(delivery), eq(1), any());
        ordered.verify(api).send(settings, GROUP, null, null, 0, "😀", null);
        ordered.verify(deliveries).recordProgress(eq(delivery), eq(2), any());
        verifyNoMoreInteractions(api);
    }
}
