package org.example.ai.autofill;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

/** Remembers code suggestions, so a repeated product name answers from our own database. */
@Service
public class ClassifierSearch {
    private static final Logger log = LoggerFactory.getLogger(ClassifierSearch.class);
    private static final TypeReference<List<CodeOption>> OPTIONS = new TypeReference<>() { };
    private final JdbcTemplate db;
    private final SellerDirectories directories;
    private final ProductReference catalog;
    private final ObjectMapper json;
    // Also joins identical requests that arrive while the first one is still running.
    private final Cache<String, List<CodeOption>> recent = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(30)).maximumSize(200).build();

    public ClassifierSearch(JdbcTemplate db, SellerDirectories directories, @Lazy ProductReference catalog, ObjectMapper json) {
        this.db = db;
        this.directories = directories;
        this.catalog = catalog;
        this.json = json;
    }

    public List<CodeOption> suggest(String query, boolean uzbek) throws IOException {
        String wanted = catalog.russian(query).or(() -> directories.russianTwin(query)).orElse(query);
        String text = SearchWords.normalize(wanted);
        try {
            return recent.get(hash((uzbek ? "uz2:" : "ru2:") + text), key -> load(key, wanted, uzbek));
        } catch (UncheckedIOException unavailable) {
            log.warn("ICPPA description search unavailable. Using the Soliq catalog.");
            List<CodeOption> fallback = directories.mxikByName(query, uzbek);
            if (fallback.isEmpty() && !wanted.equals(query)) return directories.mxikByName(wanted, false);
            return fallback;
        }
    }

    private List<CodeOption> load(String key, String query, boolean uzbek) {
        List<CodeOption> saved = read(key);
        if (saved != null) return saved;
        try {
            List<CodeOption> found = directories.suggest(query, uzbek);
            // A partial answer (Soliq was down) stays in memory only and is completed later.
            if (found.stream().anyMatch(item -> item.field().equals("mxik"))) write(key, found);
            return found;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private List<CodeOption> read(String key) {
        try {
            var rows = db.queryForList("SELECT options FROM ai_classifier_search WHERE id=? AND expires_at>now()",
                    String.class, key);
            return rows.isEmpty() ? null : json.readValue(rows.getFirst(), OPTIONS);
        } catch (IOException | DataAccessException unreadable) {
            return null;
        }
    }

    private void write(String key, List<CodeOption> options) {
        try {
            db.update("DELETE FROM ai_classifier_search WHERE expires_at<now()");
            db.update("""
                    INSERT INTO ai_classifier_search (id,options) VALUES (?,?)
                    ON CONFLICT (id) DO UPDATE SET options=excluded.options, expires_at=excluded.expires_at
                    """, key, json.writeValueAsString(options));
        } catch (IOException | DataAccessException failure) {
            log.warn("Code suggestions were not saved ({})", failure.getClass().getSimpleName());
        }
    }

    // The table never holds what sellers type, only a digest of it.
    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
