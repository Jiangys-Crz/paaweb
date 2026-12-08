package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.time.Instant;
import java.util.List;
import static org.mockito.Mockito.*;

class BotJoinApprovalTests {
    private static final String APP = "1234", GROUP = "G0011223344556677", USER = "U0011223344556677";
    private static final String BASE = "/v2/groups/" + GROUP, LIST = BASE + "/join_request_list?limit=2";
    private final ObjectMapper json = new ObjectMapper();
    private final BotConfig bot = new BotConfig();
    private final BotConfigService configs = mock(BotConfigService.class);
    private final BotGovernanceStore store = mock(BotGovernanceStore.class);
    private final QqBotApi api = mock(QqBotApi.class);
    private final BotModerationClassifier ai = mock(BotModerationClassifier.class);
    private final BotIdentityDirectory directory = mock(BotIdentityDirectory.class);
    private final QqJoinApprovalWorker worker = new QqJoinApprovalWorker(configs,store,api,ai,directory,json);
    private final BotGovernanceStore.Policy policy = new BotGovernanceStore.Policy(GROUP,true,"本校学生",false,List.of());

    @BeforeEach void setup() throws Exception {
        bot.setAppId(APP);
        bot.setEnabled(true);
        when(configs.get()).thenReturn(bot);
        when(store.joinPolicies(APP)).thenReturn(List.of(policy));
        when(store.getPolicy(APP,GROUP)).thenReturn(policy);
        when(store.claim(eq(APP),eq(GROUP),eq(USER),eq("join"),anyString())).thenReturn(true);
        when(api.authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull())).thenReturn(json.createObjectNode().put("member_role","admin"));
    }

    @AfterEach void cleanup() { worker.stop(); }

    private ObjectNode applicant(String id) {
        ObjectNode row = json.createObjectNode().put("join_request_id",id).put("member_openid",USER).put("username","测试昵称");
        row.putObject("verify_info").put("method","verify_message").put("verify_message","我是本校学生");
        return row;
    }

    private ObjectNode page(String cursor,ObjectNode... rows) {
        ObjectNode page = json.createObjectNode().put("next_cursor",cursor);
        page.putArray("list").addAll(List.of(rows));
        return page;
    }

    @ParameterizedTest @EnumSource(value=BotModerationClassifier.Decision.class, names={"APPROVE","REJECT"})
    void sendsOnlyOfficialDecisionAndRequestId(BotModerationClassifier.Decision decision) throws Exception {
        var row=applicant("pending-token");
        when(api.authenticated(eq(bot),anyString(),eq(LIST),isNull())).thenReturn(page("",row));
        when(ai.reviewJoin(policy.joinPolicy(),worker.evidence(row))).thenReturn(decision);
        worker.poll();
        boolean approve = decision == BotModerationClassifier.Decision.APPROVE;
        verify(api).authenticated(eq(bot),anyString(),eq(BASE+"/approval_join_request/"+USER),
                eq(json.createObjectNode().put("op",approve ? "approve":"decline").put("join_request_id","pending-token")));
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),eq("pending-token"),eq(approve?"approved":"declined"),anyString());
    }

    @Test void riskMissingAnswersDuplicatesAndPagination() throws Exception {
        var risky=applicant("risk").put("risk_tips","平台风险提示");
        var missing=applicant("empty");
        missing.putObject("verify_info").put("method","admin_review_qa").putArray("review_qa_list")
                .addObject().put("question","为什么申请？").put("answer"," ");
        var duplicate=applicant("repeat");
        when(store.claim(APP,GROUP,USER,"join","repeat")).thenReturn(false);
        when(api.authenticated(eq(bot),anyString(),eq(LIST),isNull())).thenReturn(page("next/+",risky,missing));
        when(api.authenticated(eq(bot),anyString(),eq(LIST+"&cursor=next%2F%2B"),isNull())).thenReturn(page("",duplicate));
        worker.poll(); worker.poll(); worker.poll();
        verify(api,times(1)).authenticated(eq(bot),anyString(),eq(LIST+"&cursor=next%2F%2B"),isNull());
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),eq("empty"),eq("manual"),anyString());
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),eq("risk"),eq("manual"),anyString());
        verifyNoInteractions(ai);
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/approval_join_request/"),any());
    }

    @Test void botWithoutManagerRoleSkipsListAndApproval() throws Exception {
        when(api.authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull())).thenReturn(json.createObjectNode().put("member_role","member"));
        worker.poll();
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/join_request_list"),any());
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/approval_join_request/"),any());
        verifyNoInteractions(ai);
    }

    private QqBotApi.ApiException failure(String message, boolean transientReadFailure) {
        var failure = mock(QqBotApi.ApiException.class);
        when(failure.getMessage()).thenReturn(message);
        when(failure.isTransientReadFailure()).thenReturn(transientReadFailure);
        return failure;
    }

    @Test void failedListReadRetriesSamePageWithoutBlockingAnotherGroupOrCreatingIncident() throws Exception {
        String other = "G1122334455667788";
        var otherPolicy = new BotGovernanceStore.Policy(other,true,"本校学生",false,List.of());
        when(store.joinPolicies(APP)).thenReturn(List.of(policy,otherPolicy));
        when(api.authenticated(eq(bot),anyString(),eq("/v2/groups/"+other+"/bot_state"),isNull()))
                .thenReturn(json.createObjectNode().put("member_role","owner"));
        when(api.authenticated(eq(bot),anyString(),eq("/v2/groups/"+other+"/join_request_list?limit=2"),isNull())).thenReturn(page(""));
        when(api.authenticated(eq(bot),anyString(),eq(LIST),isNull())).thenReturn(page("cursor/+"));
        String secondPage = LIST+"&cursor=cursor%2F%2B";
        var timeout = failure("读取入群申请失败，QQ 接口超时。", true);
        when(api.authenticated(eq(bot),anyString(),eq(secondPage),isNull())).thenThrow(timeout).thenReturn(page(""));
        Instant now = Instant.parse("2026-12-03T01:00:00Z");
        worker.poll(now);                    // First group's first page.
        worker.poll(now.plusSeconds(4));     // Other group gets its regular turn.
        worker.poll(now.plusSeconds(8));     // Second page times out.
        worker.poll(now.plusSeconds(64));    // Other group remains eligible during the retry delay.
        verify(api,times(2)).authenticated(eq(bot),anyString(),eq("/v2/groups/"+other+"/bot_state"),isNull());
        verify(api,times(1)).authenticated(eq(bot),anyString(),eq(secondPage),isNull());
        worker.poll(now.plusSeconds(68));
        verify(api,times(2)).authenticated(eq(bot),anyString(),eq(secondPage),isNull());
        verify(store,never()).claim(anyString(),anyString(),anyString(),anyString(),anyString());
        verifyNoInteractions(ai);
    }

    @Test void exhaustedTransientRetriesCreateOneDiagnosticAndBackOff() throws Exception {
        String detail = "查询群内审核权限失败，QQ 接口超时。";
        var timeout = failure(detail,true);
        when(api.authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull())).thenThrow(timeout);
        when(store.claim(eq(APP),eq(GROUP),eq(""),eq("join"),anyString())).thenReturn(true);
        Instant now = Instant.parse("2026-12-03T01:00:00Z");
        worker.poll(now);
        verify(store,never()).claim(anyString(),anyString(),anyString(),anyString(),anyString());
        worker.poll(now.plusSeconds(60));
        worker.poll(now.plusSeconds(239));
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),startsWith("poll:"),eq("failed"),eq(detail));
        verify(api,times(2)).authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull());
        verifyNoInteractions(ai);
    }

    @Test void permanentPermissionFailureRecordsDiagnosticImmediately() throws Exception {
        String detail = "查询群内审核权限失败（HTTP 403，QQ 错误码 11253），请检查接口权限。";
        var forbidden = failure(detail,false);
        when(api.authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull())).thenThrow(forbidden);
        when(store.claim(eq(APP),eq(GROUP),eq(""),eq("join"),anyString())).thenReturn(true);
        worker.poll();
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),startsWith("poll:"),eq("failed"),eq(detail));
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/join_request_list"),any());
    }

    @Test void missingRoleCreatesDiagnosticWithoutReadingOrWritingAnApplication() throws Exception {
        when(api.authenticated(eq(bot),anyString(),eq(BASE+"/bot_state"),isNull())).thenReturn(json.createObjectNode());
        when(store.claim(eq(APP),eq(GROUP),eq(""),eq("join"),anyString())).thenReturn(true);
        worker.poll();
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),startsWith("poll:"),eq("failed"),contains("未返回可识别"));
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/join_request_list"),any());
    }

    @Test void uncertainWriteFailsOnlyThatApplicationAndIsNeverRetried() throws Exception {
        var row=applicant("pending");
        var timeout = failure("处理入群申请失败，QQ 接口超时。",true);
        when(api.authenticated(eq(bot),anyString(),eq(LIST),isNull())).thenReturn(page("",row));
        when(ai.reviewJoin(anyString(),anyString())).thenReturn(BotModerationClassifier.Decision.APPROVE);
        when(api.authenticated(eq(bot),anyString(),contains("/approval_join_request/"),notNull())).thenThrow(timeout);
        when(store.claim(APP,GROUP,USER,"join","pending")).thenReturn(true,false);
        Instant now = Instant.parse("2026-12-03T01:00:00Z");
        worker.poll(now);
        worker.poll(now.plusSeconds(60));
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),eq("pending"),eq("failed"),contains("请核实申请状态"));
        verify(api,times(1)).authenticated(eq(bot),anyString(),contains("/approval_join_request/"),notNull());
        verify(store,never()).claim(eq(APP),eq(GROUP),eq(""),eq("join"),anyString());
    }

    @Test void changedPolicyAfterAiNeverPosts() throws Exception {
        var row=applicant("pending");
        when(api.authenticated(eq(bot),anyString(),eq(LIST),isNull())).thenReturn(page("",row));
        when(ai.reviewJoin(anyString(),anyString())).thenAnswer(call->{
            when(store.getPolicy(APP,GROUP)).thenReturn(new BotGovernanceStore.Policy(GROUP,true,"换了规则",false,List.of()));
            return BotModerationClassifier.Decision.APPROVE;
        });
        worker.poll();
        verify(store).finish(eq(APP),eq(GROUP),eq("join"),eq("pending"),eq("manual"),anyString());
        verify(api,never()).authenticated(eq(bot),anyString(),contains("/approval_join_request/"),any());
    }
}
