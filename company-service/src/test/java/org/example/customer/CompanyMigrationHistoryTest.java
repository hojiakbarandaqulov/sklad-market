package org.example.customer;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class CompanyMigrationHistoryTest {
    @Test
    void taxIdentityMigrationPreservesOldRowsAndRejectsCompanyWithoutTaxId() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection("jdbc:h2:mem:tax_migration;MODE=PostgreSQL")) {
            var sql = connection.createStatement();
            sql.execute("CREATE TABLE customer (id BIGINT PRIMARY KEY)");
            sql.execute("INSERT INTO customer(id) VALUES (1)");
            try (var resource = getClass().getClassLoader().getResourceAsStream("db/migration/V8__customer_tax_identity.sql")) {
                assertNotNull(resource);
                for (String statement : new String(resource.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) sql.execute(statement);
                }
            }
            var old = sql.executeQuery("SELECT customer_type, stir FROM customer WHERE id = 1");
            assertTrue(old.next());
            assertNull(old.getString(1));
            assertNull(old.getString(2));
            assertThrows(java.sql.SQLException.class,
                    () -> sql.execute("INSERT INTO customer(id, customer_type) VALUES (2, 'COMPANY')"));
            sql.execute("INSERT INTO customer(id, customer_type, stir) VALUES (3, 'COMPANY', '123456789')");
            sql.execute("INSERT INTO customer(id, customer_type) VALUES (4, 'INDIVIDUAL')");
        }
    }

    @Test
    void preservesAppliedReviewMigrationAndAvoidsVersionCollision() throws Exception {
        var loader = getClass().getClassLoader();
        var original = loader.getResourceAsStream("db/migration/V3__create_company_reviews.sql");
        assertNotNull(original);
        CRC32 checksum = new CRC32();
        try (var reader = new BufferedReader(new InputStreamReader(original, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                checksum.update(line.getBytes(StandardCharsets.UTF_8));
            }
        }
        assertEquals(-539930524, (int) checksum.getValue(), "The V3 applied to production must remain immutable");
        assertNull(loader.getResource("db/migration/V3__add_company_region.sql"));
        assertNotNull(loader.getResource("db/migration/V4__add_customers.sql"));
        assertNotNull(loader.getResource("db/migration/V5__add_company_region.sql"));
    }
}
