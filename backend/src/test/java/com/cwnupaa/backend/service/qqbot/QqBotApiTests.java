package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QqBotApiTests {
    private static final String GROUP_OPEN_ID = "group_open_id_0123456789";
    private static final String USER_OPEN_ID = "user_open_id_0123456789";
    private final ObjectMapper json = new ObjectMapper();
    private final BotConfig config = new BotConfig();
    private final Clock clock = mock(Clock.class);
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");
    private HttpServer server;
    private QqBotApi api;

    @BeforeEach
    void start() throws Exception {
        config.setAppId("123456");
        config.setAppSecret("test-only-secret");
        when(clock.instant()).thenReturn(now);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                requests.add(new Request(exchange.getRequestURI().getRawPath(), exchange.getRequestMethod(),
                        exchange.getRequestHeaders().getFirst("Authorization"), body.length == 0 ? null : json.readTree(body)));
                Reply reply = replies.poll();
                if (reply == null) reply = new Reply(500, "{}");
                byte[] response = reply.body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        api = new QqBotApi(json, URI.create("http://127.0.0.1:" + server.getAddress().getPort()), clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test void sendsOnlyOneActiveGroupMentionPerChinaCalendarDayAndNeutralizesUserContent() throws Exception {
        tokenReply("token");
        for (int i=0;i<3;i++) replies.add(new Reply(200,"{\"id\":\"sent\"}"));
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"比赛开始")).isEqualTo(QqBotApi.MentionResult.SENT);
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"另一场比赛")).isEqualTo(QqBotApi.MentionResult.ALREADY_USED);
        api.send(config,GROUP_OPEN_ID,null,"incoming",1,"引用 <qqbot-at-everyone /> @everyone",null);
        requests.remove();
        assertThat(requests.remove().body().path("content").asText()).isEqualTo(QqBotApi.EVERYONE_PREFIX+"比赛开始");
        assertThat(requests.remove().body().path("content").asText()).isEqualTo("另一场比赛");
        assertThat(requests.remove().body().path("content").asText()).isEqualTo("引用 @全体 @全体");

        when(clock.instant()).thenReturn(now.plusSeconds(24*3600));
        tokenReply("tomorrow");
        replies.add(new Reply(200,"{\"id\":\"sent\"}"));
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"次日比赛")).isEqualTo(QqBotApi.MentionResult.SENT);
    }

    @Test void retriesPlainExactlyOnceOnExplicitQuotaOrPermissionRefusalButNotUnknownSendOutcomes() throws Exception {
        tokenReply("token");
        replies.add(new Reply(403,"{\"code\":11282}"));
        replies.add(new Reply(200,"{\"id\":\"plain\"}"));
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"培训")).isEqualTo(QqBotApi.MentionResult.PERMISSION_REFUSED);
        replies.add(new Reply(400,"{\"code\":304019}"));
        replies.add(new Reply(200,"{\"id\":\"plain\"}"));
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"外榜")).isEqualTo(QqBotApi.MentionResult.QUOTA_REFUSED);
        replies.add(new Reply(200,"{\"id\":\"plain\"}"));
        assertThat(api.sendAnnouncement(config,GROUP_OPEN_ID,"再次提醒")).isEqualTo(QqBotApi.MentionResult.ALREADY_USED);
        assertThat(requests).hasSize(6);
        replies.add(new Reply(503,"{\"code\":50055001}"));
        assertThatThrownBy(() -> api.sendAnnouncement(config,USER_OPEN_ID,"其他群")).isInstanceOf(QqBotApi.ApiException.class);
        assertThat(requests).hasSize(7);
    }

    @Test
    void loadsOnlyTheRequestedGroupNameAndDeletesOnlyOneEncodedMessage() throws Exception {
        tokenReply("test-token");
        replies.add(new Reply(200, "{\"group_openid\":\"" + GROUP_OPEN_ID + "\",\"group_name\":\"协会通知群\"}"));
        replies.add(new Reply(200, "{\"group_openid\":\"another-group\",\"group_name\":\"其他群\"}"));
        replies.add(new Reply(200, "{}"));
        assertThat(api.groupName(config, GROUP_OPEN_ID)).isEqualTo("协会通知群");
        assertThat(api.groupName(config, GROUP_OPEN_ID)).isEmpty();
        api.recallGroupMessage(config, GROUP_OPEN_ID, "id/one?part=2");
        requests.remove();
        String group = "/v2/groups/" + GROUP_OPEN_ID;
        assertThat(requests.remove()).isEqualTo(new Request(group+"/info", "GET", "QQBot test-token", null));
        requests.remove();
        assertThat(requests.remove()).isEqualTo(new Request(group+"/messages/id%2Fone%3Fpart%3D2", "DELETE", "QQBot test-token", null));
    }

    @Test
    void onlyInvalidatesTheMatchingGatewayToken() throws Exception {
        tokenReply("old");
        tokenReply("new");
        assertThat(api.authorization(config)).isEqualTo("QQBot old");

        api.invalidateAuthorization(config, "QQBot older");
        assertThat(api.authorization(config)).isEqualTo("QQBot old");
        api.invalidateAuthorization(config, "QQBot old");
        assertThat(api.authorization(config)).isEqualTo("QQBot new");
        api.invalidateAuthorization(config, "QQBot old");
        assertThat(api.authorization(config)).isEqualTo("QQBot new");
        assertThat(requests).hasSize(2);
    }

    @Test
    void cachesTokenAndRefreshesWithinTheOfficialWindowOrAfterSecretRotation() throws Exception {
        replies.add(new Reply(200, "{\"access_token\":\"first\",\"expires_in\":\"7200\"}"));
        replies.add(new Reply(200, "{\"access_token\":\"second\",\"expires_in\":7200}"));
        replies.add(new Reply(200, "{\"access_token\":\"third\",\"expires_in\":7200}"));

        assertThat(api.authorization(config)).isEqualTo("QQBot first");
        when(clock.instant()).thenReturn(now.plusSeconds(7154));
        assertThat(api.authorization(config)).isEqualTo("QQBot first");
        when(clock.instant()).thenReturn(now.plusSeconds(7155));
        assertThat(api.authorization(config)).isEqualTo("QQBot second");
        config.setAppSecret("rotated-test-secret");
        assertThat(api.authorization(config)).isEqualTo("QQBot third");

        assertThat(requests).hasSize(3);
        Request first = requests.remove();
        assertThat(first.path).isEqualTo("/app/getAppAccessToken");
        assertThat(first.method).isEqualTo("POST");
        assertThat(first.authorization).isNull();
        assertThat(first.body).isEqualTo(json.readTree("{\"appId\":\"123456\",\"clientSecret\":\"test-only-secret\"}"));
        requests.remove();
        assertThat(requests.remove().body.path("clientSecret").asText()).isEqualTo("rotated-test-secret");
    }

    @Test
    void usesTheOfficialGatewayAndRejectsUntrustedAddresses() throws Exception {
        tokenReply("test-token");
        replies.add(new Reply(200, "{\"url\":\"wss://api.bot.qq.com/websocket/\"}"));
        replies.add(new Reply(200, "{\"url\":\"wss://api.sgroup.qq.com/websocket\"}"));
        replies.add(new Reply(200, "{\"url\":\"wss://api.bot.qq.com.untrusted.test/websocket/?secret=x\"}"));
        assertThat(api.gateway(config)).isEqualTo(URI.create("wss://api.bot.qq.com/websocket/"));
        assertThat(api.gateway(config)).isEqualTo(URI.create("wss://api.sgroup.qq.com/websocket"));
        assertThatThrownBy(() -> api.gateway(config)).isInstanceOf(QqBotApi.ApiException.class)
                .hasMessageContaining("网关地址无效").hasMessageNotContaining("untrusted.test");
        assertThat(requests).hasSize(4);
        requests.remove();
        assertThat(requests.remove()).isEqualTo(new Request("/gateway", "GET", "QQBot test-token", null));
    }

    @Test
    void uploadsAndSendsMediaInTheSameConversationAndUsesPassiveReplyFields() throws Exception {
        tokenReply("test-token");
        replies.add(new Reply(200, "{\"file_info\":\"group-image\"}"));
        replies.add(new Reply(200, "{\"id\":\"sent-1\"}"));
        replies.add(new Reply(200, "{\"file_info\":\"dm-image\"}"));
        replies.add(new Reply(200, "{\"id\":\"sent-2\"}"));
        replies.add(new Reply(200, "{\"id\":\"sent-3\"}"));

        byte[] image = new byte[] {1, 2, 3, 4};
        String groupImage = api.uploadImage(config, GROUP_OPEN_ID, null, image);
        api.send(config, GROUP_OPEN_ID, null, null, 0, null, groupImage);
        String directImage = api.uploadImage(config, null, USER_OPEN_ID, image);
        api.send(config, null, USER_OPEN_ID, "incoming-id", 2, null, directImage);
        api.send(config, GROUP_OPEN_ID, "ignored-user", "incoming-id", 1, "比赛列表", null);

        requests.remove();
        String upload = "{\"file_type\":1,\"file_name\":\"card.png\",\"srv_send_msg\":false,\"file_data\":\"AQIDBA==\"}";
        assertRequest("/v2/groups/" + GROUP_OPEN_ID + "/files", upload);
        assertRequest("/v2/groups/" + GROUP_OPEN_ID + "/messages", "{\"msg_type\":7,\"media\":{\"file_info\":\"group-image\"}}");
        assertRequest("/v2/users/" + USER_OPEN_ID + "/files", upload);
        assertRequest("/v2/users/" + USER_OPEN_ID + "/messages", """
                {"msg_type":7,"msg_id":"incoming-id","msg_seq":2,"media":{"file_info":"dm-image"}}
                """);
        assertRequest("/v2/groups/" + GROUP_OPEN_ID + "/messages", """
                {"msg_type":0,"msg_id":"incoming-id","msg_seq":1,"content":"比赛列表"}
                """);
        assertThat(requests).isEmpty();
    }

    @Test
    void detectsOfficialBusinessErrorsOnSuccessfulHttpResponsesAndSuppressesRemoteBodies() throws Exception {
        replies.add(new Reply(200, "{\"code\":100016,\"message\":\"test-only-secret echoed\"}"));
        assertThatThrownBy(() -> api.authorization(config)).isInstanceOf(QqBotApi.ApiException.class)
                .hasMessageContainingAll("100016", "AppSecret").hasMessageNotContaining("test-only-secret");

        tokenReply("test-token");
        replies.add(new Reply(200, "{\"err_code\":40034105,\"message\":\"test-token echoed\"}"));
        assertThatThrownBy(() -> api.send(config, GROUP_OPEN_ID, null, null, 0, "比赛通知", null))
                .isInstanceOf(QqBotApi.ApiException.class)
                .hasMessageContainingAll("40034105", "主动消息权限").hasMessageNotContaining("test-token");

        replies.add(new Reply(403, "proxy error with test-token"));
        assertThatThrownBy(() -> api.gateway(config)).isInstanceOf(QqBotApi.ApiException.class)
                .hasMessageContainingAll("403", "服务器出口 IP 白名单").hasMessageNotContaining("test-token");
    }

    @Test
    void pollReportsTheFailingStageAndSuppressesMalformedAndOversizedBodies() throws Exception {
        String role = "/v2/groups/" + GROUP_OPEN_ID + "/bot_state";
        replies.add(new Reply(200, "test-only-secret HTML instead of a token"));
        var tokenFailure = assertThrows(QqBotApi.ApiException.class,
                () -> api.authenticated(config, "查询群内审核权限", role, null));
        assertThat(tokenFailure.getMessage()).contains("获取访问凭证", "HTTP 200", "JSON")
                .doesNotContain("test-only-secret", "查询群内审核权限");
        assertThat(tokenFailure.isTransientReadFailure()).isFalse();
        assertThat(requests).hasSize(1);

        tokenReply("test-token");
        replies.add(new Reply(200, "test-token".repeat(30000)));
        var limit = assertThrows(QqBotApi.ApiException.class,
                () -> api.authenticated(config, "查询群内审核权限", role, null));
        assertThat(limit.getMessage()).contains("查询群内审核权限", "超过大小限制").doesNotContain("test-token");
        assertThat(limit.isTransientReadFailure()).isFalse();

        replies.add(new Reply(429, "{\"code\":100001,\"message\":\"test-token\"}"));
        var rateLimit = assertThrows(QqBotApi.ApiException.class,
                () -> api.authenticated(config, "查询群内审核权限", role, null));
        assertThat(rateLimit.getMessage()).contains("查询群内审核权限", "429", "100001").doesNotContain("test-token");
        assertThat(rateLimit.isTransientReadFailure()).isTrue();
        assertThat(requests).hasSize(4);
    }

    @Test
    void disconnectedEndpointIsDiagnosedAtTokenAcquisition() {
        server.stop(0);
        var failure = assertThrows(QqBotApi.ApiException.class, () -> api.authorization(config));
        assertThat(failure.getMessage()).contains("获取访问凭证", "无法连接").doesNotContain("test-only-secret");
        assertThat(failure.isTransientReadFailure()).isTrue();
    }

    @Test
    void distinguishesDnsTimeoutAndTlsWithoutPropagatingExceptionText() {
        var dns = new java.net.ConnectException("private-connection-details");
        dns.initCause(new java.nio.channels.UnresolvedAddressException());
        assertThat(QqBotApi.responseFailure("读取入群申请", dns).getMessage())
                .contains("域名解析").doesNotContain("private-connection-details");
        var timeout = QqBotApi.responseFailure("读取入群申请", new java.util.concurrent.TimeoutException("private-timeout-details"));
        assertThat(timeout.getMessage()).contains("响应超时").doesNotContain("private-timeout-details");
        assertThat(timeout.isTransientReadFailure()).isTrue();
        var tls = QqBotApi.responseFailure("读取入群申请", new javax.net.ssl.SSLHandshakeException("private-certificate-details"));
        assertThat(tls.getMessage()).contains("TLS").doesNotContain("private-certificate-details");
        assertThat(tls.isTransientReadFailure()).isFalse();
    }

    @Test
    void refreshesRejectedAuthorizationOnceAndReusesTheReplySequence() throws Exception {
        tokenReply("expired");
        replies.add(new Reply(401, "{\"code\":11243}"));
        tokenReply("fresh");
        replies.add(new Reply(200, "{\"id\":\"sent\"}"));
        api.send(config, null, USER_OPEN_ID, "incoming-id", 3, "回复", null);

        assertThat(requests).hasSize(4);
        requests.remove();
        Request rejected = requests.remove();
        requests.remove();
        Request retried = requests.remove();
        assertThat(rejected.authorization).isEqualTo("QQBot expired");
        assertThat(retried.authorization).isEqualTo("QQBot fresh");
        assertThat(retried.body).isEqualTo(rejected.body);
    }

    @Test
    void measuresTheFinalContentInUtf8BeforeMakingAnyHttpRequest() throws Exception {
        String exact = "新".repeat(QqMessageText.MAX_BYTES / 3);
        String over = exact + "!";
        assertThatThrownBy(() -> api.send(config, GROUP_OPEN_ID, null, null, 0, over, null))
                .isInstanceOf(QqBotApi.ApiException.class).hasMessageContaining("字节");
        assertThatThrownBy(() -> api.send(config, null, USER_OPEN_ID, "incoming-id", 1, over, "media"))
                .isInstanceOf(QqBotApi.ApiException.class).hasMessageContaining("字节");
        assertThat(requests).isEmpty();
        tokenReply("test-token");
        replies.add(new Reply(200, "{\"id\":\"sent\"}"));
        api.send(config, GROUP_OPEN_ID, null, "incoming-id", 1, exact, null);
        requests.remove();
        assertThat(requests.remove().body.path("content").asText()).isEqualTo(exact);
    }

    @Test
    void rejectsMalformedDestinationsAndBlankReplyIdsBeforeSendingAnything() {
        assertThatThrownBy(() -> api.send(config, "../gateway", null, null, 0, "a", null))
                .isInstanceOf(QqBotApi.ApiException.class).hasMessageContaining("会话 OpenID 无效");
        assertThatThrownBy(() -> api.send(config, null, USER_OPEN_ID, "", 1, "a", null))
                .isInstanceOf(QqBotApi.ApiException.class).hasMessageContaining("回复消息 ID 或序号无效");
        assertThat(requests).isEmpty();
    }

    private void tokenReply(String accessToken) {
        replies.add(new Reply(200, json.createObjectNode().put("access_token", accessToken).put("expires_in", 7200).toString()));
    }

    private void assertRequest(String path, String body) throws Exception {
        assertThat(requests.remove()).isEqualTo(new Request(path, "POST", "QQBot test-token", json.readTree(body)));
    }

    private record Request(String path, String method, String authorization, JsonNode body) {}

    private record Reply(int status, String body) {}
}
