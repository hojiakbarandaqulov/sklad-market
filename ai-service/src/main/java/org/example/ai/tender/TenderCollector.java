package org.example.ai.tender;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
class TenderCollector {
    private static final Logger log = LoggerFactory.getLogger(TenderCollector.class);
    private final Map<Integer, TenderSource> sources;
    private final TenderStore store;
    private final TenderInventory inventory;
    private final TenderSms sms;
    private final boolean enabled;
    private final java.util.concurrent.ScheduledExecutorService workers = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("ai-tenders-", 0).factory());

    TenderCollector(List<TenderSource> sourceList, TenderStore store, TenderInventory inventory, TenderSms sms,
                    @Value("${ai.tenders.enabled:false}") boolean enabled) {
        Map<Integer, TenderSource> map = new TreeMap<>();
        for (TenderSource source : sourceList) {
            for (int kind : source.kinds()) map.put(kind, source);
        }
        this.sources = Collections.unmodifiableMap(map);
        this.store = store;
        this.inventory = inventory;
        this.sms = sms;
        this.enabled = enabled;
    }

    @PostConstruct
    void start() {
        if (!enabled) return;
        workers.scheduleWithFixedDelay(() -> run(this::collect), 5, 30, TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(() -> run(() -> {
            for (var owner : store.waiting()) store.match(owner);
        }), 15, 15, TimeUnit.SECONDS);
        if (sms.available()) workers.scheduleWithFixedDelay(() -> run(sms::deliver), 20, 3, TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(() -> run(store::cleanup), 1, 30, TimeUnit.MINUTES);
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }

    void collect() throws InterruptedException {
        for (var entry : sources.entrySet()) {
            int kind = entry.getKey();
            TenderSource source = entry.getValue();
            if (!store.claim(kind)) continue;
            try {
                store.replace(kind, source.scan(kind), source.completeOnScan(kind), source.refreshMinutes(kind));
            } catch (IOException | RuntimeException ex) {
                log.warn("Tender feed {} ({}) unavailable: {}. Keeping previous scan.",
                        kind, source.getClass().getSimpleName(), ex.getMessage());
            }
        }
        int completed = 0;
        Set<Integer> failedKinds = new HashSet<>();
        for (int i = 0; i < 60; i++) {
            var pending = store.nextPending(failedKinds);
            if (pending.isEmpty()) break;
            TenderSource source = sources.get(pending.get().kind());
            if (source == null) {
                failedKinds.add(pending.get().kind());
                continue;
            }
            try {
                TenderLot detailed = source.details(pending.get().kind(), pending.get().lot());
                if (store.details(pending.get().lot(), detailed)) completed++;
            } catch (IOException | RuntimeException ex) {
                log.warn("Tender details unavailable for feed {}. Retrying later.", pending.get().kind());
                failedKinds.add(pending.get().kind());
                continue;
            }
            Thread.sleep(350);
        }
        if (completed > 0) store.publish();
        inventory.refreshCategories();
    }

    interface Task { void execute() throws IOException, InterruptedException; }

    private void run(Task task) {
        try {
            task.execute();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            log.warn("Tender task failed ({}). Will retry.", ex.getClass().getSimpleName());
        }
    }
}
