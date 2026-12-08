package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyMap;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Uses a loopback WebSocket server to exercise the actual gateway lifecycle and framing. */
class QqBotConnectionTests {
    private static final String AUTHORIZATION = "QQBot local-gateway-test";
    private static final String GROUP = "B2C3D4E5F6A1B2C3D4E5F6A1B2C3D4E5";
    private static final String USER = "A1B2C3D4E5F6A1B2C3D4E5F6A1B2C3D4";
    private final ObjectMapper json = new ObjectMapper();
    private final BotConfigService configs = mock(BotConfigService.class);
    private final QqBotApi api = mock(QqBotApi.class);
    private LoopbackGateway server;
    private QqBotConnection connection;
    private BotConfig config;

    @AfterEach
    void closeLocalConnections() throws Exception {
        if (connection != null) connection.close();
        if (server != null) {
            server.close();
            server.assertHealthy();
        }
    }

    private void start() throws Exception {
        server = new LoopbackGateway(json);
        config = new BotConfig();
        config.setEnabled(true);
        config.setAppId("123456789");
        config.setAppSecret("local-gateway-test");
        config.setReconnectSeconds(1);
        when(configs.get()).thenReturn(config);
        when(api.gateway(config)).thenReturn(URI.create(server.url()));
        when(api.authorization(config)).thenReturn(AUTHORIZATION);
        connection = new QqBotConnection(configs, api, json);
        connection.restart();
    }

    private Request identify(int interval) throws Exception {
        server.await(() -> server.accepted.get() == 1 && server.sessions.size() == 1);
        server.latest().send(json.valueToTree(Map.of("op", 10, "d", Map.of("heartbeat_interval", interval))));
        Request request = server.request(2);
        assertThat(request.value().path("d")).isEqualTo(json.valueToTree(Map.of(
                "token", AUTHORIZATION, "intents", 1 << 25, "shard", List.of(0, 1))));
        return request;
    }

    private void ready(Session session) throws Exception {
        session.send(json.readTree("""
                {"op":0,"s":1,"t":"READY","d":{"session_id":"test-session", "user":{"id":"10001","username":"官方测试机器人"}}}
                """));
        server.await(connection::connected);
    }

    @Test
    void ordinaryGroupMessagesOnlyReachModerationEvenWhenTheyContainASlashCommand() throws Exception {
        start();
        Request identify = identify(5000);
        ready(identify.session());
        var identities = new LinkedBlockingQueue<BotIdentityDirectory.Observation>();
        var moderation = new LinkedBlockingQueue<QqBotConnection.GroupMessage>();
        var commands = new LinkedBlockingQueue<QqBotConnection.Message>();
        connection.onIdentity(identities::add);
        connection.onGroupMessage(moderation::add);
        connection.onEvent(commands::add);
        identify.session().send(json.readTree("""
                {"op":0,"t":"GROUP_MESSAGE_CREATE","s":5,"d":{"author":{"member_openid":"%s","username":"实际昵称","member_nickname":"本群名片","member_role":"member"},
                 "group_openid":"%s","group_name":"协会成员群","id":"message-id","content":"/help","timestamp":"2026-01-01T00:00:00+08:00","message_type":103}}
                """.formatted(USER,GROUP)));
        var post = moderation.poll(5,TimeUnit.SECONDS);
        assertThat(post.role()).isEqualTo("member");
        assertThat(post.forwarded()).isTrue();
        assertThat(identities).isEmpty();
        assertThat(commands).isEmpty();
    }

    private com.fasterxml.jackson.databind.node.ObjectNode groupEvent(int type) {
        var event = json.createObjectNode().put("timestamp", Instant.EPOCH.toString()).put("message_type", type);
        event.putObject("author").put("member_role", "member");
        return event;
    }

    private QqBotConnection.GroupMessage parsed(JsonNode event) {
        return QqBotConnection.moderationMessage("app", "group", "sender", "event", event);
    }

