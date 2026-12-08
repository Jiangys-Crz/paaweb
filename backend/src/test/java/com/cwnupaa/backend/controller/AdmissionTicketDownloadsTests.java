package com.cwnupaa.backend.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class AdmissionTicketDownloadsTests {
    @Test
    void admitsFiftySimultaneousRequestsWithoutGrowingTheRenderPool() throws Exception {
        var downloads = new AdmissionTicketDownloads();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        Supplier<ResponseEntity<?>> render = () -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("render did not resume");
                return ResponseEntity.ok(new byte[]{1});
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } finally {
                active.decrementAndGet();
            }
        };
        try {
            var results = new ArrayList<CompletableFuture<ResponseEntity<?>>>();
            for (int index = 0; index < 50; index++) {
                var future = new CompletableFuture<ResponseEntity<?>>();
                downloads.submit(render).setResultHandler(result -> future.complete((ResponseEntity<?>) result));
                results.add(future);
            }
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            var rejected = (ResponseEntity<?>) downloads.submit(render).getResult();
            assertThat(rejected.getStatusCode().value()).isEqualTo(429);
            assertThat(rejected.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("3");
            release.countDown();
            for (var future : results) assertThat(future.get(3, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(200);
            assertThat(peak).hasValue(2);
        } finally {
            release.countDown();
            downloads.destroy();
        }
    }
}
