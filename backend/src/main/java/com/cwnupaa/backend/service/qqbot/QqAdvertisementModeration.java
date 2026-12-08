package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.BotGovernanceStore.Policy;
import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;

@Service
public class QqAdvertisementModeration {
    private static final Logger log = LoggerFactory.getLogger(QqAdvertisementModeration.class);
    private static final int PARALLEL_REVIEWS = 6;
    private final BotConfigService config;
    private final BotGovernanceStore store;
    private final BotModerationClassifier ai;
    private final QqBotApi api;
    private final QqBotConnection gateway;
    private final BotAdFragments fragments = new BotAdFragments();
    private final BotConversationInbox inbox = new BotConversationInbox();
    private final Semaphore available = new Semaphore(PARALLEL_REVIEWS);
    private final LongAdder reviewed = new LongAdder();
    private final LongAdder aiRequests = new LongAdder();
    private final LongAdder skippedProtected = new LongAdder();
    private final LongAdder skipped = new LongAdder();
    private final LongAdder missed = new LongAdder();
    private final ExecutorService workers = Executors.newFixedThreadPool(PARALLEL_REVIEWS,
            Thread.ofPlatform().daemon().name("qq-ad-review-",0).factory());
    private final ThreadPoolExecutor intake = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024),Thread.ofPlatform().daemon().name("qq-ad-intake").factory());
    private final ScheduledExecutorService dispatcher = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("qq-ad-dispatch").factory());
    private record GroupScope(String appId,String groupId) {}
    private final Cache<GroupScope,Policy> intakePolicies = Caffeine.newBuilder()
            .maximumSize(2048).expireAfterWrite(Duration.ofSeconds(5)).build();

    public QqAdvertisementModeration(BotConfigService config,BotGovernanceStore store,BotModerationClassifier ai,
                                     QqBotApi api,QqBotConnection gateway) {
        this.config=config; this.store=store; this.ai=ai; this.api=api; this.gateway=gateway;
    }

    @PostConstruct void start() {
        dispatcher.scheduleWithFixedDelay(this::dispatch,100,200,TimeUnit.MILLISECONDS);
        gateway.onGroupMessage(message -> {
            try {
                intake.execute(() -> {
                    try { collect(message); }
                    catch (RuntimeException failure) { missed.increment(); }
                });
            } catch (RejectedExecutionException saturation) { missed.increment(); }
        });
    }

    @PreDestroy void stop() {
        dispatcher.shutdownNow();
        intake.shutdownNow();
        workers.shutdownNow();
    }

    void collect(GroupMessage message) {
        if (!recent(message,Instant.now())) return;
        var current=config.get();
        if (!current.isEnabled() || !Objects.equals(current.getAppId(),message.appId())) return;
        Policy policy=intakePolicies.get(new GroupScope(message.appId(),message.groupId()),
                key -> store.getPolicy(key.appId(),key.groupId()));
        if (policy==null || !policy.recallEnabled()) return;
        // These markers protect a recall in flight. They do not determine the AI verdict.
        fragments.observeNumberContext(message);
        fragments.observeAssociationNotice(message);
        if (BotModerationClassifier.reportingPreface(message.content())) fragments.noteReport(message);
        inbox.offer(message);
    }

    private void dispatch() {
        while (available.tryAcquire()) {
            var batch=inbox.poll();
            if (batch==null) { available.release(); return; }
            try {
                workers.execute(() -> {
                    try { review(batch); }
                    catch (RuntimeException failure) { missed.increment(); }
                    finally { inbox.done(batch); available.release(); }
                });
            } catch (RejectedExecutionException stopped) {
                inbox.done(batch); available.release(); return;
            }
        }
    }

    @Scheduled(fixedDelay=60000) void report() {
        fragments.expire();
        var stats=inbox.stats();
        log.info("QQ AI moderation accepted={} reviewed={} aiRequests={} skippedNoReviewableContent={} skippedProtected={} queued={} inFlight={} expired={} saturated={} errors={} cards={}",
                stats.accepted(),reviewed.sum(),aiRequests.sum(),skipped.sum(),skippedProtected.sum(),stats.queued(),stats.inFlight(),stats.expired(),stats.saturated(),missed.sum(),gateway.cardMessageCounts());
    }

    public void policyChanged(String appId,String groupId) {
        intakePolicies.invalidate(new GroupScope(appId,groupId));
        fragments.clear(appId,groupId);
        inbox.clear(appId,groupId);
    }

    private static boolean recent(GroupMessage m,Instant now) {
        return m!=null && m.sentAt()!=null && !m.sentAt().isAfter(now.plusSeconds(5))
                && m.sentAt().isAfter(now.minusSeconds(116));
    }

    private Policy activePolicy(GroupMessage m) {
        BotConfig current=config.get();
        if (!current.isEnabled() || !Objects.equals(current.getAppId(),m.appId())) return null;
        Policy policy=store.getPolicy(m.appId(),m.groupId());
        return policy!=null && policy.recallEnabled() ? policy : null;
    }

    void review(BotConversationInbox.Batch batch) {
        var parts=batch.context();
        if (!BotModerationClassifier.needsAdReview(parts,batch.fresh())) {
            skipped.add(batch.fresh().size());
            return;
        }
        if (batch.fresh().stream().allMatch(BotModerationClassifier::independentlyProtected)) {
            skippedProtected.add(batch.fresh().size());
            return;
        }
        GroupMessage first=parts.getFirst();
        Instant now=Instant.now();
        if (batch.fresh().stream().noneMatch(m -> recent(m,now))) return;
        Policy policy=activePolicy(first);
        if (policy==null) return;
        aiRequests.increment();
        var decision=ai.judgeConversation(parts,policy.allowedGroups());
        if (decision.unavailable() && first.sentAt().isAfter(Instant.now().minusSeconds(70))
                && policy.equals(activePolicy(first)) && !Thread.currentThread().isInterrupted()) {
            aiRequests.increment();
            decision=ai.judgeConversation(parts,policy.allowedGroups());
        }
        if (decision.unavailable()) missed.add(batch.fresh().size());
        else reviewed.add(batch.fresh().size());
        if (decision.uncertain() || decision.unavailable()) {
            var suspect=selectedMessages(batch,decision.suspectedParts());
            // Keep the existing manual-review fallback for identifiable invitations when the model has no usable verdict.
            if (decision.suspectedParts().isEmpty() && (parts.size()==1 ? BotModerationClassifier.adCandidate(first,policy.allowedGroups())
                    : BotModerationClassifier.fragmentCandidate(parts,policy.allowedGroups()))) suspect=parts;
            if (!suspect.isEmpty() && !protectedEvidence(suspect) && policy.equals(activePolicy(first))) {
                GroupMessage original=suspect.getFirst();
                String key=suspect.size()==1 ? original.messageId() : combinedKey("review:",suspect);
                if (store.claimAdvert(original,key)) store.finish(original.appId(),original.groupId(),"advert",key,"manual",
                        decision.unavailable() ? "AI 暂不可用，已保留原消息" : "AI 未能确认群推广，已保留原消息");
            }
            return;
        }
        var evidence=selectedMessages(batch,decision.selected());
        if (evidence.isEmpty() || !BotModerationClassifier.hasActionableAdEvidence(parts,evidence)
                || !BotModerationClassifier.cardEvidenceAllowsRecall(evidence,policy.allowedGroups())
                || protectedEvidence(evidence)) return;
        String caseId=evidence.size()==1 ? null : combinedKey("fragments:",evidence);
        if (caseId!=null && !store.claimAdvert(evidence.getFirst(),caseId)) return;
        int recalled=0;
        try {
            for (GroupMessage m:evidence) {
                if (!recent(m,Instant.now())) continue;
                if (protectedEvidence(evidence) || !policy.equals(activePolicy(m))) break;
                if (!store.claimAdvertFragment(m)) continue;
                var result=recall(m,policy,evidence);
                store.finish(m.appId(),m.groupId(),"advert",m.messageId(),result.outcome(),result.reason());
                if ("recalled".equals(result.outcome())) recalled++;
            }
        } finally {
            if (caseId!=null) store.finish(first.appId(),first.groupId(),"advert",caseId,
                    recalled==evidence.size() ? "recalled" : "manual",
                    "AI 确认 "+evidence.size()+" 条消息涉及群推广，本次确认撤回 "+recalled+" 条");
        }
    }

    private static List<GroupMessage> selectedMessages(BotConversationInbox.Batch batch,List<Integer> indices) {
        var parts=batch.context();
        if (indices.isEmpty() || new HashSet<>(indices).size()!=indices.size()
                || indices.stream().anyMatch(i -> i==null || i<0 || i>=parts.size())) return List.of();
        var selected=indices.stream().sorted().map(parts::get).toList();
        return selected.stream().anyMatch(batch.fresh()::contains) ? selected : List.of();
    }

    private static String combinedKey(String prefix,List<GroupMessage> messages) {
        return prefix+messages.stream().map(m -> m.messageId().length()+":"+m.messageId()).collect(Collectors.joining());
    }

    private boolean protectedEvidence(List<GroupMessage> evidence) {
        return evidence.stream().anyMatch(m -> BotModerationClassifier.independentlyProtected(m)
                || fragments.nearAssociationNotice(m) || fragments.nearReport(m))
                || BotModerationClassifier.associationNotice(BotAdFragments.joined(evidence).content())
                || fragments.hasNumberContext(evidence);
    }

    private record RecallResult(String outcome,String reason) {}
    private RecallResult recall(GroupMessage m,Policy policy,List<GroupMessage> evidence) {
        BotConfig current=config.get();
        if (!Objects.equals(current.getAppId(),m.appId()) || !current.isEnabled() || !recent(m,Instant.now())
                || !policy.equals(store.getPolicy(m.appId(),m.groupId())))
            return new RecallResult("manual","策略已变更或超过撤回时限，保留原消息");
        if (protectedEvidence(evidence)) return new RecallResult("kept","识别到受保护的群消息，已保留");
        try {
            api.recallGroupMessage(current,m.groupId(),m.messageId());
            return new RecallResult("recalled","AI 确认该消息为群推广，已撤回");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new RecallResult("failed","处理已中断，请在 QQ 中核对");
        } catch (QqBotApi.ApiException failure) {
            if (failure.code()==40064009 || failure.code()==40064010)
                return new RecallResult("recalled","QQ 确认消息已被撤回");
            return new RecallResult("failed",failure.getMessage());
        }
    }
}