    @Test void groupCardUsesPlatformCategoryAndIsAlsoRecognizedInsideParallelElements() {
        var event = groupEvent(101);
        var card = event.putArray("msg_elements").addObject().put("message_type", 101).putArray("msg_elements")
                .addObject().put("message_type", 3).putObject("ark_data").put("ark_name", "群名片");
        var fields = card.putObject("fields").put("title", "合成学习交流群");
        var noAddress = parsed(event);
        assertThat(noAddress.groupInvite()).isTrue();
        assertThat(noAddress.inviteUrl()).isEmpty();
        assertThat(noAddress.content()).contains("合成学习交流群");
        fields.put("jump_url", "https://qm.qq.com/q/synthetic");
        var withAddress = parsed(event);
        assertThat(withAddress.groupInvite()).isTrue();
        assertThat(withAddress.inviteUrl()).isEqualTo("https://qm.qq.com/q/synthetic");
    }

    @Test void genericSharingFriendCardsAndUserTextDoNotBecomeNativeGroupCards() {
        var event = groupEvent(3);
        var card = event.putObject("ark_data").put("ark_type","feed").put("ark_name","图文卡片");
        var fields = card.putObject("fields").put("title","群名片").put("jump_url","https://qm.qq.com/q/synthetic");
        assertThat(parsed(event).groupInvite()).isFalse();
        assertThat(parsed(event).inviteUrl()).isEqualTo("https://qm.qq.com/q/synthetic");
        card.put("prompt","[群名片] 合成群");
        assertThat(parsed(event).groupInvite()).isTrue();
        fields.put("jump_url","https://example.invalid/q/synthetic");
        assertThat(parsed(event).groupInvite()).isFalse();
        card.put("ark_name","群名片").put("ark_type","contact_card");
        fields.put("jump_url","https://qm.qq.com/cgi-bin/qm/qr?k=fixture&personal_qrcode_source=3");
        assertThat(parsed(event).groupInvite()).isFalse();
        assertThat(parsed(event).inviteUrl()).isEmpty();
        var typed = groupEvent(0).put("content","[群名片] 合成群 https://qm.qq.com/q/synthetic");
        typed.set("ark_data",card);
        assertThat(parsed(typed).groupInvite()).isFalse();
        assertThat(parsed(typed).inviteUrl()).isEmpty();
    }

    @Test void replyBodyIsSeparatedFromQuotedCardAndItsOriginalIndexNeverBecomesTheAuthor() {
        var reply = groupEvent(103).put("content", "111（648）3615");
        reply.putObject("message_scene").putArray("ext").add("msg_idx=OWN").add("ref_msg_idx=REF");
        var elements = reply.putArray("msg_elements");
        var original = elements.addObject().put("msg_idx","REF").put("message_type",3).put("content","来自引用的合成邀请");
        original.putObject("ark_data").put("ark_name","群名片").putObject("fields").put("jump_url","https://qm.qq.com/q/synthetic");
        var authored = parsed(reply);
        assertThat(authored.forwarded()).isFalse();
        assertThat(authored.content()).isEqualTo("111（648）3615");
        assertThat(authored.groupInvite()).isFalse();
        assertThat(authored.inviteUrl()).isEmpty();
        reply.put("content","");
        assertThat(parsed(reply).forwarded()).isTrue();
        assertThat(parsed(reply).content()).isEmpty();
        elements.addObject().put("msg_idx","OWN").put("message_type",0).put("content","作者新写文字");
        assertThat(parsed(reply).forwarded()).isFalse();
        assertThat(parsed(reply).content()).isEqualTo("作者新写文字");
        reply.put("message_type",102);
        assertThat(parsed(reply).forwarded()).isTrue();
        assertThat(parsed(reply).content()).isEmpty();
    }

