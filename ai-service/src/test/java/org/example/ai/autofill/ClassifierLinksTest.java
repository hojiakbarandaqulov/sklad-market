package org.example.ai.autofill;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClassifierLinksTest {
    @Test
    void invalidReferenceNeverReachesDatabaseOrRemote() {
        var db = mock(JdbcTemplate.class);
        var directories = mock(SellerDirectories.class);
        var links = new ClassifierLinks(db, directories, new ObjectMapper());
        assertThatThrownBy(() -> links.lookup("mxik", "04802001006", "ru", false))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db, directories);
    }

    // Only run against a disposable local PostgreSQL instance. Never use the application datasource.
    @Test
    @EnabledIfEnvironmentVariable(named = "CLASSIFIER_TEST_PORT", matches = "[0-9]{4,5}")
    void retryAndCacheSurviveServiceRecreation() throws Exception {
        String url = "jdbc:postgresql://127.0.0.1:" + System.getenv("CLASSIFIER_TEST_PORT") + "/postgres?sslmode=disable";
        try (var ds = new SingleConnectionDataSource(url, "postgres", "", true)) {
            var db = new JdbcTemplate(ds);
            db.execute("CREATE TEMP TABLE session_marker (id int)");
            db.execute("SET search_path TO pg_temp");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V16__classifier_links.sql")).execute(ds);
            var directories = mock(SellerDirectories.class);
            String code = "17.12.14.109-00001";
            var option = new CodeOption("skp","17.12.14.0","paper","ICPPA",null);
            when(directories.related("enkt", code, "ru")).thenThrow(new IOException())
                    .thenThrow(new IOException()).thenThrow(new IOException()).thenThrow(new IOException())
                    .thenReturn(List.of(option));
            var service = new ClassifierLinks(db, directories, new ObjectMapper());
            assertThat(service.lookup("enkt", code, "ru", false).status()).isEqualTo("pending");
            for (int delay : List.of(1, 5, 30)) {
                assertThat(db.queryForObject("SELECT round(extract(epoch from (due_at-now()))/60) FROM ai_classifier_links", Integer.class))
                        .isEqualTo(delay);
                db.update("UPDATE ai_classifier_links SET due_at=now()");
                new ClassifierLinks(db, directories, new ObjectMapper()).retry();
            }
            assertThat(service.lookup("enkt", code, "ru", false).status()).isEqualTo("unavailable");
            assertThat(service.lookup("enkt", code, "ru", true).items()).containsExactly(option);
            assertThat(service.lookup("enkt", code, "ru", false).items()).containsExactly(option);
            verify(directories, times(5)).related("enkt", code, "ru");
        }
    }
}
