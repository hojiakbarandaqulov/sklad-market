package org.example.ai.tender;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ai.tender.TenderService.Card;
import org.example.ai.tender.TenderService.Feed;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.*;

@Repository
class TenderStore {
    record Owner(String sub, long company) {}
    record Pending(int kind, TenderLot lot) {}
    private record Index(long revision, TenderMatcher matcher) {}
    private volatile Index index;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final JdbcTemplate db;

    TenderStore(ObjectMapper json, JdbcTemplate db) {
        this.json = json;
        this.db = db;
        tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(db.getDataSource())));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid tender data", e);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid tender data", e);
        }
    }

    boolean claim(int kind) {
        return db.update("""
                UPDATE ai_tender_feed SET lease_until=now()+interval '2 minutes'
                WHERE kind=? AND (lease_until IS NULL OR lease_until < now())
                """, kind) == 1;
    }

    void replace(int kind, List<TenderLot> lots) {
        replace(kind, lots, false, 5);
    }

    void replace(int kind, List<TenderLot> lots, boolean complete, int refreshMinutes) {
        int leaseMins = Math.max(1, refreshMinutes);
        tx.executeWithoutResult(status -> {
            var previous = db.query("SELECT listing FROM ai_tender_lot WHERE active AND kind=?",
                    (r, i) -> decode(r.getString(1), TenderLot.class), kind);
            if (previous.size() == lots.size() && new HashSet<>(previous).containsAll(lots)) {
                db.update("UPDATE ai_tender_feed SET scanned_at=now(),lease_until=now()+make_interval(mins => ?) WHERE kind=?",
                        leaseMins, kind);
                return;
            }
            db.update("UPDATE ai_tender_lot SET active=false WHERE kind=?", kind);
            if (!lots.isEmpty()) {
                if (complete) {
                    db.batchUpdate("""
                            INSERT INTO ai_tender_lot AS old (id,kind,listing,detail,deadline,retry_at)
                            VALUES (?,?,?::jsonb,?::jsonb,?,now()+interval '3 hours')
                            ON CONFLICT (id) DO UPDATE SET active=true, kind=excluded.kind,
                              listing=excluded.listing, detail=excluded.detail, deadline=excluded.deadline,
                              retry_at=now()+interval '3 hours'
                            """, lots, 100, (s, lot) -> {
                        String payload = encode(lot);
                        s.setLong(1, lot.id());
                        s.setInt(2, kind);
                        s.setString(3, payload);
                        s.setString(4, payload);
                        s.setTimestamp(5, new Timestamp(lot.deadline()));
                    });
                } else {
                    db.batchUpdate("""
                            INSERT INTO ai_tender_lot AS old (id,kind,listing,deadline) VALUES (?,?,?::jsonb,?)
                            ON CONFLICT (id) DO UPDATE SET active=true, kind=excluded.kind,
                              listing=excluded.listing, deadline=excluded.deadline,
                              detail=CASE WHEN old.listing=excluded.listing THEN old.detail END,
                              retry_at=CASE WHEN old.listing=excluded.listing THEN old.retry_at ELSE now() END
                            """, lots, 100, (s, lot) -> {
                        s.setLong(1, lot.id());
                        s.setInt(2, kind);
                        s.setString(3, encode(lot));
                        s.setTimestamp(4, new Timestamp(lot.deadline()));
                    });
                }
            }
            db.update("""
                    UPDATE ai_tender_feed SET scanned_at=now(),lease_until=now()+make_interval(mins => ?),
                      revision=revision+1 WHERE kind=?
                    """, leaseMins, kind);
        });
    }

    Optional<TenderLot> nextDetail() {
        return nextPending(Set.of()).map(Pending::lot);
    }

    Optional<Pending> nextPending(Set<Integer> skipKinds) {
        if (skipKinds == null || skipKinds.isEmpty()) {
            return db.query("""
                    UPDATE ai_tender_lot SET retry_at=now()+interval '10 minutes'
                    WHERE id=(SELECT id FROM ai_tender_lot WHERE active AND deadline>now() AND retry_at<=now()
                              ORDER BY (detail IS NULL) DESC, retry_at, id DESC LIMIT 1 FOR UPDATE SKIP LOCKED)
                    RETURNING kind, listing
                    """, (r, i) -> new Pending(r.getInt(1), decode(r.getString(2), TenderLot.class))).stream().findFirst();
        }
        String placeholders = String.join(",", Collections.nCopies(skipKinds.size(), "?"));
        Object[] args = skipKinds.toArray();
        return db.query("""
                UPDATE ai_tender_lot SET retry_at=now()+interval '10 minutes'
                WHERE id=(SELECT id FROM ai_tender_lot WHERE active AND deadline>now() AND retry_at<=now()
                          AND kind NOT IN (""" + placeholders + """
                )
                          ORDER BY (detail IS NULL) DESC, retry_at, id DESC LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING kind, listing
                """, (r, i) -> new Pending(r.getInt(1), decode(r.getString(2), TenderLot.class)), args).stream().findFirst();
    }

    boolean details(TenderLot listing, TenderLot data) {
        String payload = data == null ? null : encode(data);
        if (payload != null && db.update("""
                UPDATE ai_tender_lot SET retry_at=now()+interval '3 hours'
                WHERE id=? AND detail=?::jsonb AND listing=?::jsonb
                """, listing.id(), payload, encode(listing)) == 1) return false;
        return db.update("""
                UPDATE ai_tender_lot SET detail=?::jsonb, active=?, retry_at=now()+interval '3 hours'
                WHERE id=? AND listing=?::jsonb
                """, payload, data != null, listing.id(), encode(listing)) == 1;
    }

    void publish() {
        db.update("UPDATE ai_tender_feed SET revision=revision+1 WHERE kind=1");
    }

    private long revision() {
        return db.queryForObject("SELECT sum(revision) FROM ai_tender_feed", Long.class);
    }

    private synchronized Index current(long version) {
        if (index == null || index.revision() < version) {
            var lots = db.query("""
                    SELECT detail FROM ai_tender_lot WHERE active AND deadline>now() AND detail IS NOT NULL
                    """, (r, i) -> decode(r.getString(1), TenderLot.class));
            index = new Index(version, new TenderMatcher(lots));
        }
        return index;
    }

    boolean fresh(Owner owner) {
        return db.queryForObject("""
                SELECT EXISTS(SELECT FROM ai_tender_profile WHERE owner_sub=? AND company_id=?
                              AND synced_at>now()-interval '10 minutes')
                """, Boolean.class, owner.sub(), owner.company());
    }

    void sync(Owner owner, List<TenderMatcher.Product> products) {
        tx.executeWithoutResult(status -> {
            db.update("""
                    UPDATE ai_tender_profile SET products='[]',sms_since=NULL,revision=-1,
                    synced_at=now()-interval '2 days' WHERE owner_sub=? AND company_id<>?
                    AND (products<>'[]' OR sms_since IS NOT NULL)
                    """, owner.sub(), owner.company());
            db.update("""
                    INSERT INTO ai_tender_profile AS old (owner_sub,company_id,products) VALUES (?,?,?::jsonb)
                    ON CONFLICT (owner_sub,company_id) DO UPDATE SET synced_at=now(),products=excluded.products,
                    revision=CASE WHEN old.products=excluded.products THEN old.revision ELSE -1 END
                    """, owner.sub(), owner.company(), encode(products));
        });
    }

    void match(Owner owner) {
        long version = revision();
        var snapshot = db.query("""
                SELECT products FROM ai_tender_profile WHERE owner_sub=? AND company_id=? AND revision<?
                  AND synced_at>now()-interval '24 hours'
                """, (r, i) -> r.getString(1), owner.sub(), owner.company(), version);
        if (snapshot.isEmpty()) return;
        var model = current(version);
        var products = Arrays.asList(decode(snapshot.getFirst(), TenderMatcher.Product[].class));
        var matches = model.matcher().match(products);
        // Commit only if another worker or a newer warehouse refresh hasn't overtaken this calculation.
        tx.executeWithoutResult(status -> {
            int changed = db.update("""
                    UPDATE ai_tender_profile SET revision=? WHERE owner_sub=? AND company_id=?
                      AND revision<? AND products=?::jsonb
                    """, model.revision(), owner.sub(), owner.company(), model.revision(), snapshot.getFirst());
            if (changed == 0) return;
            db.update("UPDATE ai_tender_match SET hits=NULL WHERE owner_sub=? AND company_id=? AND hits IS NOT NULL",
                    owner.sub(), owner.company());
            db.batchUpdate("""
                    INSERT INTO ai_tender_match(owner_sub,company_id,lot_id,hits,sms_due)
                    SELECT owner_sub,company_id,?,?::jsonb,CASE WHEN sms_since IS NOT NULL AND ? THEN now() END
                    FROM ai_tender_profile WHERE owner_sub=? AND company_id=?
                    ON CONFLICT (owner_sub,company_id,lot_id) DO UPDATE SET hits=excluded.hits
                    """, matches.entrySet(), 100, (s, entry) -> {
                s.setLong(1, entry.getKey());
                s.setString(2, encode(entry.getValue()));
                s.setBoolean(3, entry.getValue().getFirst().score() >= 90);
                s.setString(4, owner.sub());
                s.setLong(5, owner.company());
            });
            db.update("""
                    UPDATE ai_tender_match SET sms_due=NULL WHERE owner_sub=? AND company_id=? AND hits IS NULL
                    """, owner.sub(), owner.company());
        });
    }

    List<Owner> waiting() {
        return db.query("""
                SELECT owner_sub,company_id FROM ai_tender_profile WHERE revision<?
                  AND synced_at>now()-interval '24 hours' ORDER BY revision LIMIT 200
                """, (r, i) -> new Owner(r.getString(1), r.getLong(2)), revision());
    }

    private static final String ACTIVE = """
             FROM ai_tender_match m JOIN ai_tender_lot l ON l.id=m.lot_id
             JOIN ai_tender_profile p ON p.owner_sub=m.owner_sub AND p.company_id=m.company_id
             WHERE m.owner_sub=? AND m.company_id=? AND l.active AND l.deadline>now()
              AND p.revision>=0 AND p.synced_at>now()-interval '24 hours'
              AND l.detail IS NOT NULL AND m.hits IS NOT NULL
            """;

    int unread(Owner owner) {
        return db.queryForObject("SELECT count(*)" + ACTIVE + " AND NOT m.seen", Integer.class, owner.sub(), owner.company());
    }

    Feed feed(Owner owner, boolean smsAvailable) {
        var cards = db.query("SELECT l.detail,m.hits,m.seen,m.saved" + ACTIVE + " ORDER BY l.deadline,l.id",
                (r, i) -> {
                    TenderLot lot = decode(r.getString(1), TenderLot.class);
                    var summary = new TenderLot(lot.id(), lot.type(), lot.number(), lot.title(), lot.buyer(),
                            lot.region(), lot.cost(), lot.currency(), lot.deadline(), lot.description(), List.of(),
                            lot.source(), lot.url());
                    return new Card(summary, Arrays.asList(decode(r.getString(2), TenderMatcher.Hit[].class)),
                            r.getBoolean(3), r.getBoolean(4));
                }, owner.sub(), owner.company());
        boolean stale = db.queryForObject("""
                SELECT NOT EXISTS(SELECT 1 FROM ai_tender_feed WHERE scanned_at IS NOT NULL AND scanned_at>=now()-interval '15 minutes')
                """, Boolean.class);
        int pending = db.queryForObject("""
                SELECT count(*) FROM ai_tender_lot WHERE active AND deadline>now() AND detail IS NULL
                """, Integer.class);
        boolean sms = db.queryForObject("""
                SELECT sms_since IS NOT NULL FROM ai_tender_profile WHERE owner_sub=? AND company_id=?
                """, Boolean.class, owner.sub(), owner.company());
        return new Feed(cards, stale, pending, smsAvailable, sms);
    }

    Feed all(Owner owner, boolean smsAvailable) {
        var cards = db.query("""
                SELECT l.detail,m.hits,CASE WHEN m.hits IS NULL THEN true ELSE coalesce(m.seen,false) END,
                       CASE WHEN m.hits IS NULL THEN false ELSE coalesce(m.saved,false) END
                FROM ai_tender_lot l
                LEFT JOIN ai_tender_match m ON m.lot_id=l.id AND m.owner_sub=? AND m.company_id=?
                WHERE l.active AND l.deadline>now() AND l.detail IS NOT NULL ORDER BY l.deadline,l.id
                """, (r, i) -> {
            String rawHits = r.getString(2);
            List<TenderMatcher.Hit> hits = rawHits == null ? List.of() : Arrays.asList(decode(rawHits, TenderMatcher.Hit[].class));
            return new Card(decode(r.getString(1), TenderLot.class), hits, r.getBoolean(3), r.getBoolean(4));
        }, owner.sub(), owner.company());
        boolean stale = db.queryForObject("""
                SELECT NOT EXISTS(SELECT 1 FROM ai_tender_feed WHERE scanned_at IS NOT NULL AND scanned_at>=now()-interval '15 minutes')
                """, Boolean.class);
        int pending = db.queryForObject("SELECT count(*) FROM ai_tender_lot WHERE active AND deadline>now() AND detail IS NULL", Integer.class);
        return new Feed(cards, stale, pending, smsAvailable, false);
    }

    boolean view(Owner owner, long id, Boolean saved) {
        return db.update("""
                UPDATE ai_tender_match m SET seen=true,saved=coalesce(?,saved),sms_due=NULL
                WHERE m.owner_sub=? AND m.company_id=? AND m.lot_id=? AND m.hits IS NOT NULL
                  AND EXISTS(SELECT 1 FROM ai_tender_lot l WHERE l.id=m.lot_id
                             AND l.active AND l.deadline>now() AND l.detail IS NOT NULL)
                  AND EXISTS(SELECT 1 FROM ai_tender_profile p
                             WHERE p.owner_sub=m.owner_sub AND p.company_id=m.company_id
                               AND p.revision>=0 AND p.synced_at>now()-interval '24 hours')
                """, saved, owner.sub(), owner.company(), id) == 1;
    }

    void cleanup() {
        db.update("DELETE FROM ai_tender_lot WHERE deadline<now()-interval '7 days'");
        db.update("""
                UPDATE ai_tender_profile SET products='[]',revision=-1 WHERE products<>'[]'
                  AND synced_at<=now()-interval '24 hours'
                """);
        db.update("""
                UPDATE ai_tender_match m SET hits=NULL,sms_due=NULL FROM ai_tender_profile p
                WHERE m.owner_sub=p.owner_sub AND m.company_id=p.company_id AND p.synced_at<=now()-interval '24 hours'
                  AND m.hits IS NOT NULL
                """);
        db.update("DELETE FROM ai_tender_profile WHERE synced_at<now()-interval '90 days'");
    }
}
