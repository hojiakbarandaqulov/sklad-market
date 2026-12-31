package org.example.ai.tender;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** An operator-provided relay resolves the verified phone and rechecks ownership and consent. */
@Component
class TenderSms {
    record Job(String sub, long company, long lot) {
        String key() {
            return UUID.nameUUIDFromBytes(("uzex:" + sub + ":" + company + ":" + lot)
                    .getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String url;
    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    TenderSms(JdbcTemplate db, ObjectMapper json, @Value("${ai.tenders.sms-url:}") String url,
              @Value("${ai.tenders.sms-token:}") String token) {
        this.db = db;
        this.json = json;
        this.url = url;
        this.token = token;
    }

    boolean available() {
        if (token.isBlank()) return false;
        try {
            URI endpoint = URI.create(url);
            return "https".equalsIgnoreCase(endpoint.getScheme()) && endpoint.getHost() != null
                    && endpoint.getUserInfo() == null && endpoint.getFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    void consent(TenderStore.Owner owner, boolean enabled) {
        if (enabled && !available()) throw new IllegalArgumentException("SMS unavailable");
        int rows = db.update("""
                UPDATE ai_tender_profile SET sms_since=CASE WHEN ? THEN coalesce(sms_since,now()) END
                WHERE owner_sub=? AND company_id=?
                """, enabled, owner.sub(), owner.company());
        if (rows != 1) throw new IllegalArgumentException("Refresh tenders first");
        if (!enabled) db.update("""
                UPDATE ai_tender_match SET sms_due=NULL WHERE owner_sub=? AND company_id=?
                """, owner.sub(), owner.company());
    }

    void deliver() throws IOException, InterruptedException {
        if (!available()) return;
        var jobs = db.query("""
                WITH candidate AS (
                  SELECT m.owner_sub,m.company_id,m.lot_id FROM ai_tender_match m
                  JOIN ai_tender_profile p USING(owner_sub,company_id)
                  JOIN ai_tender_lot l ON l.id=m.lot_id JOIN ai_tender_feed f ON f.kind=l.kind
                  WHERE m.sms_due<=now() AND m.attempts<4 AND NOT m.seen AND m.hits IS NOT NULL
                    AND l.active AND l.deadline>now() AND l.detail IS NOT NULL
                    AND p.sms_since IS NOT NULL AND p.synced_at>now()-interval '24 hours'
                    AND p.revision=(SELECT sum(revision) FROM ai_tender_feed)
                    AND f.scanned_at>now()-interval '45 minutes'
                  ORDER BY m.sms_due LIMIT 1 FOR UPDATE OF m SKIP LOCKED
                )
                UPDATE ai_tender_match m SET attempts=attempts+1,sms_due=now()+interval '5 minutes'
                FROM candidate c WHERE (m.owner_sub,m.company_id,m.lot_id)=(c.owner_sub,c.company_id,c.lot_id)
                RETURNING m.owner_sub,m.company_id,m.lot_id
                """, (r,i) -> new Job(r.getString(1), r.getLong(2), r.getLong(3)));
        if (jobs.isEmpty()) return;
        Job job = jobs.getFirst();
        send(job);
        db.update("""
                UPDATE ai_tender_match SET sms_due=NULL WHERE owner_sub=? AND company_id=? AND lot_id=?
                """, job.sub(), job.company(), job.lot());
    }

    void send(Job job) throws IOException, InterruptedException {
        String lotUrl = lotUrl(job.lot());
        var payload = json.writeValueAsString(Map.of("event", "UZEX_TENDER_MATCH", "subject", job.sub(),
                "companyId", job.company(), "lotId", job.lot(), "url", lotUrl));
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", job.key())
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status / 100 != 2) throw new IOException("SMS relay rejected event");
    }

    private String lotUrl(long lotId) {
        if (db != null) {
            var urls = db.query("SELECT detail->>'url' FROM ai_tender_lot WHERE id=?",
                    (r, i) -> r.getString(1), lotId);
            if (!urls.isEmpty() && urls.getFirst() != null && !urls.getFirst().isBlank()) return urls.getFirst();
        }
        return "https://etender.uzex.uz/lot/" + lotId;
    }
}
