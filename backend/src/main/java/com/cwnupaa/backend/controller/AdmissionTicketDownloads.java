package com.cwnupaa.backend.controller;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Keeps PDF work off servlet threads, with a fixed upper bound on waiting requests. */
@Component
public class AdmissionTicketDownloads implements DisposableBean {
    private static final long REQUEST_TIMEOUT_MILLIS = 20_000L;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(48), work -> new Thread(work, "admission-ticket-pdf"));

    public AdmissionTicketDownloads() {
        workers.allowCoreThreadTimeOut(true);
    }

    DeferredResult<ResponseEntity<?>> submit(Supplier<ResponseEntity<?>> render) {
        var result = new DeferredResult<ResponseEntity<?>>(REQUEST_TIMEOUT_MILLIS);
        var job = new FutureTask<Void>(() -> {
            if (!result.isSetOrExpired()) {
                try { result.setResult(render.get()); }
                catch (RuntimeException failure) { result.setErrorResult(failure); }
            }
            return null;
        });
        result.onTimeout(() -> {
            if (result.setResult(busy())) cancelWaiting(job);
        });
        result.onCompletion(() -> cancelWaiting(job));
        try { workers.execute(job); }
        catch (RejectedExecutionException saturated) { result.setResult(busy()); }
        return result;
    }

    private void cancelWaiting(FutureTask<Void> job) {
        if (workers.remove(job)) job.cancel(false);
    }

    private static ResponseEntity<String> busy() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "3").contentType(MediaType.TEXT_PLAIN)
                .body("参赛证明正在集中生成，请稍后重试");
    }

    @Override
    public void destroy() {
        workers.shutdownNow();
    }
}