    @Test void ambiguousQuotedExamplesAndQuotedOnlyParallelMessagesRemainProtected() {
        var reply = groupEvent(103).put("content", "");
        var ext = reply.putObject("message_scene").putArray("ext").add("msg_idx=OWN").add("ref_msg_idx=REF");
        var nested = reply.putArray("msg_elements").addObject().put("content", "=== 消息 1 === 合成被引内容");
        assertThat(parsed(reply).forwarded()).isTrue();
        reply.put("content","未分清归属的正文");
        assertThat(parsed(reply).forwarded()).isTrue();
        nested.put("msg_idx","REF").put("content","未分清归属的正文");
        assertThat(parsed(reply).forwarded()).isTrue();
        ext.add("msg_idx=OTHER");
        assertThat(parsed(reply).forwarded()).isTrue();
        var parallel = groupEvent(101);
        parallel.putArray("msg_elements").addObject().put("message_type",103).put("content","嵌套引用");
        assertThat(parsed(parallel).forwarded()).isTrue();
    }

    @Test
    void fullStreamWelcomeJoinAndOnlyANumberReachesAiAndRecallsTheThreeOriginals() throws Exception {
        start();
        Session session = identify(45000).session();
        ready(session);
        var commands = new LinkedBlockingQueue<QqBotConnection.Message>();
        connection.onEvent(commands::add);
        var store = mock(BotGovernanceStore.class);
        when(store.getPolicy(config.getAppId(), GROUP))
                .thenReturn(new BotGovernanceStore.Policy(GROUP, false, "", true, List.of()));
        when(store.claimAdvert(any(), startsWith("fragments:"))).thenReturn(true);
        when(store.claimAdvertFragment(any())).thenReturn(true);
        var classifier = spy(new BotModerationClassifier(mock(com.cwnupaa.backend.service.SystemConfigService.class), json));
        doReturn(json.readTree("""
                {"verdict":"recall","confidence":0.98,"promotionIntent":true,"recruitmentIntent":true,"parts":[1,2,3]}
                """)).when(classifier).request(anyString(),anyMap(),anyInt());
        var moderation = new QqAdvertisementModeration(configs,store,classifier,api,connection);
        var recalled = new LinkedBlockingQueue<String>();
        doAnswer(call -> { recalled.add(call.getArgument(2,String.class)); return null; })
                .when(api).recallGroupMessage(eq(config), eq(GROUP), anyString());
        moderation.start();
        try {
            Instant sent = Instant.now().minusSeconds(4);
            var texts = List.of("欢迎", "加入", "1072468395");
            for (int i = 0; i < texts.size(); i++) {
                var envelope = json.createObjectNode().put("op",0).put("t","GROUP_MESSAGE_CREATE").put("s",i+2);
                var data = envelope.putObject("d").put("group_openid",GROUP).put("id","fragment-" + i)
                        .put("message_type",0).put("content",texts.get(i)).put("timestamp",sent.plusSeconds(i).toString());
                data.putObject("author").put("member_openid",USER).put("member_role","member");
                session.send(envelope);
            }
            verify(store, timeout(3000)).finish(eq(config.getAppId()),eq(GROUP),eq("advert"),
                    startsWith("fragments:"),eq("recalled"),anyString());
            assertThat(recalled).containsExactly("fragment-0","fragment-1","fragment-2");
            verify(classifier).request(anyString(),anyMap(),anyInt());
            assertThat(commands).isEmpty();
        } finally {
            moderation.stop();
        }
    }

