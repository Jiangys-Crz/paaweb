package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.qqbot.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/admin/qq-bot/governance")
public class AdminQqGovernanceController {
    private final BotGovernanceStore store;
    private final BotIdentityDirectory directory;
    private final BotConfigService configs;
    private final BotGroupNameSync groupInfo;
    private final QqAdvertisementModeration moderation;
    public AdminQqGovernanceController(BotGovernanceStore store, BotIdentityDirectory directory, BotConfigService configs, BotGroupNameSync groupInfo, QqAdvertisementModeration moderation) {
        this.store=store; this.directory=directory; this.configs=configs; this.groupInfo=groupInfo; this.moderation=moderation;
    }
    public record Edit(String appId, boolean joinEnabled, String joinPolicy, boolean recallEnabled, List<String> allowedGroups) {}

    @GetMapping
    public Result<Map<String,Object>> list(HttpServletRequest request) {
        AdminQqBotController.requireSuper(request);
        String appId = Objects.toString(configs.get().getAppId(), "");
        var policies = store.policies(appId);
        var audit = store.recent(appId);
        Set<String> groups = new LinkedHashSet<>(), users = new LinkedHashSet<>();
        policies.forEach(p -> groups.add(p.groupId()));
        audit.forEach(a -> { groups.add(a.groupId()); users.add(a.userId()); });
        return Result.success(Map.of("appId",appId,"policies",policies,"records",audit,
                "groups",directory.groups(appId,groups),"users",directory.users(appId,users),
                "memberCards",directory.memberCards(appId,groups,users), "capabilities",groupInfo.capabilities(appId)));
    }
    @PutMapping("/{groupId}")
    public Result<String> save(@PathVariable String groupId, @RequestBody Edit edit, HttpServletRequest request) {
        AdminQqBotController.requireSuper(request);
        store.save(edit.appId(), new BotGovernanceStore.Policy(groupId,edit.joinEnabled(),edit.joinPolicy(),edit.recallEnabled(),edit.allowedGroups()));
        moderation.policyChanged(edit.appId(),groupId);
        return Result.success("群策略已保存");
    }
}
