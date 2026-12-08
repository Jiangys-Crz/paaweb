package com.cwnupaa.backend.task;

import com.cwnupaa.backend.service.IdentityReviewService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class IdentityReviewTask implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(IdentityReviewTask.class);

    private final IdentityReviewService reviews;
    private volatile long idleUntil;
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "identity-review");
                thread.setDaemon(true);
                return thread;
            });

    public IdentityReviewTask(IdentityReviewService reviews) {
        this.reviews = reviews;
    }

    @Scheduled(fixedDelayString = "${identity-review.poll-ms:3000}")
    public void dispatch() {
        long nextPoll = idleUntil;
        if (nextPoll != 0 && System.nanoTime() - nextPoll < 0) return;
        try {
            worker.execute(() -> {
                try {
                    idleUntil = reviews.reviewNext() ? 0 : System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
                } catch (Exception e) {
                    log.warn("实名认证任务处理失败，将在下轮重新检查 ({})", e.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException busy) {
            // Busy work stays queued in the database.
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
