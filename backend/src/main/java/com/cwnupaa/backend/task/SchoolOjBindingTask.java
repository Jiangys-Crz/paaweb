package com.cwnupaa.backend.task;

import com.cwnupaa.backend.service.SchoolOjBindingService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class SchoolOjBindingTask {
    private static final Logger log = LoggerFactory.getLogger(SchoolOjBindingTask.class);
    private final SchoolOjBindingService bindings;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("school-oj-binding").factory());

    public SchoolOjBindingTask(SchoolOjBindingService bindings) {
        this.bindings = bindings;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        worker.scheduleAtFixedRate(() -> {
            try {
                bindings.refreshAll();
            } catch (RuntimeException e) {
                log.warn("School OJ binding sync failed ({})", e.getClass().getSimpleName());
            }
        }, 20, TimeUnit.HOURS.toSeconds(1), TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }
}