    @Test
    void fullStreamUsesOnlyAnExplicitMentionOfThisBotForCommands() throws Exception {
        start();
        Request identify = identify(5000);
        ready(identify.session());
        var commands = new LinkedBlockingQueue<QqBotConnection.Message>();
        connection.onEvent(commands::add);
        var event = json.readTree("""
            {"op":0,"t":"GROUP_MESSAGE_CREATE","s":6,"d":{"author":{"member_openid":"%s"},"group_openid":"%s",
            "id":"mention-test","content":"<@OTHER_BOT> /help","mentions":[{"member_openid":"OTHER_BOT","bot":true,"scope":"single","is_you":false}]}}
            """.formatted(USER,GROUP));
        identify.session().send(event);
        var d = (com.fasterxml.jackson.databind.node.ObjectNode)event.path("d");
        var mentioned = (com.fasterxml.jackson.databind.node.ObjectNode)d.path("mentions").get(0);
        mentioned.put("scope","all").put("is_you",true);
        d.put("content","/help").put("id","everyone");
        identify.session().send(event);
        d.put("content","<@BOT_OPENID> /help").put("id","explicit");
        mentioned.put("scope","single").put("member_openid","BOT_OPENID");
        identify.session().send(event);
        assertThat(commands.poll(5,TimeUnit.SECONDS)).isEqualTo(new QqBotConnection.Message(
                config.getAppId(),GROUP,USER,"explicit","","/help"));
        d.put("content","/news").put("id","stripped");
        identify.session().send(event);
        assertThat(commands.poll(5,TimeUnit.SECONDS)).isEqualTo(new QqBotConnection.Message(
                config.getAppId(),GROUP,USER,"stripped","","/news"));
        assertThat(commands).isEmpty();
    }

    @Test
    void identifiesReceivesFragmentedCommandsAndAcknowledgesHeartbeats() throws Exception {
        start();
        Request identify = identify(1000);
        assertThat(connection.connected()).isFalse();
        ready(identify.session());
        assertThat(connection.status()).containsEntry("connecting", false)
                .containsEntry("self", Map.of("user_id", "10001", "nickname", "官方测试机器人"));

        BlockingQueue<QqBotConnection.Message> received = new LinkedBlockingQueue<>();
        connection.onEvent(received::add);
        var event = json.readTree("""
                {"op":0,"t":"GROUP_AT_MESSAGE_CREATE","s":17,"d":{"author":{"member_openid":"%s"},
                  "group_openid":"%s","id":"ROBOT1.0_group","content":" <@!123456789> /help ",
                  "message_scene":{"ext":["msg_idx=REFIDX_x==","auth_token=private"]}}}
                """.formatted(USER, GROUP));
        identify.session().sendFragmented(event);
        assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo(new QqBotConnection.Message(
                config.getAppId(), GROUP, USER, "ROBOT1.0_group", "REFIDX_x==", "/help"));
        assertThat(connection.status()).containsEntry("observedGroups", List.of(GROUP));
        Request heartbeat = server.request(1);
        assertThat(heartbeat.value().path("d").asLong()).isEqualTo(17);
        heartbeat.session().send(json.createObjectNode().put("op", 11));
        server.request(1);
        assertThat(connection.connected()).isTrue();
    }

    @Test
    void reconnectResumesTheLastSequenceAndInvalidSessionFallsBackToIdentify() throws Exception {
        start();
        Request first = identify(45000);
        ready(first.session());
        BlockingQueue<QqBotConnection.Message> received = new LinkedBlockingQueue<>();
        connection.onEvent(received::add);

        first.session().send(json.createObjectNode().put("op", 7));
        server.await(() -> !connection.connected());
        awaitAttempt(2);
        Request resume = server.request(6);
        assertThat(resume.value().path("d")).isEqualTo(json.valueToTree(
                Map.of("token", AUTHORIZATION, "session_id", "test-session", "seq", 1)));
        resume.session().send(json.readTree("""
                {"op":0,"t":"C2C_MESSAGE_CREATE","s":2,"d":{"author":{"user_openid":"%s"},
                  "id":"ROBOT1.0_private","content":"/online"}}
                """.formatted(USER)));
        resume.session().send(json.readTree("""
                {"op":0,"t":"RESUMED","s":3,"d":""}
                """));
        assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo(new QqBotConnection.Message(
                config.getAppId(), null, USER, "ROBOT1.0_private", "", "/online"));
        server.await(connection::connected);

        resume.session().send(json.readTree("""
                {"op":9,"d":false}
                """));
        server.await(() -> !connection.connected());
        awaitAttempt(3);
        ready(server.request(2).session());
        config.setEnabled(false);
        connection.maintain();
        assertThat(connection.status()).containsEntry("connected", false).containsEntry("enabled", false);
    }

