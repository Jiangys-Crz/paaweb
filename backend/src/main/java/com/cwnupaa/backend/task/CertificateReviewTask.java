package com.cwnupaa.backend.task;

import com.cwnupaa.backend.service.CertificateReviewService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class CertificateReviewTask {
    private static final Logger log = LoggerFactory.getLogger(CertificateReviewTask.class);
    private final CertificateReviewService reviews;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("certificate-image-review").factory());

    public CertificateReviewTask(CertificateReviewService reviews) { this.reviews = reviews; }
    @PostConstruct void start() {
        worker.scheduleWithFixedDelay(() -> {
            try { reviews.reviewNext(); }
            catch (RuntimeException failure) { log.warn("证书自动审核暂缓 ({})", failure.getClass().getSimpleName()); }
        },10,5,TimeUnit.SECONDS);
    }
    @PreDestroy void stop() { worker.shutdownNow(); }
}
