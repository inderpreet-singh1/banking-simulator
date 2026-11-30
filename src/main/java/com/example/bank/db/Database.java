package com.example.bank.db;

import com.example.bank.dao.LedgerDao;
import com.example.bank.model.BackupVerificationReport;
import com.example.bank.model.ReconciliationReport;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.ResultSet;
import java.util.Objects;
import org.h2.jdbcx.JdbcConnectionPool;

public final class Database implements AutoCloseable {
    private final JdbcConnectionPool pool;
    private static final Object MIGRATION_LOCK = new Object();

    public Database(String url, String username, String password) {
        this(url, username, password, 10);
    }

    public Database(String url, String username, String password, int maximumConnections) {
        if (maximumConnections < 1 || maximumConnections > 64)
            throw new IllegalArgumentException("Database pool size must be between 1 and 64.");
        this.pool = JdbcConnectionPool.create(Objects.requireNonNull(url), username, password);
        this.pool.setMaxConnections(maximumConnections);
    }

    public static Database configured() {
        String url = System.getenv().getOrDefault("BANK_DB_URL", "jdbc:h2:file:./data/banking;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        String user = System.getenv().getOrDefault("BANK_DB_USER", "sa");
        String password = System.getenv().getOrDefault("BANK_DB_PASSWORD", "");
        int poolSize;
        try { poolSize = Integer.parseInt(System.getenv().getOrDefault("BANK_DB_POOL_SIZE", "10")); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("BANK_DB_POOL_SIZE must be an integer from 1 to 64.", e); }
        if (poolSize < 1 || poolSize > 64) throw new IllegalArgumentException("BANK_DB_POOL_SIZE must be between 1 and 64.");
        if (url.startsWith("jdbc:h2:file:")) {
            try { Files.createDirectories(Path.of("data")); }
            catch (IOException e) { throw new IllegalStateException("Cannot create database directory ./data", e); }
        }
        return new Database(url, user, password, poolSize);
    }

    public Connection connection() throws SQLException {
        return pool.getConnection();
    }

    @Override public void close() { pool.dispose(); }

    public void initialize() {
        try (InputStream input = Database.class.getResourceAsStream("/schema.sql")) {
            if (input == null) throw new IllegalStateException("Missing schema.sql");
            executeScript(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            migrateLedger();
            migrateSecurityAudit();
            migrateFraudScoring();
            migratePasswordReset();
            migrateUserProfiles();
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Cannot initialize database", e);
        }
    }

    private void migrateLedger() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    boolean migrated;
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=1");
                         ResultSet row = query.executeQuery()) {
                        migrated = row.next();
                    }
                    if (!migrated) {
                        new LedgerDao().backfillAndReconcileOpeningBalances(connection);
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO schema_version(version,description,applied_at) VALUES(1,?,CURRENT_TIMESTAMP)")) {
                            insert.setString(1, "Backfill balanced transaction ledger and reconcile legacy balances");
                            insert.executeUpdate();
                        }
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply database migrations", e);
            }
        }
    }

    private void migrateSecurityAudit() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=2");
                     ResultSet row = query.executeQuery()) {
                    if (row.next()) return;
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO schema_version(version,description,applied_at) VALUES(2,?,CURRENT_TIMESTAMP)")) {
                    insert.setString(1, "Persistent login throttling and security audit events");
                    insert.executeUpdate();
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not record security audit migration", e);
            }
        }
    }

    private void migrateFraudScoring() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=3");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    new com.example.bank.dao.FraudRuleDao().ensureDefaults(connection);
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(3,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Persisted fraud scoring, rule controls, and configuration audit");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply fraud scoring migration", e);
            }
        }
    }

    private void migratePasswordReset() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=4");
                     ResultSet row = query.executeQuery()) {
                    if (row.next()) return;
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO schema_version(version,description,applied_at) VALUES(4,?,CURRENT_TIMESTAMP)")) {
                    insert.setString(1, "Admin-issued single-use password reset tokens");
                    insert.executeUpdate();
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not record password reset migration", e);
            }
        }
    }

    private void migrateUserProfiles() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=5");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    try (PreparedStatement backfill = connection.prepareStatement(
                            "INSERT INTO user_profile(username,display_name,updated_at) " +
                                    "SELECT u.username,u.username,CURRENT_TIMESTAMP FROM app_user u " +
                                    "WHERE NOT EXISTS (SELECT 1 FROM user_profile p WHERE p.username=u.username)")) {
                        backfill.executeUpdate();
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(5,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Persistent editable customer display names");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply user profile migration", e);
            }
        }
    }

    public void runResourceScript(String resource) {
        try (InputStream input = Database.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("Missing SQL resource " + resource);
            executeScript(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException | SQLException e) { throw new IllegalStateException("Could not run SQL resource " + resource, e); }
    }

    public void backup(Path destination) {
        Path target = destination.toAbsolutePath().normalize();
        if (target.getFileName() == null) throw new IllegalArgumentException("Backup destination must be a file path.");
        Path staging = target.resolveSibling(target.getFileName() + ".partial-" + java.util.UUID.randomUUID());
        try {
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                statement.execute("SCRIPT TO '" + sqlLiteral(staging.toString().replace('\\', '/')) + "'");
            }
            BackupVerificationReport verification = verifyBackup(staging);
            if (!verification.isValid()) throw new IllegalStateException("The generated backup did not pass ledger reconciliation.");
            try { Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException | SQLException e) {
            try { Files.deleteIfExists(staging); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw new IllegalStateException("Could not create and verify database backup at " + target, e);
        } catch (RuntimeException e) {
            try { Files.deleteIfExists(staging); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    /** Restores and reconciles a backup in a temporary isolated H2 database without changing this database. */
    public BackupVerificationReport verifyBackup(Path source) {
        Path script = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(script)) throw new IllegalArgumentException("Backup SQL file does not exist: " + script);
        String temporaryUrl = "jdbc:h2:mem:backup_verify_" + java.util.UUID.randomUUID().toString().replace('-', '_')
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        try (Database temporary = new Database(temporaryUrl, "sa", "");
             Connection connection = temporary.connection();
             var reader = Files.newBufferedReader(script, StandardCharsets.UTF_8)) {
            org.h2.tools.RunScript.execute(connection, reader);
            ReconciliationReport reconciliation = new LedgerDao().reconcile(connection);
            return new BackupVerificationReport(countRows(connection, "APP_USER"), countRows(connection, "BANK_ACCOUNT"),
                    countRows(connection, "BANK_TRANSACTION"), reconciliation.isBalanced(), sha256(script), java.time.Instant.now());
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Backup verification failed for " + script, e);
        }
    }

    /** Restores a SQL backup only into a database with no users, accounts, or transactions. */
    public void restore(Path source) {
        Path script = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(script)) throw new IllegalArgumentException("Backup SQL file does not exist: " + script);
        BackupVerificationReport verification = verifyBackup(script);
        if (!verification.isValid()) throw new IllegalStateException("Backup failed ledger reconciliation and was not restored.");
        try (Connection connection = connection()) {
            if (hasRows(connection, "APP_USER") || hasRows(connection, "BANK_ACCOUNT") || hasRows(connection, "BANK_TRANSACTION"))
                throw new IllegalStateException("Restore target must be empty. Set BANK_DB_URL to a new database location first.");
            try (var reader = Files.newBufferedReader(script, StandardCharsets.UTF_8)) {
                org.h2.tools.RunScript.execute(connection, reader);
            }
        } catch (IOException | SQLException e) { throw new IllegalStateException("Could not restore database from " + script, e); }
    }

    private boolean hasRows(Connection connection, String table) throws SQLException {
        try (PreparedStatement exists = connection.prepareStatement("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME=?")) {
            exists.setString(1, table);
            try (ResultSet row = exists.executeQuery()) {
                row.next();
                if (row.getLong(1) == 0) return false;
            }
        }
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            row.next();
            return row.getLong(1) > 0;
        }
    }

    private String sqlLiteral(String value) { return value.replace("'", "''"); }

    private long countRows(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next(); return rows.getLong(1);
        }
    }

    private String sha256(Path file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) >= 0;) digest.update(buffer, 0, count);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is unavailable.", e); }
    }

    private void executeScript(String script) throws SQLException {
        try (Connection connection = connection(); StringReader reader = new StringReader(script)) {
            org.h2.tools.RunScript.execute(connection, reader);
        }
    }
}
