package org.example.ai.tender;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
class TenderCollector {
    private static final Logger log = LoggerFactory.getLogger(TenderCollector.class);
    private final UzexClient source;
    private final TenderStore store;
    private final TenderInventory inventory;
    private final TenderSms sms;
    private final boolean enabled;
    private final java.util.concurrent.ScheduledExecutorService workers = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("ai-tenders-", 0).factory());

    TenderCollector(UzexClient source, TenderStore store, TenderInventory inventory, TenderSms sms,
                    @Value("${ai.tenders.enabled:false}") boolean enabled) {
        this.source = source;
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
        for (int kind = 1; kind <= 2; kind++) {
            if (!store.claim(kind)) continue;
            try {
                store.replace(kind, source.scan(kind));
            } catch (IOException | RuntimeException ex) {
                log.warn("UZEX listing {} unavailable. Keeping previous scan.", kind);
            }
        }
        int completed = 0;
        for (int i = 0; i < 40; i++) {
            var listing = store.nextDetail();
            if (listing.isEmpty()) break;
            try {
                if (store.details(listing.get(), source.details(listing.get()))) completed++;
            } catch (IOException | RuntimeException ex) {
                log.warn("UZEX details unavailable. Retrying later.");
                break;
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
