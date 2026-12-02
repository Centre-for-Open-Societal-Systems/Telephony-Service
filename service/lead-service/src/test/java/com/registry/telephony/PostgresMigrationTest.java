package com.registry.telephony;

import static org.junit.jupiter.api.Assertions.*;

import com.registry.telephony.persistence.CallEventLog;
import com.registry.telephony.persistence.CallLeadIngestLog;
import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import testfixtures.telephony.legacy.LegacyCallEventLog;
import testfixtures.telephony.legacy.LegacyCallLeadIngestLog;

@EnabledIfEnvironmentVariable(named = "TEST_DATABASE_URL", matches = ".+")
class PostgresMigrationTest {
  private final String url = System.getenv("TEST_DATABASE_URL");
  private final String user = System.getenv().getOrDefault("TEST_DATABASE_USER", "telephony_test");
  private final String password = System.getenv().getOrDefault("TEST_DATABASE_PASSWORD", "");

  @Test
  void emptyDatabaseRunsV1AndV2ThenHibernateValidates() throws Exception {
    String schema = createSchema();
    try {
      var result = flyway(schema).migrate();
      assertEquals(2, result.migrationsExecuted);
      hibernate(schema, "validate", CallEventLog.class, CallLeadIngestLog.class);
    } finally {
      drop(schema);
    }
  }

  @Test
  void actualOriginalHibernateSchemaBaselinesAndMigratesWithoutLosingLeads() throws Exception {
    String schema = createSchema();
    try {
      // Test fixtures are verbatim original 68e32b9 entities in a separate package.
      hibernate(schema, "create", LegacyCallEventLog.class, LegacyCallLeadIngestLog.class);
      try (var c = DriverManager.getConnection(url, user, password);
          var s = c.createStatement()) {
        s.execute(
            "INSERT INTO "
                + schema
                + ".telephony_call_lead_ingest_log(id,attempt_count,call_unique_id,created_at,updated_at,idempotency_key,processing_status)"
                + " VALUES('"
                + UUID.randomUUID()
                + "',0,'legacy',now(),now(),'legacy','RECEIVED')");
      }
      var result = flyway(schema).migrate();
      assertEquals(1, result.migrationsExecuted);
      hibernate(schema, "validate", CallEventLog.class, CallLeadIngestLog.class);
      try (var c = DriverManager.getConnection(url, user, password);
          var s = c.createStatement()) {
        try (var rows =
            s.executeQuery(
                "SELECT count(*) FROM "
                    + schema
                    + ".telephony_call_lead_ingest_log WHERE idempotency_key='legacy'")) {
          assertTrue(rows.next());
          assertEquals(1, rows.getInt(1));
        }
        assertEquals(
            1,
            s.executeUpdate(
                "UPDATE "
                    + schema
                    + ".telephony_call_lead_ingest_log SET"
                    + " processing_status='WAITING_FOR_RECORDING' WHERE idempotency_key='legacy'"));
      }
    } finally {
      drop(schema);
    }
  }

  private Flyway flyway(String schema) {
    return Flyway.configure()
        .dataSource(url, user, password)
        .schemas(schema)
        .defaultSchema(schema)
        .baselineOnMigrate(true)
        .baselineVersion("1")
        .load();
  }

  private void hibernate(String schema, String action, Class<?>... entities) {
    var registry =
        new StandardServiceRegistryBuilder()
            .applySetting("hibernate.connection.url", url)
            .applySetting("hibernate.connection.username", user)
            .applySetting("hibernate.connection.password", password)
            .applySetting("hibernate.default_schema", schema)
            .applySetting("hibernate.hbm2ddl.auto", action)
            .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
            .build();
    try {
      var source = new MetadataSources(registry);
      for (var entity : entities) source.addAnnotatedClass(entity);
      try (var factory = source.buildMetadata().buildSessionFactory()) {
        assertNotNull(factory);
      }
    } finally {
      StandardServiceRegistryBuilder.destroy(registry);
    }
  }

  private String createSchema() throws Exception {
    String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
    try (var c = DriverManager.getConnection(url, user, password);
        var s = c.createStatement()) {
      s.execute("CREATE SCHEMA " + schema);
    }
    return schema;
  }

  private void drop(String schema) throws Exception {
    try (var c = DriverManager.getConnection(url, user, password);
        var s = c.createStatement()) {
      s.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }
}
