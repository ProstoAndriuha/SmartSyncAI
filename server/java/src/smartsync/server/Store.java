package smartsync.server;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;

final class Store implements AutoCloseable {
    private final HikariDataSource pool;

    Store(String url, String user, Path password) throws Exception {
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(Files.readString(password).strip());
        config.setMaximumPoolSize(6);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(6000);
        config.setPoolName("SmartSync");
        pool = new HikariDataSource(config);
        Flyway.configure().dataSource(pool).load().migrate();
    }

    @FunctionalInterface interface Operation<T> { T run(Connection db) throws Exception; }
    @FunctionalInterface interface Row<T> { T read(ResultSet result) throws SQLException; }

    <T> T read(Operation<T> work) throws Exception {
        try (var db = pool.getConnection()) {
            db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            db.setReadOnly(true);
            db.setAutoCommit(false);
            try {
                var value = work.run(db);
                db.commit();
                return value;
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        }
    }

    <T> T write(Operation<T> work) throws Exception {
        try (var db = pool.getConnection()) {
            db.setAutoCommit(false);
            try {
                var value = work.run(db);
                db.commit();
                return value;
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        }
    }

    static PreparedStatement statement(Connection db, String sql, Object... parameters) throws SQLException {
        var statement = db.prepareStatement(sql);
        for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
        return statement;
    }

    static <T> List<T> all(Connection db, Row<T> transform, String sql, Object... values) throws SQLException {
        try (var statement = statement(db, sql, values); var rows = statement.executeQuery()) {
            List<T> result = new ArrayList<>();
            while (rows.next()) result.add(transform.read(rows));
            return result;
        }
    }

    static <T> T one(Connection db, Row<T> transform, String sql, Object... values) throws SQLException {
        try (var statement = statement(db, sql, values); var rows = statement.executeQuery()) {
            return rows.next() ? transform.read(rows) : null;
        }
    }

    static int update(Connection db, String sql, Object... values) throws SQLException {
        try (var statement = statement(db, sql, values)) {
            return statement.executeUpdate();
        }
    }

    static void lockProject(Connection db, String project) throws SQLException {
        one(db, row -> true, "SELECT pg_advisory_xact_lock(hashtextextended(?, 42819))", project);
        if (one(db,r -> true,"SELECT 1 FROM deleted_project WHERE project=?",project)!=null)
            throw new Problem(404,"Proiectul a fost șters.");
    }

    static void audit(Connection db, String project, String actor, String kind, String detail) throws SQLException {
        if (project!=null) lockProject(db,project);
        update(db, "INSERT INTO audit(project,actor,kind,detail,date) VALUES (?,?,?,?,?)",
            project, actor, kind, detail, Server.now());
    }

    @Override public void close() { pool.close(); }
}
