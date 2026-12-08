package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

@Service
public class QqBotApi {
    private static final URI API_BASE = URI.create("https://api.bot.qq.com");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    static final String EVERYONE_PREFIX = "<qqbot-at-everyone /> ";
    private static final Pattern EVERYONE_TAG = Pattern.compile("(?i)<\\s*qqbot-at-everyone\\s*/?\\s*>|@everyone\\b");
    private record MentionGroup(String appId, String groupId) {}
    private final Set<MentionGroup> usedMentions = new HashSet<>();
    private LocalDate mentionDay;
    enum MentionResult { SENT, ALREADY_USED, QUOTA_REFUSED, PERMISSION_REFUSED }

    private final ObjectMapper json;
    private final URI apiBase;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private Token cachedToken;

    @Autowired
    public QqBotApi(ObjectMapper json) {
        this(json, API_BASE, Clock.systemUTC());
    }

    QqBotApi(ObjectMapper json, URI apiBase, Clock clock) {
        this.json = json;
        this.apiBase = apiBase;
        this.clock = clock;
    }

    public String authorization(BotConfig config) throws InterruptedException {
        return token(config).authorization;
    }

    synchronized void invalidateAuthorization(BotConfig config, String authorization) {
        if (cachedToken != null && cachedToken.matches(config.getAppId(), config.getAppSecret())
                && cachedToken.authorization.equals(authorization)) {
            cachedToken = null;
        }
    }