    @Test
    void expiredGatewayTokenIsInvalidatedAndTheNextConnectionIdentifiesAgain() throws Exception {
        start();
        Session first = identify(45000).session();
        ready(first);
        // Polling verify(timeout) on this synchronized mock method can hold the
        // very monitor its WebSocket callback needs to report invalidation.
        CountDownLatch invalidated = new CountDownLatch(1);
        doAnswer(call -> { invalidated.countDown(); return null; })
                .when(api).invalidateAuthorization(config, AUTHORIZATION);
        int code = 4004;
        first.frame(8, true, new byte[] {(byte) (code >>> 8), (byte) code});
        assertThat(invalidated.await(2, TimeUnit.SECONDS)).isTrue();
        verify(api).invalidateAuthorization(config, AUTHORIZATION);
        server.await(() -> !connection.connected());
        awaitAttempt(2);
        ready(server.request(2).session());
    }

    private void awaitAttempt(int attempt) throws Exception {
        server.await(() -> {
            connection.maintain();
            return server.accepted.get() == attempt && server.sessions.size() == attempt;
        });
        server.latest().send(json.valueToTree(Map.of("op", 10, "d", Map.of("heartbeat_interval", 45000))));
    }

    private record Request(Session session, JsonNode value) {}

    private static final class Session implements AutoCloseable {
        private final Socket socket;
        private final OutputStream output;
        private final ObjectMapper json;

        private Session(Socket socket, ObjectMapper json) throws IOException {
            this.socket = socket;
            this.output = socket.getOutputStream();
            this.json = json;
        }

        synchronized void send(JsonNode value) throws IOException {
            frame(1, true, json.writeValueAsBytes(value));
        }

        synchronized void sendFragmented(JsonNode value) throws IOException {
            byte[] bytes = json.writeValueAsBytes(value);
            int split = bytes.length / 2;
            frame(1, false, java.util.Arrays.copyOfRange(bytes, 0, split));
            frame(0, true, java.util.Arrays.copyOfRange(bytes, split, bytes.length));
        }

        synchronized void frame(int opcode, boolean last, byte[] payload) throws IOException {
            output.write((last ? 0x80 : 0) | opcode);
            if (payload.length < 126) output.write(payload.length);
            else if (payload.length <= 65535) {
                output.write(126);
                output.write(payload.length >>> 8);
                output.write(payload.length & 255);
            } else {
                output.write(127);
                for (int shift = 56; shift >= 0; shift -= 8) output.write((int) ((long) payload.length >>> shift) & 255);
            }
            output.write(payload);
            output.flush();
        }

        @Override public void close() throws IOException { socket.close(); }
    }

    /** Minimal server used only for local tests; no third-party server or real QQ is involved. */
    private static final class LoopbackGateway implements AutoCloseable {
        private final ServerSocket listener = new ServerSocket();
        private final ExecutorService workers = Executors.newCachedThreadPool();
        private final ObjectMapper json;
        private final AtomicInteger accepted = new AtomicInteger();
        private final List<Session> sessions = new CopyOnWriteArrayList<>();
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        private final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        private final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();
        private volatile boolean stopped;

        private LoopbackGateway(ObjectMapper json) throws IOException {
            this.json = json;
            listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            workers.submit(() -> {
                try {
                    while (!stopped) {
                        Socket socket = listener.accept();
                        sockets.add(socket);
                        workers.submit(() -> serve(socket));
                    }
                } catch (SocketException ignored) {
                    if (!stopped) failures.add(new AssertionError("Local listener stopped unexpectedly"));
                } catch (Exception error) { if (!stopped) failures.add(error); }
            });
        }

        String url() { return "ws://127.0.0.1:" + listener.getLocalPort() + "/websocket"; }
        int authenticatedConnections() { return accepted.get(); }
        Session latest() { return sessions.getLast(); }

