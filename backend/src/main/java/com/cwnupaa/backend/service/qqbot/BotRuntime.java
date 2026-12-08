package com.cwnupaa.backend.service.qqbot;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class BotRuntime {
    private static final Logger log = LoggerFactory.getLogger(BotRuntime.class);
    private static final String LONG_REPLY_SUFFIX = "\n…结果过长，请到协会网站查看。";
    private final BotIdentityDirectory identities;
    private final BotConfigService config;
    private final QqBotConnection connection;
    private final QqBotApi api;
    private final BotQueryService queries;
    private final BotTaskService tasks;
    private final BotDeliveryStore deliveries;
    private final BotScheduledImageService images;
    private final ThreadPoolExecutor queue = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), work -> {
        Thread thread = new Thread(work, "qq-bot-send");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final Map<String, Long> recent = new LinkedHashMap<>();
    private final Map<String, Integer> userPending = new HashMap<>();
    private final AtomicBoolean deliveryQueued = new AtomicBoolean();
    private final AtomicBoolean polling = new AtomicBoolean();
    private volatile String lastError;
    private final AtomicBoolean groupReplyConfirmed = new AtomicBoolean();
    private long lastCleanup;

    public BotRuntime(BotConfigService config, QqBotConnection connection, QqBotApi api, BotQueryService queries,
                      BotTaskService tasks, BotDeliveryStore deliveries, BotScheduledImageService images, BotIdentityDirectory identities) {
        this.identities = identities;
        this.config = config;
        this.connection = connection;
        this.api = api;
        this.queries = queries;
        this.tasks = tasks;
        this.deliveries = deliveries;
        this.images = images;
    }

    @PostConstruct
    public void init() {
        connection.onEvent(this::onMessage);
        connection.onIdentity(identities::observed);
    }

    public Map<String, Object> status() {
        Map<String, Object> status = connection.status();
        status.put("queueSize", queue.getQueue().size());
        var savedTasks = tasks.list();
        status.put("scheduledTasks", savedTasks.size());
        String app = (String) status.get("appId");
        BotConfig current = config.get();
        if (BotValidation.isAppId(app) && Objects.equals(app, current.getAppId())) {
            var groups = new java.util.LinkedHashSet<>(identities.recentGroupIds(app));
            if (status.get("observedGroups") instanceof List<?> recentGroups) {
                for (Object group : recentGroups) if (group instanceof String id) groups.add(id);
            }
            groups.addAll(current.getQueryGroups());
            groups.addAll(current.getPushGroups());
            for (BotTask task : savedTasks) groups.add(task.getGroupId());
            status.put("groups", identities.groups(app, groups));
            status.put("users", identities.recentUsers(app));
        } else {
            status.put("groups", List.of());
            status.put("users", List.of());
        }
        if (lastError != null && status.get("lastError") == null) status.put("lastError", lastError);
        return status;
    }

    public void reconnect() {
        lastError = null;
        connection.restart();
    }

    void onMessage(QqBotConnection.Message event) {
        if (!allowsQuery(event, config.get())) return;
        String command = event.content().strip();
        if (!queries.recognized(command)) return;
        String destination = event.groupId() == null ? event.userId() : event.groupId();
        String messageKey = event.appId() + ":" + destination + ":" + event.messageId();
        String identity = event.appId() + ":" + destination + ":" + event.userId();
        long now = System.currentTimeMillis();
        synchronized (seen) {
            if (seen.putIfAbsent(messageKey, now) != null) return;
            trim(seen, 4096);
            trim(recent, 5000);
            if (now - recent.getOrDefault(identity, 0L) < 1500 || userPending.getOrDefault(identity, 0) >= 3) return;
            recent.put(identity, now);
            userPending.merge(identity, 1, Integer::sum);
        }
        String request = command.length() > 256 ? "/help" : command;
        try {
            queue.execute(() -> {
                try {
                    if (!allowsQuery(event, config.get())) return;
                    BotQueryService.BotReply reply;
                    try {
                        reply = queries.reply(request);
                    } catch (Exception error) {
                        reply = new BotQueryService.BotReply("查询暂不可用，请稍后重试。发送 /help 查看命令。", null);
                    }
                    sendReply(event, reply);
                    if (event.groupId() != null && groupReplyConfirmed.compareAndSet(false,true))
                        log.info("QQ official API accepted the first group command reply since startup");
                    lastError = null;
                } catch (Exception error) {
                    lastError = QqBotApi.errorMessage(error, "QQ 官方接口回复失败，请检查机器人连接和发送权限");
                } finally {
                    release(identity);
                }
            });
        } catch (RejectedExecutionException error) {
            synchronized (seen) {
                seen.remove(messageKey);
                recent.remove(identity);
            }
            release(identity);
        }
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 12000)
    public void discover() {
        BotConfig current = config.get();
        if (!current.isEnabled() || !polling.compareAndSet(false, true)) return;
        try {
            LocalDateTime now = LocalDateTime.now(BotTaskService.ZONE);
            for (BotTask task : tasks.due(now)) {
                if (!BotValidation.isGroupOpenId(task.getGroupId())) continue;
                deliveries.enqueue("task:" + task.getId() + ":" + task.getRevision() + ":" + task.getDueAt(),
                        task.getGroupId(), task.getId(), null,
                        new BotDeliveryStore.Payload(task.getContent(), task.getImages(), task.getDueAt(), task.getRevision()));
            }
            List<String> pushGroups = current.getPushGroups().stream().filter(BotValidation::isGroupOpenId).toList();
            if (!pushGroups.isEmpty() && (current.isPushOnline() || current.isPushOffline()
                    || current.isPushTraining() || current.isPushBoard())) {
                for (var push : queries.pushes(now)) {
                    if (!current.allowsPush(push.category()) || push.dueAt() == null || push.dueAt().isAfter(now)
                            || push.dueAt().isBefore(now.minusMinutes(30))) continue;
                    for (String group : pushGroups) {
                        deliveries.enqueue("push:" + push.key() + ":" + push.dueAt(), group, null, push.category(),
                                new BotDeliveryStore.Payload(QqBotApi.EVERYONE_PREFIX + push.text(), List.of(), push.dueAt(), null));
                    }
                }
            }
            if (System.currentTimeMillis() - lastCleanup > 3600000) {
                deliveries.cleanup(now);
                lastCleanup = System.currentTimeMillis();
            }
        } catch (Exception error) {
            lastError = "推送任务检查失败，请确认已执行 QQ 机器人数据库迁移及 Hydro 接口配置";
            log.warn("QQ bot discovery failed ({})", error.getClass().getSimpleName());
        } finally {
            polling.set(false);
        }
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 15000)
    public void deliver() {
        if (!config.get().isEnabled() || !connection.connected() || !deliveryQueued.compareAndSet(false, true)) return;
        try {
            queue.execute(() -> {
                try {
                    if (!config.get().isEnabled() || !connection.connected()) return;
                    var delivery = deliveries.claim(LocalDateTime.now(BotTaskService.ZONE));
                    if (delivery != null) sendDelivery(delivery);
                } catch (Exception error) {
                    lastError = "推送队列不可用，请检查数据库迁移";
                } finally {
                    deliveryQueued.set(false);
                }
            });
        } catch (RejectedExecutionException error) {
            deliveryQueued.set(false);
        }
    }

    private void sendDelivery(BotDeliveryStore.Delivery delivery) {
        BotConfig initial = config.get();
        if (!allowsDelivery(delivery, initial)) {
            deliveries.cancel(delivery);
            return;
        }
        try {
            var payload = delivery.payload();
            List<String> text = QqMessageText.chunks(payload.plannedText());
            int part = payload.sentParts();
            delay(payload.text(), initial);
            while (part < text.size() + payload.images().size()) {
                BotConfig current = config.get();
                if (!Objects.equals(initial.getAppId(), current.getAppId()) || !allowsDelivery(delivery, current)) {
                    deliveries.cancel(delivery);
                    return;
                }
                if (part < text.size()) {
                    String chunk=text.get(part);
                    boolean firstAnnouncement=part==0 && delivery.taskId()==null && payload.textStart()==0;
                    if (firstAnnouncement && "online".equals(delivery.category())) {
                        chunk=BotQueryService.refreshOnlineCountdown(chunk, LocalDateTime.now(BotTaskService.ZONE));
                    }
                    if (firstAnnouncement && (chunk.startsWith(QqBotApi.EVERYONE_PREFIX)
                            || QqMessageText.byteLength(QqBotApi.EVERYONE_PREFIX+chunk)<=QqMessageText.MAX_BYTES)) {
                        // Persisted plans include the marker in the byte budget. Also support unsent pre-upgrade notices.
                        String plain=chunk.startsWith(QqBotApi.EVERYONE_PREFIX)
                                ? chunk.substring(QqBotApi.EVERYONE_PREFIX.length()) : chunk;
                        var result=api.sendAnnouncement(current,delivery.groupId(),plain);
                        if (result!=QqBotApi.MentionResult.SENT) {
                            log.info("QQ 自动推送已使用普通提醒 category={} reason={}",delivery.category(),result);
                        }
                    } else {
                        api.send(current, delivery.groupId(), null, null, 0, chunk, null);
                    }
                } else {
                    var image = images.prepare(List.of(payload.images().get(part - text.size()))).getFirst();
                    String fileInfo = api.uploadImage(current, delivery.groupId(), null, image);
                    BotConfig latest = config.get();
                    if (!Objects.equals(current.getAppId(), latest.getAppId()) || !allowsDelivery(delivery, latest)) {
                        deliveries.cancel(delivery);
                        return;
                    }
                    api.send(latest, delivery.groupId(), null, null, 0, null, fileInfo);
                }
                part++;
                if (!deliveries.recordProgress(delivery, part, LocalDateTime.now(BotTaskService.ZONE))) return;
            }
            deliveries.complete(delivery, LocalDateTime.now(BotTaskService.ZONE));
            lastError = null;
        } catch (Exception error) {
            lastError = QqBotApi.errorMessage(error, "QQ 官方接口投递失败，请检查机器人主动消息权限和群设置");
            deliveries.fail(delivery, LocalDateTime.now(BotTaskService.ZONE), lastError);
        }
    }

    private boolean allowsDelivery(BotDeliveryStore.Delivery delivery, BotConfig current) {
        if (!current.isEnabled() || !BotValidation.isGroupOpenId(delivery.groupId())) return false;
        if (delivery.taskId() != null) {
            BotTask task = tasks.find(delivery.taskId());
            return task != null && task.isEnabled() && Objects.equals(task.getRevision(), delivery.payload().revision())
                    && task.getDueAt().equals(delivery.payload().occurrence()) && task.getGroupId().equals(delivery.groupId())
                    && Objects.equals(task.getContent(), delivery.payload().text()) && Objects.equals(task.getImages(), delivery.payload().images());
        }
        return current.getPushGroups().contains(delivery.groupId()) && current.allowsPush(delivery.category())
                && delivery.payload().occurrence().isAfter(LocalDateTime.now(BotTaskService.ZONE).minusMinutes(30));
    }

    private void sendReply(QqBotConnection.Message event, BotQueryService.BotReply reply) throws Exception {
        int maxTextParts = (event.groupId() == null ? 4 : 5) - (reply.image() == null ? 0 : 1);
        List<String> text = QqMessageText.chunks(reply.text());
        int sequence = 1;
        for (String part : text.stream().limit(maxTextParts).toList()) {
            String content = part;
            if (sequence == maxTextParts && text.size() > maxTextParts) {
                int maxPrefixBytes = QqMessageText.MAX_BYTES - QqMessageText.byteLength(LONG_REPLY_SUFFIX);
                content = QqMessageText.prefix(part, maxPrefixBytes).stripTrailing() + LONG_REPLY_SUFFIX;
            }
            delay(content, config.get());
            BotConfig current = config.get();
            if (!allowsQuery(event, current)) return;
            api.send(current, event.groupId(), event.userId(), event.messageId(), sequence++, content, null);
        }
        if (reply.image() != null) {
            BotConfig current = config.get();
            if (!allowsQuery(event, current)) return;
            String fileInfo = api.uploadImage(current, event.groupId(), event.userId(), reply.image());
            BotConfig latest = config.get();
            if (!allowsQuery(event, latest)) return;
            api.send(latest, event.groupId(), event.userId(), event.messageId(), sequence, null, fileInfo);
        }
    }

    private static boolean allowsQuery(QqBotConnection.Message event, BotConfig current) {
        return current.isEnabled() && Objects.equals(current.getAppId(), event.appId())
                && (event.groupId() == null || current.getQueryGroups().isEmpty() || current.getQueryGroups().contains(event.groupId()));
    }

    private static void delay(String text, BotConfig current) throws InterruptedException {
        long typed = (text == null ? 0 : text.codePointCount(0, text.length())) * (long) current.getTypingMillisPerChar();
        Thread.sleep(Math.max(current.getMinReplyDelayMillis(), Math.min(current.getMaxReplyDelayMillis(), typed)));
    }

    private void release(String identity) {
        synchronized (seen) {
            userPending.computeIfPresent(identity, (key, count) -> count <= 1 ? null : count - 1);
        }
    }

    private static void trim(Map<String, Long> map, int max) {
        if (map.size() > max) map.remove(map.keySet().iterator().next());
    }

    @PreDestroy
    public void close() {
        queue.shutdownNow();
    }
}
