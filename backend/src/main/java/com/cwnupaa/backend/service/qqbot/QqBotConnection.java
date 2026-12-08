package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@Component
public class QqBotConnection {
    private static final Logger log = LoggerFactory.getLogger(QqBotConnection.class);
    private static final int GROUP_AND_C2C_INTENT = 1 << 25;
    private static final int MAX_FRAME_CHARS = 256 * 1024;
    private static final String DISCONNECTED = "QQ 官方网关连接中断，正在等待重连";
    private final BotConfigService configs;
    private final QqBotApi api;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledThreadPoolExecutor io = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "qq-bot-gateway");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> GROUP_CARD_NAMES = Set.of("群名片", "QQ群名片", "群聊名片", "群聊邀请", "群聊推荐", "推荐群聊");
    private static final Set<String> NON_GROUP_CARD_TYPES = Set.of("contact_card", "miniapp", "map", "video_share", "music_together", "picture");
    private long structuredCardMessages;
    private long nativeGroupCardMessages;
    private long nativeGroupCardsWithLink;
    private final LinkedHashSet<String> observedGroups = new LinkedHashSet<>();

    private volatile Consumer<Message> receiver = event -> {};
    private volatile Consumer<BotIdentityDirectory.Observation> identityReceiver = event -> {};
    private volatile Consumer<GroupMessage> groupReceiver = event -> {};
    public record GroupMessage(String appId, String groupId, String userId, String messageId, String role,
                               String content, boolean groupInvite, boolean forwarded, Instant sentAt, String inviteUrl,
                               String username, String memberNickname, List<String> imageUrls) {
        public GroupMessage {
            imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
        }
        public GroupMessage(String appId, String groupId, String userId, String messageId, String role,
                            String content, boolean groupInvite, boolean forwarded, Instant sentAt, String inviteUrl,
                            String username, String memberNickname) {
            this(appId,groupId,userId,messageId,role,content,groupInvite,forwarded,sentAt,inviteUrl,username,memberNickname,List.of());
        }
        public GroupMessage(String appId, String groupId, String userId, String messageId, String role,
                            String content, boolean groupInvite, boolean forwarded, Instant sentAt, String inviteUrl) {
            this(appId, groupId, userId, messageId, role, content, groupInvite, forwarded, sentAt, inviteUrl, null, null);
        }
        public GroupMessage(String appId, String groupId, String userId, String messageId, String role,
                            String content, boolean groupInvite, boolean forwarded, Instant sentAt) {
            this(appId, groupId, userId, messageId, role, content, groupInvite, forwarded, sentAt, "");
        }
    }

    public void onGroupMessage(Consumer<GroupMessage> listener) { groupReceiver = listener; }
    public void onIdentity(Consumer<BotIdentityDirectory.Observation> listener) { identityReceiver = listener; }

    private String appId;
    private String appSecret;
    private Attempt attempt;
    private String sessionId;
    private Long sequence;
    private Map<String, String> self;
    private Instant connectedAt;
    private String lastError;
    private long nextAttemptAt;

    public record Message(String appId, String groupId, String userId, String messageId, String messageIndex, String content) {}

    public QqBotConnection(BotConfigService configs, QqBotApi api, ObjectMapper json) {
        this.configs = configs;
        this.api = api;
        this.json = json;
        io.setRemoveOnCancelPolicy(true);
    }

    public void onEvent(Consumer<Message> listener) {
        receiver = listener;
    }

    public synchronized boolean connected() {
        return attempt != null && attempt.ready && !attempt.socket.isOutputClosed();
    }

    synchronized Map<String,Long> cardMessageCounts() {
        return Map.of("structured",structuredCardMessages,"nativeGroup",nativeGroupCardMessages,
                "nativeGroupWithLink",nativeGroupCardsWithLink);
    }

    public synchronized Map<String, Object> status() {
        BotConfig config = configs.get();
        boolean sameApp = Objects.equals(appId, config.getAppId());
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("appId", config.getAppId());
        status.put("enabled", config.isEnabled());
        status.put("connected", sameApp && config.isEnabled() && connected());
        status.put("connecting", sameApp && config.isEnabled() && attempt != null && !attempt.ready);
        status.put("lastConnectedAt", sameApp ? connectedAt : null);
        status.put("lastError", sameApp ? lastError : null);
        status.put("self", sameApp && config.isEnabled() && connected() ? self : null);
        status.put("cardMessages", cardMessageCounts());
        status.put("observedGroups", sameApp ? List.copyOf(observedGroups) : List.of());
        return status;
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 5000)
    public synchronized void maintain() {
        BotConfig config = configs.get();
        if (!Objects.equals(appId, config.getAppId()) || !Objects.equals(appSecret, config.getAppSecret())) {
            reset();
            observedGroups.clear();
            structuredCardMessages = nativeGroupCardMessages = nativeGroupCardsWithLink = 0;
            connectedAt = null;
            appId = config.getAppId();
            appSecret = config.getAppSecret();
        }
        if (!config.isEnabled()) {
            if (attempt != null) reset();
            return;
        }
        if (attempt != null || System.currentTimeMillis() < nextAttemptAt || io.isShutdown()) return;

        Attempt connecting = new Attempt(config, sessionId != null && sequence != null);
        attempt = connecting;
        io.execute(() -> connect(connecting));
    }

    public synchronized void restart() {
        reset();
        maintain();
    }

    private void connect(Attempt connecting) {
        try {
            var gateway = api.gateway(connecting.config);
            String authorization = api.authorization(connecting.config);
            synchronized (this) {
                if (attempt != connecting) return;
                connecting.handshake = io.schedule(
                        () -> stop(connecting, "QQ 官方网关登录超时，请检查事件订阅和 WebSocket 设置", false),
                        20, TimeUnit.SECONDS);
            }
            http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(gateway, new GatewayListener(connecting, authorization))
                    .orTimeout(12, TimeUnit.SECONDS)
                    .exceptionally(error -> {
                        stop(connecting, "无法连接 QQ 官方网关，请检查 WebSocket 设置和服务器网络", connecting.resuming);
                        return null;
                    });
        } catch (Exception error) {
            stop(connecting, QqBotApi.errorMessage(error, "无法获取 QQ 官方网关，请检查 AppID、AppSecret 和服务器网络"),
                    connecting.resuming);
        }
    }

    private synchronized Message handle(Attempt current, String authorization, JsonNode payload) {
        if (current != attempt) return null;
        JsonNode data = payload.path("d");
        switch (payload.path("op").asInt(-1)) {
            case 0:
                if (current.heartbeat == null) break;
                if (payload.path("s").isIntegralNumber()) sequence = payload.path("s").longValue();
                String type = payload.path("t").asText();
                if ("READY".equals(type)) {
                    sessionId = data.path("session_id").asText("");
                    if (sessionId.isBlank()) {
                        stop(current, "QQ 官方网关未返回有效会话", false);
                        break;
                    }
                    self = Map.of("user_id", data.path("user").path("id").asText(),
                            "nickname", data.path("user").path("username").asText());
                    ready(current);
                } else if ("RESUMED".equals(type) && current.resuming) {
                    ready(current);
                } else if (current.ready || current.resuming) {
                    return message(current.config.getAppId(), type, data);
                }
                break;
            case 1:
                sendHeartbeat(current);
                break;
            case 7:
                stop(current, DISCONNECTED, true);
                break;
            case 9:
                stop(current, "QQ 官方网关拒绝会话，请检查事件订阅和服务范围", false);
                break;
            case 10:
                if (current.heartbeat != null) break;
                long interval = data.path("heartbeat_interval").asLong(0);
                if (interval < 100 || interval > TimeUnit.MINUTES.toMillis(10)) {
                    stop(current, "QQ 官方网关返回了无效的心跳间隔", false);
                    break;
                }
                if (current.resuming) {
                    write(current, 6, Map.of("token", authorization, "session_id", sessionId, "seq", sequence));
                } else {
                    write(current, 2, Map.of("token", authorization, "intents", GROUP_AND_C2C_INTENT, "shard", List.of(0, 1)));
                }
                if (current == attempt) {
                    current.heartbeat = io.scheduleAtFixedRate(() -> heartbeat(current), interval, interval, TimeUnit.MILLISECONDS);
                }
                break;
            case 11:
                current.awaitingAck = false;
                break;
            default:
                break;
        }
        return null;
    }

    private void ready(Attempt current) {
        current.ready = true;
        current.handshake.cancel(false);
        connectedAt = Instant.now();
        lastError = null;
        log.info("QQ official gateway session ready");
    }

    private Message message(String currentAppId, String type, JsonNode data) {
        String group = data.path("group_openid").asText("");
        boolean fullStream = "GROUP_MESSAGE_CREATE".equals(type);
        JsonNode selfMention = null;
        if (fullStream) {
            for (JsonNode mention : data.path("mentions")) {
                if (mention.path("is_you").isBoolean() && mention.path("is_you").booleanValue()
                        && !"all".equals(mention.path("scope").asText())) {
                    selfMention = mention;
                    break;
                }
            }
        }
        boolean ordinaryGroupMessage = fullStream && selfMention == null;
        boolean groupMessage = "GROUP_AT_MESSAGE_CREATE".equals(type) || fullStream;
        if (!ordinaryGroupMessage && BotValidation.isGroupOpenId(group) && type.startsWith("GROUP_")) {
            boolean active = !"GROUP_DEL_ROBOT".equals(type);
            observedGroups.remove(group);
            if (active) {
                observedGroups.add(group);
                if (observedGroups.size() > 100) observedGroups.removeFirst();
            }
            identityReceiver.accept(new BotIdentityDirectory.Observation(currentAppId, "group", group,
                    data.path("group_name").textValue(), active));
        }
        if (!groupMessage && !"C2C_MESSAGE_CREATE".equals(type) || groupMessage && !BotValidation.isGroupOpenId(group)) return null;
        JsonNode author = data.path("author");
        String user = author.path(groupMessage ? "member_openid" : "user_openid").asText("");
        String messageId = data.path("id").asText("");
        if (author.path("bot").asBoolean() || !BotValidation.isGroupOpenId(user) || messageId.isBlank() || messageId.length() > 512)
            return null;
        if (groupMessage) {
            var receipt = parseGroupMessage(currentAppId, group, user, messageId, data);
            if (receipt != null) {
                var post = receipt.message();
                if (receipt.structuredCard()) structuredCardMessages++;
                if (post.groupInvite()) {
                    nativeGroupCardMessages++;
                    if (!post.inviteUrl().isEmpty()) nativeGroupCardsWithLink++;
                }
                groupReceiver.accept(post);
            }
        }
        if (ordinaryGroupMessage) return null;
        identityReceiver.accept(new BotIdentityDirectory.Observation(currentAppId, "user", user, author.path("username").textValue(), true,
                groupMessage ? group : null, groupMessage ? author.path("member_nickname").textValue() : null));
        if (!data.path("content").isTextual()) return null;
        String messageIndex = "";
        for (JsonNode extension : data.path("message_scene").path("ext")) {
            String field = extension.asText();
            if (field.startsWith("msg_idx=") && field.length() <= 512) {
                messageIndex = field.substring("msg_idx=".length());
                break;
            }
        }
        String content = data.path("content").asText().strip();
        if (groupMessage) {
            // Dedicated @ events usually omit the prefix. Full-stream events can carry a group-scoped ID.
            if (selfMention != null) {
                String memberId = selfMention.path("member_openid").asText("");
                if (!memberId.isBlank()) content = stripMention(content, memberId);
            }
            content = stripMention(content, currentAppId);
        }
        return new Message(currentAppId, groupMessage ? group : null, user, messageId, messageIndex, content);
    }

    private static String stripMention(String text, String id) {
        String mention = "<@" + id + ">";
        String alternate = "<@!" + id + ">";
        if (text.startsWith(mention)) return text.substring(mention.length()).stripLeading();
        if (text.startsWith(alternate)) return text.substring(alternate.length()).stripLeading();
        return text;
    }

    private record Receipt(GroupMessage message, boolean structuredCard) {}

    static GroupMessage moderationMessage(String appId, String group, String user, String id, JsonNode data) {
        var receipt = parseGroupMessage(appId, group, user, id, data);
        return receipt == null ? null : receipt.message();
    }

    private static Receipt parseGroupMessage(String appId, String group, String user, String id, JsonNode data) {
        Instant sent;
        try {
            sent = Instant.parse(data.path("timestamp").asText(""));
        } catch (java.time.format.DateTimeParseException badTimestamp) {
            return null;
        }
        int type = data.path("message_type").asInt(-1);
        var elements = new ArrayList<JsonNode>();
        var text = new StringBuilder();
        var images = new ArrayList<String>();
        String reference = sceneIndex(data, "ref_msg_idx=");
        boolean reply = type == 103 || reference != null;
        boolean attributable;
        if (type == 102) {
            attributable = false;
        } else if (reply) {
            attributable = collectReply(data, reference, text, elements);
        } else {
            attributable = collectOwnElements(data, elements, 0);
        }

        boolean hasCard = false;
        boolean nativeCard = false;
        String nativeUrl = "";
        String inviteUrl = "";
        if (attributable) {
            for (JsonNode element : elements) {
                text.append(' ').append(element.path("content").asText(""));
                appendAttachments(text, images, element.path("attachments"));
                JsonNode card = element.path("ark_data");
                if (!card.isObject() || element.has("message_type") && element.path("message_type").asInt(-1) != 3) continue;
                hasCard = true;
                appendCardText(text, card);
                String jump = card.path("fields").path("jump_url").asText("").strip();
                String official = groupJumpUrl(card, jump) ? jump : "";
                if (!official.isEmpty()) inviteUrl = official;
                if (nativeGroupCard(card, jump, official)) {
                    nativeCard = true;
                    nativeUrl = official;
                }
            }
        }
        JsonNode author = data.path("author");
        String role = author.path("member_role").asText("");
        if (!List.of("member", "admin", "owner").contains(role)) role = "unknown";
        var post = new GroupMessage(appId, group, user, id, role, attributable ? text.toString().strip() : "", nativeCard,
                !attributable, sent, nativeCard ? nativeUrl : inviteUrl, author.path("username").textValue(),
                author.path("member_nickname").textValue(), images);
        return new Receipt(post, hasCard);
    }

    // An ambiguous or empty index is distinct from an absent index: the event still represents a reply.
    private static String sceneIndex(JsonNode data, String prefix) {
        String found = null;
        for (JsonNode item : data.path("message_scene").path("ext")) {
            String value = item.asText("");
            if (!value.startsWith(prefix)) continue;
            String index = value.substring(prefix.length());
            if (index.isBlank() || found != null && !found.equals(index)) return "";
            found = index;
        }
        return found;
    }

    private static boolean collectReply(JsonNode data, String reference, StringBuilder text, List<JsonNode> elements) {
        String own = sceneIndex(data, "msg_idx=");
        if (reference == null || reference.isBlank() || own == null || own.isBlank() || own.equals(reference)) return false;
        String body = data.path("content").asText("").strip();
        boolean identifiedReference = false;
        for (JsonNode element : data.path("msg_elements")) {
            String index = element.path("msg_idx").asText("");
            if (index.equals(reference)) {
                identifiedReference = true;
                if (!body.isEmpty() && body.equals(element.path("content").asText("").strip())) return false;
            } else if (index.equals(own)) {
                if (!collectOwnElements(element, elements, 1)) return false;
            }
        }
        // Tencent's example has blank outer content plus unindexed quoted elements. Those are never author evidence.
        if (!body.isEmpty() && (identifiedReference || data.path("message_type").asInt(-1) == 0)) {
            if (elements.stream().noneMatch(e -> body.equals(e.path("content").asText("").strip()))) text.append(body);
            return true;
        }
        return !elements.isEmpty();
    }

    private static boolean collectOwnElements(JsonNode node, List<JsonNode> elements, int depth) {
        int type = node.path("message_type").asInt(-1);
        if (!node.isObject() || depth > 6 || elements.size() >= 128 || type == 102 || type == 103
                || sceneIndex(node, "ref_msg_idx=") != null) return false;
        elements.add(node);
        JsonNode children = node.path("msg_elements");
        if (children.isMissingNode() || children.isNull() || children.isArray() && children.isEmpty()) return true;
        if (!children.isArray() || depth > 0 && type != 101) return false;
        for (JsonNode child : children) {
            if (!collectOwnElements(child, elements, depth + 1)) return false;
        }
        return true;
    }

    private static boolean groupJumpUrl(JsonNode card, String url) {
        if ("contact_card".equals(card.path("ark_type").asText()) || "好友名片".equals(card.path("ark_name").asText())) return false;
        return BotModerationClassifier.isGroupInviteUrl(url)
                && !url.toLowerCase(Locale.ROOT).contains("personal_qrcode_source=");
    }

    private static boolean nativeGroupCard(JsonNode card, String jump, String official) {
        String type = card.path("ark_type").asText("");
        String name = card.path("ark_name").asText("");
        if (NON_GROUP_CARD_TYPES.contains(type)
                || "好友名片".equals(name) || !jump.isEmpty() && official.isEmpty()) return false;
        if (GROUP_CARD_NAMES.contains(name)) return true;
        if (official.isEmpty()) return false;
        String prompt = card.path("prompt").asText("").strip();
        // A generic share can control its title. In the absence of an explicit platform category require
        // both a real QQ destination and the platform's card action marker plus a matching card label.
        JsonNode fields = card.path("fields");
        boolean groupLabel = List.of("title", "tag", "source").stream()
                .anyMatch(key -> GROUP_CARD_NAMES.contains(fields.path(key).asText("").strip()));
        return groupLabel && GROUP_CARD_NAMES.stream().anyMatch(marker -> prompt.equals(marker)
                || prompt.startsWith("[" + marker + "]") || prompt.startsWith("【" + marker + "】"));
    }

    private static void appendAttachments(StringBuilder visible,List<String> images,JsonNode attachments) {
        for (JsonNode file : attachments) {
            String transcript = file.path("asr_refer_text").asText("");
            if (!transcript.isBlank()) visible.append(" 语音转写：").append(transcript);
            if (images.size() > 2) continue;
            if (file.path("content_type").asText("").startsWith("image/")) {
                String url = file.path("url").asText("");
                images.add(images.size()<2 && BotModerationMedia.trusted(url) ? url : "");
            } else if (transcript.isBlank()) {
                // An unavailable attachment must never turn an ambiguous caption into a withdrawal.
                images.add("");
            }
        }
    }

    private static void appendCardText(StringBuilder text, JsonNode card) {
        if (!card.isObject()) return;
        text.append(' ').append(card.path("ark_name").asText("")).append(' ').append(card.path("prompt").asText(""));
        JsonNode fields = card.path("fields");
        for (String key : List.of("title", "desc", "source", "tag", "tags", "jump_url")) {
            JsonNode value = fields.path(key);
            if (value.isTextual()) text.append(' ').append(value.textValue());
            else if (value.isArray())
                for (JsonNode item : value) if (item.isTextual()) text.append(' ').append(item.textValue());
        }
    }

    private synchronized void heartbeat(Attempt current) {
        if (current != attempt) return;
        if (current.awaitingAck) stop(current, "QQ 官方网关心跳超时，正在等待重连", true);
        else sendHeartbeat(current);
    }

    private void sendHeartbeat(Attempt current) {
        current.awaitingAck = true;
        write(current, 1, sequence);
    }

    private void write(Attempt current, int opcode, Object data) {
        var payload = json.createObjectNode().put("op", opcode);
        payload.set("d", json.valueToTree(data));
        current.writes = current.writes.thenCompose(ignored -> current.socket.sendText(payload.toString(), true))
                .orTimeout(8, TimeUnit.SECONDS);
        current.writes.exceptionally(error -> {
            stop(current, DISCONNECTED, true);
            return null;
        });
    }

    private synchronized void stop(Attempt current, String error, boolean resume) {
        stop(current, error, resume, true);
    }

    private synchronized void stop(Attempt current, String error, boolean resume, boolean retry) {
        if (attempt != current) return;
        attempt = null;
        if (current.heartbeat != null) current.heartbeat.cancel(false);
        if (current.handshake != null) current.handshake.cancel(false);
        if (current.socket != null) current.socket.abort();
        if (!resume) {
            sessionId = null;
            sequence = null;
            self = null;
        }
        lastError = error;
        nextAttemptAt = retry ? System.currentTimeMillis() + Math.max(1, current.config.getReconnectSeconds()) * 1000L : Long.MAX_VALUE;
    }

    private void reset() {
        if (attempt != null) stop(attempt, null, false);
        sessionId = null;
        sequence = null;
        self = null;
        lastError = null;
        nextAttemptAt = 0;
    }

    @PreDestroy
    public synchronized void close() {
        reset();
        io.shutdownNow();
    }

    private static final class Attempt {
        private final BotConfig config;
        private final boolean resuming;
        private WebSocket socket;
        private ScheduledFuture<?> handshake;
        private ScheduledFuture<?> heartbeat;
        private CompletableFuture<WebSocket> writes = CompletableFuture.completedFuture(null);
        private boolean ready;
        private boolean awaitingAck;

        private Attempt(BotConfig config, boolean resuming) {
            this.config = config;
            this.resuming = resuming;
        }
    }

    private final class GatewayListener implements WebSocket.Listener {
        private final Attempt current;
        private final String authorization;
        private final StringBuilder buffer = new StringBuilder();

        private GatewayListener(Attempt current, String authorization) {
            this.current = current;
            this.authorization = authorization;
        }

        @Override
        public void onOpen(WebSocket socket) {
            synchronized (QqBotConnection.this) {
                if (current != attempt) {
                    socket.abort();
                    return;
                }
                current.socket = socket;
            }
            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            if (data.length() > MAX_FRAME_CHARS - buffer.length()) {
                stop(current, "QQ 官方网关事件超过接收大小限制", false);
                return null;
            }
            buffer.append(data);
            if (last) {
                try {
                    Message event = handle(current, authorization, json.readTree(buffer.toString()));
                    if (event != null) receiver.accept(event);
                } catch (Exception error) {
                    if (!connected()) stop(current, "QQ 官方网关握手消息无效", false);
                } finally {
                    buffer.setLength(0);
                }
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
            boolean refreshToken = code == 4004 || code == 4006 || code == 4007 || code == 4009 || (code >= 4900 && code <= 4913);
            String error = switch (code) {
                case 4004 -> "QQ 官方网关访问凭证已失效，正在刷新后重连";
                case 4013, 4014 -> "QQ 官方网关拒绝了事件订阅，请检查群聊和单聊权限";
                case 4914 -> "QQ 开放平台显示机器人下线或仅可在沙箱使用，请检查发布状态后手动重连";
                case 4915 -> "QQ 开放平台已封禁机器人，请处理后手动重连";
                default -> DISCONNECTED;
            };
            boolean retry = code != 4914 && code != 4915;
            stop(current, error, retry && !refreshToken && (current.ready || !current.resuming), retry);
            if (refreshToken) api.invalidateAuthorization(current.config, authorization);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            stop(current, DISCONNECTED, true);
        }
    }
}
