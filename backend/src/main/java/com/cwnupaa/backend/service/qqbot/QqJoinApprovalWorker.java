package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class QqJoinApprovalWorker {
    private static final Logger log = LoggerFactory.getLogger(QqJoinApprovalWorker.class);
    private record Page(String cursor, Instant nextPoll, boolean retry) {}
    private final Map<String, Page> pages = new HashMap<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            r -> { Thread worker = new Thread(r, "qq-join-review"); worker.setDaemon(true); return worker; });
    private final BotConfigService configs;
    private final BotGovernanceStore rules;
    private final QqBotApi api;
    private final BotModerationClassifier classifier;
    private final BotIdentityDirectory directory;
    private final ObjectMapper json;
    private String lastApp;
    private String lastGroup = "";
    private long nextWriteNanos;

    public QqJoinApprovalWorker(BotConfigService configs, BotGovernanceStore rules, QqBotApi api,
                                BotModerationClassifier classifier, BotIdentityDirectory directory, ObjectMapper json) {
        this.configs = configs;
        this.rules = rules;
        this.api = api;
        this.classifier = classifier;
        this.directory = directory;
        this.json = json;
    }

    @PostConstruct
    void start() {
        executor.scheduleWithFixedDelay(() -> {
            try { poll(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (RuntimeException e) { log.warn("QQ群入群审核暂不可用（{}）", e.getClass().getSimpleName()); }
        }, 15, 4, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    void poll() throws InterruptedException {
        poll(Instant.now());
    }

    void poll(Instant now) throws InterruptedException {
        BotConfig bot = configs.get();
        if (!bot.isEnabled() || !BotValidation.isAppId(bot.getAppId())) { pages.clear(); return; }
        String appId = bot.getAppId();
        if (!appId.equals(lastApp)) { pages.clear(); lastGroup = ""; lastApp = appId; }
        List<BotGovernanceStore.Policy> enabled = rules.joinPolicies(appId);
        Set<String> active = new HashSet<>();
        enabled.forEach(p -> active.add(p.groupId()));
        pages.keySet().retainAll(active);
        var ready = enabled.stream().filter(p -> !pages.containsKey(p.groupId()) || !pages.get(p.groupId()).nextPoll().isAfter(now)).toList();
        if (ready.isEmpty()) return;
        var policy = ready.stream().filter(p -> p.groupId().compareTo(lastGroup) > 0).findFirst().orElse(ready.getFirst());
        String group = policy.groupId();
        lastGroup = group;
        var old = pages.get(group);
        String cursor = old == null ? "" : old.cursor();
        // Revisit from the newest requests after a complete cycle or an upstream error.
        pages.put(group, new Page("", now.plusSeconds(60), false));
        String path = "/v2/groups/" + BotValidation.group(group);
        JsonNode result;
        try {
            var state = api.authenticated(bot, "查询群内审核权限", path + "/bot_state", null);
            String role = state.path("member_role").asText("");
            if (!"admin".equals(role) && !"owner".equals(role)) {
                problem(appId, group, "member".equals(role)
                        ? "机器人在本群为普通成员，请将机器人设为群管理员后开启入群审批"
                        : "QQ 未返回可识别的机器人群内角色，无法检查入群申请");
                return;
            }
            String query = "?limit=2" + (cursor.isEmpty() ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
            result = api.authenticated(bot, "读取入群申请", path + "/join_request_list" + query, null);
        } catch (QqBotApi.ApiException e) {
            if (e.isTransientReadFailure()) {
                if (old == null || !old.retry()) {
                    // Keep this cursor and give other groups their turn before retrying the read.
                    pages.put(group, new Page(cursor, now.plusSeconds(60), true));
                    return;
                }
                pages.put(group, new Page("", now.plusSeconds(180), false));
            }
            problem(appId, group, e.getMessage());
            return;
        }
        var list = result.path("list");
        if (!list.isArray() || list.size() > 50) {
            problem(appId, group, "QQ 入群申请列表结构异常");
            return;
        }
        for (JsonNode row : list) {
            if (Thread.currentThread().isInterrupted() || !current(bot, policy)) return;
            review(bot, policy, row, path);
        }
        String next = result.path("next_cursor").asText("");
        if (!next.isBlank()) {
            if (next.length() > 1024 || next.equals(cursor)) problem(appId, group, "QQ 入群申请列表分页未推进");
            else pages.put(group, new Page(next, now, false));
        }
    }

    private void problem(String appId, String group, String reason) {
        if (!rules.getPolicy(appId, group).joinEnabled()) return;
        String event = "poll:" + LocalDate.now(ZoneId.of("Asia/Shanghai")) + ":" + reason;
        if (rules.claim(appId, group, "", "join", event)) rules.finish(appId, group, "join", event, "failed", reason);
    }

    private boolean current(BotConfig original, BotGovernanceStore.Policy policy) {
        BotConfig bot = configs.get();
        if (!bot.isEnabled() || !Objects.equals(original.getAppId(), bot.getAppId())) return false;
        var latest = rules.getPolicy(bot.getAppId(), policy.groupId());
        return latest.joinEnabled() && latest.joinPolicy().equals(policy.joinPolicy());
    }

    private void review(BotConfig bot, BotGovernanceStore.Policy policy, JsonNode row, String path) throws InterruptedException {
        String id = row.path("join_request_id").asText(""), user = row.path("member_openid").asText("");
        if (id.isBlank() || id.length() > 2048 || !BotValidation.isGroupOpenId(user)) return;
        String app = bot.getAppId(), group = policy.groupId();
        directory.observed(new BotIdentityDirectory.Observation(app, "user", user, row.path("username").textValue(), true));
        if (!rules.claim(app, group, user, "join", id)) return;
        String outcome = "manual", reason = "申请缺少可核验的完整回答或含风险提示";
        try {
            String evidence = evidence(row);
            if (evidence != null) {
                var verdict = classifier.reviewJoin(policy.joinPolicy(), evidence);
                reason = "需要管理员核实";
                if (verdict == BotModerationClassifier.Decision.APPROVE || verdict == BotModerationClassifier.Decision.REJECT) {
                    long delay = nextWriteNanos - System.nanoTime();
                    if (delay > 0) TimeUnit.NANOSECONDS.sleep(delay);
                    if (current(bot, policy)) {
                        boolean approve = verdict == BotModerationClassifier.Decision.APPROVE;
                        var body = json.createObjectNode().put("op", approve ? "approve" : "decline").put("join_request_id", id);
                        nextWriteNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1100);
                        api.authenticated(bot, "处理入群申请", path + "/approval_join_request/" + user, body);
                        outcome = approve ? "approved" : "declined";
                        reason = approve ? "符合当前入群规则" : "命中当前入群规则的拒绝条件";
                    } else reason = "群策略或机器人已变更";
                }
            }
        } catch (QqBotApi.ApiException e) {
            outcome = "failed"; reason = e.getMessage() + " 请核实申请状态";
        } catch (RuntimeException e) {
            outcome = "failed"; reason = "审核服务或 QQ 接口异常，请在 QQ 核实申请状态";
        } finally {
            rules.finish(app, group, "join", id, outcome, reason);
        }
    }

    String evidence(JsonNode row) {
        if (row.path("bot").asBoolean(false) || !row.path("risk_tips").asText("").isBlank()) return null;
        JsonNode info = row.path("verify_info");
        String mode = info.path("method").asText("");
        var evidence = json.createObjectNode().put("method", mode);
        if ("verify_message".equals(mode)) {
            String answer = info.path("verify_message").textValue();
            if (answer == null || answer.isBlank()) return null;
            evidence.put("verify_message", answer);
        } else if ("admin_review_qa".equals(mode)) {
            var qa = info.path("review_qa_list");
            if (!qa.isArray() || qa.isEmpty() || qa.size() > 20) return null;
            var answers = evidence.putArray("review_qa_list");
            for (var item : qa) {
                String question = item.path("question").textValue(), answer = item.path("answer").textValue();
                if (question == null || question.isBlank() || answer == null || answer.isBlank()) return null;
                answers.addObject().put("question", question).put("answer", answer);
            }
        } else return null;
        String encoded = evidence.toString();
        return encoded.length() <= 4000 ? encoded : null;
    }
}