        void await(BooleanSupplier condition) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
                assertHealthy();
                Thread.sleep(10);
            }
            assertHealthy();
            assertThat(condition.getAsBoolean()).as("Local QQ gateway connection reaches the expected state").isTrue();
        }

        Request request(int opcode) throws InterruptedException {
            assertHealthy();
            Request request = requests.poll(5, TimeUnit.SECONDS);
            assertHealthy();
            assertThat(request).as("Local gateway opcode " + opcode).isNotNull();
            assertThat(request.value().path("op").asInt()).isEqualTo(opcode);
            return request;
        }

        private void serve(Socket socket) {
            try (socket) {
                socket.setSoTimeout(10000);
                InputStream input = socket.getInputStream();
                String header = handshake(input);
                String[] lines = header.split("\r\n");
                if (!"GET /websocket HTTP/1.1".equals(lines[0])) throw new AssertionError("Unexpected local handshake path");
                Map<String, String> headers = new java.util.HashMap<>();
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon > 0) headers.put(lines[i].substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT), lines[i].substring(colon + 1).trim());
                }
                if (!"websocket".equalsIgnoreCase(headers.get("upgrade"))) throw new AssertionError("Missing WebSocket upgrade");
                String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((headers.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
                socket.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().flush();
                Session session = new Session(socket, json);
                accepted.incrementAndGet();
                sessions.add(session);
                socket.setSoTimeout(0);
                ByteArrayOutputStream text = new ByteArrayOutputStream();
                while (!stopped) {
                    int first = input.read();
                    if (first == -1) return;
                    int second = octet(input);
                    if ((second & 0x80) == 0) throw new AssertionError("Client frames must be masked");
                    long length = second & 127;
                    if (length == 126) length = (octet(input) << 8) | octet(input);
                    else if (length == 127) {
                        length = 0;
                        for (int i = 0; i < 8; i++) length = (length << 8) | octet(input);
                    }
                    if (length < 0 || length > 131072) throw new AssertionError("Unexpected local frame size");
                    byte[] mask = exact(input, 4), payload = exact(input, (int) length);
                    for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
                    int opcode = first & 15;
                    if (opcode == 8) { session.frame(8, true, payload); return; }
                    if (opcode == 9) { session.frame(10, true, payload); continue; }
                    if (opcode == 10) continue;
                    if (opcode != 1 && opcode != 0) throw new AssertionError("Unexpected local frame opcode");
                    text.write(payload);
                    if ((first & 0x80) == 0) continue;
                    JsonNode value = json.readTree(text.toByteArray());
                    text.reset();
                    requests.add(new Request(session, value));
                }
            } catch (SocketException | EOFException ignored) {
                // Client aborts and intentional lifecycle tests close sockets without a close frame.
            } catch (Throwable error) {
                if (!stopped) failures.add(error);
            }
        }

        private static String handshake(InputStream input) throws IOException {
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            int matched = 0;
            byte[] end = {'\r', '\n', '\r', '\n'};
            while (header.size() < 16384) {
                int value = octet(input);
                header.write(value);
                matched = value == end[matched] ? matched + 1 : value == '\r' ? 1 : 0;
                if (matched == end.length) return header.toString(StandardCharsets.ISO_8859_1);
            }
            throw new IOException("Local handshake header was too large");
        }

        private static int octet(InputStream input) throws IOException {
            int value = input.read();
            if (value == -1) throw new EOFException();
            return value;
        }

        private static byte[] exact(InputStream input, int size) throws IOException {
            byte[] value = input.readNBytes(size);
            if (value.length != size) throw new EOFException();
            return value;
        }

        void assertHealthy() {
            Throwable failure = failures.poll();
            if (failure != null) throw new AssertionError("Local gateway stub failed", failure);
        }

        @Override public void close() throws Exception {
            stopped = true;
            listener.close();
            for (Socket socket : sockets) socket.close();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).as("Local sockets and workers close promptly").isTrue();
        }
    }
}
