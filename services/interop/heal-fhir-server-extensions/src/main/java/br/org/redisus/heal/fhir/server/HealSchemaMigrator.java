package br.org.redisus.heal.fhir.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Applies the versioned Heal+ tables that live next to the HAPI schema. HAPI manages its own
 * tables; these scripts only create {@code heal_*} objects and are recorded in {@code
 * heal_schema_history}.
 */
@Component
public class HealSchemaMigrator implements InitializingBean {

  static final List<String> SCRIPTS = List.of("V1__heal_outbox.sql");

  private final DataSource dataSource;

  public HealSchemaMigrator(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  @Override
  public void afterPropertiesSet() throws SQLException, IOException {
    try (Connection connection = dataSource.getConnection()) {
      boolean autoCommit = connection.getAutoCommit();
      connection.setAutoCommit(false);
      try {
        try (Statement statement = connection.createStatement()) {
          statement.execute(
              "CREATE TABLE IF NOT EXISTS heal_schema_history ("
                  + "script VARCHAR(128) PRIMARY KEY, applied_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        }
        connection.commit();
        for (String script : SCRIPTS) {
          if (!applied(connection, script)) {
            try (Statement statement = connection.createStatement()) {
              for (String sql : statements(load(script))) {
                statement.execute(sql);
              }
            }
            try (PreparedStatement insert =
                connection.prepareStatement("INSERT INTO heal_schema_history (script) VALUES (?)")) {
              insert.setString(1, script);
              insert.executeUpdate();
            }
            connection.commit();
          }
        }
      } catch (SQLException | IOException e) {
        connection.rollback();
        throw e;
      } finally {
        connection.setAutoCommit(autoCommit);
      }
    }
  }

  private static boolean applied(Connection connection, String script) throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement("SELECT 1 FROM heal_schema_history WHERE script = ?")) {
      query.setString(1, script);
      try (ResultSet rows = query.executeQuery()) {
        return rows.next();
      }
    }
  }

  private static String load(String script) throws IOException {
    try (InputStream in = HealSchemaMigrator.class.getResourceAsStream("/db/heal/" + script)) {
      if (in == null) {
        throw new IOException("Missing migration " + script);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /** Scripts contain plain DDL separated by semicolons; no procedural blocks. */
  static List<String> statements(String sql) {
    StringBuilder cleaned = new StringBuilder();
    for (String line : sql.split("\\R")) {
      if (!line.stripLeading().startsWith("--")) {
        cleaned.append(line).append('\n');
      }
    }
    return java.util.Arrays.stream(cleaned.toString().split(";"))
        .map(String::strip)
        .filter(statement -> !statement.isEmpty())
        .toList();
  }
}
