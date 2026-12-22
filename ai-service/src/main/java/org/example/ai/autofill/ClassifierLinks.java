package org.example.ai.autofill;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class ClassifierLinks {
    public record Result(String status, List<CodeOption> items) { }
    private record Job(String field, String code, String lang, int failures) { }
    private static final TypeReference<List<CodeOption>> OPTIONS = new TypeReference<>() { };
    private final JdbcTemplate db;
    private final SellerDirectories directories;
    private final ObjectMapper json;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("ai-classifier-retry").factory());

    public ClassifierLinks(JdbcTemplate db, SellerDirectories directories, ObjectMapper json) {
        this.db = db;
        this.directories = directories;
        this.json = json;
    }

    @PostConstruct
    void start() {
        worker.scheduleWithFixedDelay(() -> {
            try {
                retry();
            } catch (RuntimeException ignored) {
                // A database outage must not terminate the retry loop. A claimed lease expires.
            }
        }, 10, 10, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }

    public Result lookup(String field, String code, String lang, boolean manual) {
        if (!CodeOption.valid(field, code)) throw new IllegalArgumentException("Invalid code");
        // Claim in one statement. Neither the request nor the worker holds a DB lock during HTTP.
        int claimed = db.update("""
                INSERT INTO ai_classifier_links (field,code,lang,due_at) VALUES (?,?,?,now()+interval '30 seconds')
                ON CONFLICT (field,code,lang) DO UPDATE SET options=NULL, failures=0, due_at=excluded.due_at
                WHERE (ai_classifier_links.due_at <= now() AND ai_classifier_links.options IS NOT NULL)
                   OR (? AND ai_classifier_links.failures >= 4)
                """, field, code, lang, manual);
        if (claimed == 1) return resolve(new Job(field, code, lang, 0));
        return db.queryForObject("""
                SELECT options,failures FROM ai_classifier_links WHERE field=? AND code=? AND lang=?
                """, (rs, i) -> {
            String data = rs.getString(1);
            if (data == null) return pending(rs.getInt(2));
            try {
                return new Result("ready", json.readValue(data, OPTIONS));
            } catch (IOException e) {
                return new Result("unavailable", List.of());
            }
        }, field, code, lang);
    }

    void retry() {
        List<Job> jobs = db.query("""
                UPDATE ai_classifier_links SET due_at=now()+interval '30 seconds'
                WHERE (field,code,lang) IN (
                    SELECT field,code,lang FROM ai_classifier_links
                    WHERE options IS NULL AND failures<4 AND due_at<=now()
                    ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED
                ) RETURNING field,code,lang,failures
                """, (rs, i) -> new Job(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
        jobs.forEach(this::resolve);
    }

    private Result resolve(Job job) {
        try {
            var items = directories.related(job.field, job.code, job.lang);
            db.update("""
                    UPDATE ai_classifier_links SET options=?,failures=0,due_at=now()+interval '1 day'
                    WHERE field=? AND code=? AND lang=?
                    """, json.writeValueAsString(items), job.field, job.code, job.lang);
            return new Result("ready", items);
        } catch (IOException e) {
            int delay = switch (job.failures) { case 0 -> 1; case 1 -> 5; default -> 30; };
            db.update("""
                    UPDATE ai_classifier_links SET failures=failures+1, due_at=now()+?*interval '1 minute'
                    WHERE field=? AND code=? AND lang=?
                    """, delay, job.field, job.code, job.lang);
            return pending(job.failures + 1);
        }
    }

    private Result pending(int failures) {
        return new Result(failures >= 4 ? "unavailable" : "pending", List.of());
    }
}