    public URI gateway(BotConfig config) throws InterruptedException {
        JsonNode result = authenticated(config, "获取官方网关", "/gateway", null);
        String url = result.path("url").asText("");
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new ApiException("QQ 开放平台返回的网关地址无效。");
        }
        // Production gateway discovery can still return Tencent's original WSS host.
        boolean officialHost = API_BASE.getHost().equalsIgnoreCase(uri.getHost()) || "api.sgroup.qq.com".equalsIgnoreCase(uri.getHost());
        if (!"wss".equalsIgnoreCase(uri.getScheme()) || !officialHost
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new ApiException("QQ 开放平台返回的网关地址无效。");
        }
        return uri;
    }

    public String uploadImage(BotConfig config, String group, String user, byte[] image) throws InterruptedException {
        String path = destination(group, user) + "/files";
        if (image == null || image.length == 0 || image.length > MAX_IMAGE_BYTES) {
            throw new ApiException("QQ 图片直传要求文件非空且不超过 5 MiB。");
        }
        ObjectNode body = json.createObjectNode().put("file_type", 1).put("file_name", "card.png")
                .put("srv_send_msg", false).put("file_data", image);
        String fileInfo = authenticated(config, "上传图片", path, body).path("file_info").asText("");
        if (fileInfo.isBlank()) throw new ApiException("QQ 开放平台未返回图片凭证。");
        return fileInfo;
    }

    public void send(BotConfig config, String group, String user, String msgId, int msgSeq, String text, String fileInfo)
            throws InterruptedException {
        sendMessage(config,group,user,msgId,msgSeq,ordinaryText(text),fileInfo);
    }

    private static String ordinaryText(String text) {
        return text==null ? null : EVERYONE_TAG.matcher(text).replaceAll("@全体");
    }

    private synchronized boolean mentionUsed(LocalDate day,MentionGroup target) {
        if (!day.equals(mentionDay)) {
            usedMentions.clear();
            mentionDay=day;
        }
        return usedMentions.contains(target);
    }

    private synchronized void rememberMention(LocalDate day,MentionGroup target) {
        if (day.equals(mentionDay)) usedMentions.add(target);
    }

    /** Only the first part of an automatic group announcement may contain a real platform-wide mention. */
    MentionResult sendAnnouncement(BotConfig config,String group,String text) throws InterruptedException {
        MentionGroup target=new MentionGroup(config.getAppId(),group);
        LocalDate day=clock.instant().atZone(BotTaskService.ZONE).toLocalDate();
        String plain=ordinaryText(text);
        if (plain==null || plain.isBlank()) throw new ApiException("QQ 提醒消息内容为空。");
        MentionResult result=MentionResult.ALREADY_USED;
        if (!mentionUsed(day,target)) {
            try {
                sendMessage(config,group,null,null,0,EVERYONE_PREFIX+plain,null);
                rememberMention(day,target);
                return MentionResult.SENT;
            } catch (ApiException rejected) {
                if (rejected.code()==304019) {
                    rememberMention(day,target);
                    result=MentionResult.QUOTA_REFUSED;
                } else if (rejected.code()==11282 || rejected.code()==11253
                        || (rejected.httpStatus()==403 && rejected.code()==0)) {
                    result=MentionResult.PERMISSION_REFUSED;
                } else {
                    // A timeout, invalid response or server error may have followed a successful send.
                    throw rejected;
                }
            }
        }
        sendMessage(config,group,null,null,0,plain,null);
        return result;
    }

    private void sendMessage(BotConfig config,String group,String user,String msgId,int msgSeq,String text,String fileInfo)
            throws InterruptedException {
        String path = destination(group, user) + "/messages";
        boolean hasImage = fileInfo != null && !fileInfo.isBlank();
        boolean hasText = text != null && !text.isBlank();
        if (!hasImage && !hasText) throw new ApiException("QQ 消息内容为空。");
        if (hasText && QqMessageText.byteLength(text) > QqMessageText.MAX_BYTES) {
            throw new ApiException("QQ 消息正文超过本机器人单条 " + QqMessageText.MAX_BYTES + " 字节的发送上限。");
        }
        ObjectNode body = json.createObjectNode().put("msg_type", hasImage ? 7 : 0);
        if (hasText) body.put("content", text);
        if (hasImage) body.putObject("media").put("file_info", fileInfo);
        if (msgId != null) {
            if (msgId.isBlank() || msgSeq < 1) throw new ApiException("QQ 回复消息 ID 或序号无效。");
            body.put("msg_id", msgId).put("msg_seq", msgSeq);
        }
        if (authenticated(config, "发送消息", path, body).path("id").asText("").isBlank()) {
            throw new ApiException("QQ 开放平台未返回发送结果。");
        }
    }

    private synchronized Token token(BotConfig config) throws InterruptedException {
        String appId = config.getAppId();
        String appSecret = config.getAppSecret();
        if (appId == null || appId.isBlank() || appSecret == null || appSecret.isBlank()) {
            throw new ApiException("获取访问凭证失败，请在网站后台填写 QQ 机器人的 AppID 和 AppSecret。");
        }
        Instant requestedAt = clock.instant();
        if (cachedToken != null && cachedToken.matches(appId, appSecret) && requestedAt.isBefore(cachedToken.refreshAt)) {
            return cachedToken;
        }
        ObjectNode body = json.createObjectNode().put("appId", appId).put("clientSecret", appSecret);
        JsonNode result = request("获取访问凭证", "/app/getAppAccessToken", null, "POST", body);
        String accessToken = result.path("access_token").asText("");
        long expiresIn = Math.min(result.path("expires_in").asLong(0), 7200);
        if (!accessToken.matches("[!-~]{1,4096}") || expiresIn <= 0) {
            throw new ApiException("获取访问凭证失败，QQ 开放平台返回的凭证或有效期无效。");
        }
        Instant refreshAt = requestedAt.plusSeconds(expiresIn - Math.min(45, expiresIn / 2));
        cachedToken = new Token(appId, appSecret, "QQBot " + accessToken, refreshAt);
        return cachedToken;
    }

    public String groupName(BotConfig config, String groupId) throws InterruptedException {
        JsonNode result = authenticated(config, "读取QQ群名称", destination(groupId, null) + "/info", null);
        if (!groupId.equals(result.path("group_openid").asText()) || !result.path("group_name").isTextual()) return "";
        return result.path("group_name").textValue().strip();
    }

    public void recallGroupMessage(BotConfig config, String groupId, String messageId) throws InterruptedException {
        if (messageId == null || messageId.isBlank() || messageId.length() > 512 || messageId.equals(".") || messageId.equals("..")) {
            throw new IllegalArgumentException("群消息标识无效");
        }
        String id = URLEncoder.encode(messageId, StandardCharsets.UTF_8).replace("+", "%20");
        authenticated(config, "撤回群消息", destination(groupId, null) + "/messages/" + id, "DELETE", null);
    }

    JsonNode authenticated(BotConfig config, String operation, String path, ObjectNode body) throws InterruptedException {
        return authenticated(config, operation, path, body == null ? "GET" : "POST", body);
    }

    private JsonNode authenticated(BotConfig config, String operation, String path, String method, ObjectNode body) throws InterruptedException {
        Token token = token(config);
        try {
            return request(operation, path, token.authorization, method, body);
        } catch (ApiException e) {
            if (e.status != 401) throw e;
            synchronized (this) {
                if (cachedToken == token) cachedToken = null;
            }
            return request(operation, path, authorization(config), method, body);
        }
    }

    private JsonNode request(String operation, String path, String authorization, String method, ObjectNode body) throws InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(apiBase.resolve(path)).timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json");
        if (authorization != null) builder.header("Authorization", authorization);
        if ("DELETE".equals(method)) builder.DELETE();
        if (body != null) {
            builder.header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encode(body)));
        }
        var pending = http.sendAsync(builder.build(), SafeHttpBody.limited(MAX_RESPONSE_BYTES));
        HttpResponse<byte[]> response;
        try {
            response = pending.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            pending.cancel(true);
            throw e;
        } catch (ExecutionException | TimeoutException e) {
            pending.cancel(true);
            throw responseFailure(operation, e);
        }
        int status = response.statusCode();
        boolean successfulStatus = status >= 200 && status < 300;
        JsonNode decoded = null;
        try {
            decoded = response.body().length == 0 ? json.createObjectNode() : json.readTree(response.body());
        } catch (IOException e) {
            // Error pages may be HTML or plain text. Their bodies are never exposed.
        }
        if (decoded == null || !decoded.isObject()) {
            if (!successfulStatus) throw upstreamError(operation, status, 0, authorization == null);
            throw new ApiException(operation + "失败（HTTP " + status + "），QQ 开放平台未返回有效的 JSON 对象。", status, 0);
        }
        int code = decoded.path("err_code").asInt(0);
        if (code == 0) code = decoded.path("code").asInt(0);
        if (!successfulStatus || code != 0) throw upstreamError(operation, status, code, authorization == null);
        return decoded;
    }

    // Only report known categories. Exception messages can contain request details or response fragments.
    static ApiException responseFailure(String operation, Throwable error) {
        boolean connectFailure = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SafeHttpBody.ResponseTooLargeException)
                return new ApiException(operation + "失败，QQ 开放平台响应超过大小限制。");
            if (cause instanceof UnknownHostException || cause instanceof UnresolvedAddressException)
                return new ApiException(operation + "失败，QQ 开放平台域名解析失败。", true);
            if (cause instanceof HttpConnectTimeoutException)
                return new ApiException(operation + "失败，连接 QQ 开放平台超时。", true);
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException || cause instanceof TimeoutException)
                return new ApiException(operation + "失败，等待 QQ 开放平台响应超时。", true);
            if (cause instanceof SSLException)
                return new ApiException(operation + "失败，无法建立到 QQ 开放平台的 TLS 安全连接。");
            if (cause instanceof ConnectException || cause instanceof NoRouteToHostException) connectFailure = true;
        }
        return new ApiException(operation + (connectFailure ? "失败，无法连接 QQ 开放平台。" : "失败，未能完整读取 QQ 开放平台响应。"), true);
    }

    private byte[] encode(ObjectNode body) {
        try {
            return json.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new ApiException("无法生成 QQ 开放平台请求。");
        }
    }

    private static String destination(String group, String user) {
        String openId = group == null ? user : group;
        if (!BotValidation.isGroupOpenId(openId)) throw new ApiException("QQ 会话 OpenID 无效。");
        return "/v2/" + (group == null ? "users/" : "groups/") + openId;
    }

    static String errorMessage(Throwable error, String fallback) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) {
            error = error.getCause();
        }
        return error instanceof ApiException ? error.getMessage() : fallback;
    }

    private static ApiException upstreamError(String operation, int status, int code, boolean issuingToken) {
        String detail = switch (code) {
            case 100001, 40034100 -> "调用过于频繁，请稍后重试";
            case 100007, 100016 -> "请检查 AppID、AppSecret 和机器人状态";
            case 10004 -> issuingToken ? "请检查 AppID 和机器人状态" : "请检查机器人会话 OpenID";
            case 11251, 11261, 11275, 11241, 11243 -> "请检查 QQ 机器人凭证";
            case 11253, 11254, 40034105 -> "请检查 QQ 开放平台的接口或主动消息权限";
            case 304103, 40034005, 40034128 -> "回复超出平台的时间或次数限制";
            case 40034101, 40054003 -> "请确认机器人已在目标群聊";
            case 40054002, 850018 -> "请检查群聊中的机器人禁言状态";
            case 40054007, 40054018 -> "消息内容超过 QQ 平台长度限制";
            case 40054010 -> "请检查 QQ 开放平台的消息链接权限";
            case 40062003 -> "机器人无权撤回该成员的消息，请核对群管理员权限";
            case 40064004 -> "已超过 QQ 的撤回时限";
            case 40064009, 40064010 -> "消息已撤回";
            case 850031 -> "上传文件超过平台大小限制";
            default -> switch (status) {
                case 401, 403 -> "请检查机器人凭证、接口权限和服务器出口 IP 白名单";
                case 429 -> "调用过于频繁，请稍后重试";
                default -> "QQ 开放平台拒绝或未能完成请求";
            };
        };
        String context = code == 0 ? "HTTP " + status : "HTTP " + status + "，QQ 错误码 " + code;
        return new ApiException(operation + "失败（" + context + "），" + detail + "。", status, code);
    }

    private static final class Token {
        private final String appId;
        private final String appSecret;
        private final String authorization;
        private final Instant refreshAt;

        private Token(String appId, String appSecret, String authorization, Instant refreshAt) {
            this.appId = appId;
            this.appSecret = appSecret;
            this.authorization = authorization;
            this.refreshAt = refreshAt;
        }

        private boolean matches(String appId, String appSecret) {
            return this.appId.equals(appId) && this.appSecret.equals(appSecret);
        }
    }

    public static final class ApiException extends RuntimeException {
        private final int status;
        private final int code;
        private final boolean transientReadFailure;

        private ApiException(String message) {
            this(message, false);
        }

        private ApiException(String message, boolean transientReadFailure) {
            this(message, 0, 0, transientReadFailure);
        }

        private ApiException(String message, int status, int code) {
            this(message, status, code, status == 408 || status == 429 || status >= 500
                    || code == 100001 || code == 40034100);
        }

        private ApiException(String message, int status, int code, boolean transientReadFailure) {
            super(message);
            this.status = status;
            this.code = code;
            this.transientReadFailure = transientReadFailure;
        }
        int code() { return code; }
        int httpStatus() { return status; }
        boolean isTransientReadFailure() { return transientReadFailure; }
    }
}
