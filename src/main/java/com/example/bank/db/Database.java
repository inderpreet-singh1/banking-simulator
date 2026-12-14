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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
            migrateBankingExpansion();
            migrateAccountClosureConstraint();
            migrateScheduledTransfers();
            migrateAccountLimitsAndKyc();
            migrateAccountNumbersTo12Digits();
            migrateAccountNumberConstraints();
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


    private void migrateBankingExpansion() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=6");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    seedBillProviders(connection);
                    seedForexRates(connection);
                    seedMutualFunds(connection);
                    seedSystemSettings(connection);
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(6,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Comprehensive banking expansion tables and demonstration reference data");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply banking expansion migration", e);
            }
        }
    }

    private void seedBillProviders(Connection connection) throws SQLException {
        String[][] providers = {
                {"ELEC_PSPCL", "ELECTRICITY", "Punjab State Power (PSPCL) - Demo"},
                {"ELEC_TATA", "ELECTRICITY", "Tata Power Distribution - Demo"},
                {"WATER_MC", "WATER", "Municipal Water Supply - Demo"},
                {"GAS_IGL", "GAS", "Indraprastha Gas (IGL) - Demo"},
                {"MOB_PRE_JIO", "MOBILE_PREPAID", "Jio Prepaid Mobile - Demo"},
                {"MOB_POST_AIRTEL", "MOBILE_POSTPAID", "Airtel Postpaid - Demo"},
                {"DTH_TATAPLAY", "DTH", "Tata Play DTH - Demo"},
                {"BB_ACT", "BROADBAND", "ACT Fibernet Broadband - Demo"},
                {"INT_JIOFIBER", "INTERNET", "JioFiber Internet - Demo"},
                {"UTIL_FASTAG", "OTHER", "Highway Toll / Municipal Utility - Demo"}
        };
        try (PreparedStatement stmt = connection.prepareStatement(
                "MERGE INTO bill_provider(provider_id,category,provider_name,active) KEY(provider_id) VALUES(?,?,?,TRUE)")) {
            for (String[] p : providers) {
                stmt.setString(1, p[0]); stmt.setString(2, p[1]); stmt.setString(3, p[2]);
                stmt.executeUpdate();
            }
        }
    }

    private void seedForexRates(Connection connection) throws SQLException {
        String[][] rates = {
                {"USD", "US Dollar", "84.2500"},
                {"EUR", "Euro", "91.4000"},
                {"GBP", "British Pound", "107.1500"},
                {"AED", "UAE Dirham", "22.9400"},
                {"SGD", "Singapore Dollar", "63.1000"},
                {"AUD", "Australian Dollar", "55.8000"},
                {"CAD", "Canadian Dollar", "60.4500"},
                {"JPY", "Japanese Yen", "0.5580"}
        };
        try (PreparedStatement stmt = connection.prepareStatement(
                "MERGE INTO forex_rate(currency_code,currency_name,rate_to_inr,updated_at) KEY(currency_code) VALUES(?,?,?,CURRENT_TIMESTAMP)")) {
            for (String[] r : rates) {
                stmt.setString(1, r[0]); stmt.setString(2, r[1]);
                stmt.setBigDecimal(3, new java.math.BigDecimal(r[2]));
                stmt.executeUpdate();
            }
        }
    }

    private void seedMutualFunds(Connection connection) throws SQLException {
        String[][] funds = {
                {"MF_EQ_BLUECHIP", "Apex Bluechip Large Cap Fund (Demo)", "EQUITY", "HIGH", "142.8500", "16.40"},
                {"MF_EQ_MIDCAP", "Horizon Midcap Growth Fund (Demo)", "EQUITY", "VERY_HIGH", "98.3200", "21.85"},
                {"MF_DEBT_BOND", "Sovereign Corporate Bond Fund (Demo)", "DEBT", "LOW", "34.6100", "7.45"},
                {"MF_DEBT_LIQUID", "InstaLiquid Short Term Debt (Demo)", "DEBT", "LOW", "18.9200", "6.80"},
                {"MF_HYB_BAL", "Dynamic Balanced Advantage Fund (Demo)", "HYBRID", "MODERATE", "64.1500", "12.90"}
        };
        try (PreparedStatement stmt = connection.prepareStatement(
                "MERGE INTO mutual_fund(fund_code,fund_name,category,risk_level,nav,one_year_return) KEY(fund_code) VALUES(?,?,?,?,?,?)")) {
            for (String[] f : funds) {
                stmt.setString(1, f[0]); stmt.setString(2, f[1]); stmt.setString(3, f[2]);
                stmt.setString(4, f[3]); stmt.setBigDecimal(5, new java.math.BigDecimal(f[4]));
                stmt.setBigDecimal(6, new java.math.BigDecimal(f[5]));
                stmt.executeUpdate();
            }
        }
    }

    private void seedSystemSettings(Connection connection) throws SQLException {
        String[][] settings = {
                {"fd.rate.6m", "6.25"},
                {"fd.rate.12m", "6.85"},
                {"fd.rate.24m", "7.10"},
                {"fd.rate.36m", "7.25"},
                {"fd.rate.60m", "7.50"},
                {"fd.penalty.rate", "1.00"},
                {"rd.rate.default", "6.60"},
                {"savings.interest.rate", "3.50"}
        };
        try (PreparedStatement stmt = connection.prepareStatement(
                "MERGE INTO system_setting(setting_key,setting_value,updated_by,updated_at) KEY(setting_key) VALUES(?,?,?,CURRENT_TIMESTAMP)")) {
            for (String[] s : settings) {
                stmt.setString(1, s[0]); stmt.setString(2, s[1]); stmt.setString(3, "system");
                stmt.executeUpdate();
            }
        }
    }


    private void migrateAccountClosureConstraint() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=7");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    try (PreparedStatement findConstraints = connection.prepareStatement(
                            "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS " +
                                    "WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME='BANK_ACCOUNT' AND CONSTRAINT_TYPE='CHECK'");
                         ResultSet rows = findConstraints.executeQuery()) {
                        List<String> names = new java.util.ArrayList<>();
                        while (rows.next()) names.add(rows.getString(1));
                        for (String name : names) {
                            try (Statement st = connection.createStatement()) {
                                st.execute("ALTER TABLE bank_account DROP CONSTRAINT IF EXISTS \"" + name.replace("\"", "") + "\"");
                            }
                        }
                    }
                    try (Statement st = connection.createStatement()) {
                        st.execute("ALTER TABLE bank_account ADD CONSTRAINT chk_bank_account_balance CHECK (balance >= 0)");
                        st.execute("ALTER TABLE bank_account ADD CONSTRAINT chk_bank_account_status CHECK (status IN ('ACTIVE','INACTIVE','FROZEN','CLOSED'))");
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(7,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Allow CLOSED status on migrated bank_account tables");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply account closure constraint migration", e);
            }
        }
    }

    private void migrateScheduledTransfers() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=8");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("ALTER TABLE beneficiary ADD COLUMN IF NOT EXISTS is_favorite BOOLEAN NOT NULL DEFAULT FALSE");
                        statement.execute("ALTER TABLE beneficiary ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE");
                        statement.execute("ALTER TABLE beneficiary ADD COLUMN IF NOT EXISTS daily_limit DECIMAL(19,2) NOT NULL DEFAULT 100000.00");
                        statement.execute("ALTER TABLE beneficiary ADD COLUMN IF NOT EXISTS last_used_at TIMESTAMP");
                        statement.execute("CREATE INDEX IF NOT EXISTS idx_beneficiary_favorite ON beneficiary(owner_username, is_favorite, is_active)");
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(8,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Beneficiary controls and durable scheduled/recurring transfers");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply scheduled transfer migration", e);
            }
        }
    }

    private void migrateAccountLimitsAndKyc() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=9");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("ALTER TABLE app_user ADD COLUMN IF NOT EXISTS customer_id VARCHAR(20)");
                        statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_app_user_customer_id ON app_user(customer_id)");

                        statement.execute("ALTER TABLE bank_account ADD COLUMN IF NOT EXISTS customer_id VARCHAR(20)");

                        statement.execute("CREATE TABLE IF NOT EXISTS customer_kyc (" +
                                "customer_id VARCHAR(20) PRIMARY KEY," +
                                "username VARCHAR(64) NOT NULL UNIQUE REFERENCES app_user(username)," +
                                "full_name VARCHAR(120) NOT NULL," +
                                "dob DATE," +
                                "email VARCHAR(120)," +
                                "mobile VARCHAR(20) NOT NULL," +
                                "mobile_verified BOOLEAN NOT NULL DEFAULT FALSE," +
                                "address VARCHAR(250)," +
                                "has_form60 BOOLEAN NOT NULL DEFAULT FALSE," +
                                "pan_number VARCHAR(10)," +
                                "pan_name VARCHAR(120)," +
                                "pan_status VARCHAR(32) NOT NULL DEFAULT 'UNVERIFIED'," +
                                "ckyc_id VARCHAR(20)," +
                                "aadhaar_last4 VARCHAR(4)," +
                                "aadhaar_consent BOOLEAN NOT NULL DEFAULT FALSE," +
                                "aadhaar_status VARCHAR(32) NOT NULL DEFAULT 'NOT_LINKED'," +
                                "kyc_mode VARCHAR(32) NOT NULL DEFAULT 'DEMO_SIMULATION'," +
                                "kyc_status VARCHAR(32) NOT NULL DEFAULT 'PENDING'," +
                                "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                                "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                                "CONSTRAINT uq_customer_kyc_pan UNIQUE (pan_number)" +
                                ")");

                        boolean constraintExists = false;
                        try (ResultSet rs = connection.getMetaData().getIndexInfo(null, "PUBLIC", "BANK_ACCOUNT", false, false)) {
                            while (rs.next()) {
                                String idxName = rs.getString("INDEX_NAME");
                                if (idxName != null && idxName.equalsIgnoreCase("uq_bank_account_owner_type")) {
                                    constraintExists = true;
                                    break;
                                }
                            }
                        }
                        if (!constraintExists) {
                            try {
                                statement.execute("ALTER TABLE bank_account ADD CONSTRAINT uq_bank_account_owner_type UNIQUE(owner_username, account_type)");
                            } catch (SQLException ignore) {
                                // Already present or created by schema.sql
                            }
                        }
                    }

                    // Backfill customer_id in app_user where null
                    try (PreparedStatement findUsers = connection.prepareStatement("SELECT username, role, created_at FROM app_user WHERE customer_id IS NULL ORDER BY created_at, username");
                         ResultSet userRows = findUsers.executeQuery()) {
                        int index = 1000001;
                        while (userRows.next()) {
                            String uname = userRows.getString("username");
                            String cid = "AVN" + (index++);
                            try (PreparedStatement updateU = connection.prepareStatement("UPDATE app_user SET customer_id=? WHERE username=?")) {
                                updateU.setString(1, cid);
                                updateU.setString(2, uname);
                                updateU.executeUpdate();
                            }
                            try (PreparedStatement updateA = connection.prepareStatement("UPDATE bank_account SET customer_id=? WHERE owner_username=?")) {
                                updateA.setString(1, cid);
                                updateA.setString(2, uname);
                                updateA.executeUpdate();
                            }
                            // Also ensure customer_kyc record exists
                            try (PreparedStatement checkKyc = connection.prepareStatement("SELECT 1 FROM customer_kyc WHERE username=?")) {
                                checkKyc.setString(1, uname);
                                try (ResultSet rs = checkKyc.executeQuery()) {
                                    if (!rs.next()) {
                                        String fullName = uname.equalsIgnoreCase("admin") ? "System Administrator"
                                                : uname.equalsIgnoreCase("customer") ? "John Doe"
                                                : uname.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + uname.substring(1);
                                        String pan = uname.equalsIgnoreCase("admin") ? "ADMAB1234A"
                                                : uname.equalsIgnoreCase("customer") ? "ABCDE1234F"
                                                : null;
                                        String mobile = uname.equalsIgnoreCase("admin") ? "+91 9876543210"
                                                : "+91 98765" + String.format("%05d", (index % 100000));
                                        try (PreparedStatement insertKyc = connection.prepareStatement(
                                                "INSERT INTO customer_kyc(customer_id,username,full_name,email,mobile,mobile_verified,has_form60,pan_number,pan_name,pan_status,kyc_mode,kyc_status) " +
                                                        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")) {
                                            insertKyc.setString(1, cid);
                                            insertKyc.setString(2, uname);
                                            insertKyc.setString(3, fullName);
                                            insertKyc.setString(4, uname + "@avenor.bank");
                                            insertKyc.setString(5, mobile);
                                            insertKyc.setBoolean(6, true);
                                            insertKyc.setBoolean(7, pan == null);
                                            insertKyc.setString(8, pan);
                                            insertKyc.setString(9, pan == null ? null : fullName);
                                            insertKyc.setString(10, pan == null ? "UNVERIFIED" : "SIMULATED_DEMO_VERIFIED");
                                            insertKyc.setString(11, "DEMO_SIMULATION");
                                            insertKyc.setString(12, pan == null ? "PENDING" : "VERIFIED");
                                            insertKyc.executeUpdate();
                                        }
                                    }
                                }
                            }
                        }
                    }

                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(9,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Enforce max two accounts per customer and comprehensive KYC profile");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply account limits and KYC migration", e);
            }
        }
    }

    private void migrateAccountNumbersTo12Digits() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=10");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }

                    // Find all accounts that are not 12 digits (i.e. < 100000000000L)
                    List<Long> legacyAccountNos = new ArrayList<>();
                    try (PreparedStatement findLegacy = connection.prepareStatement("SELECT account_no FROM bank_account WHERE account_no < 100000000000L ORDER BY account_no")) {
                        try (ResultSet rs = findLegacy.executeQuery()) {
                            while (rs.next()) {
                                legacyAccountNos.add(rs.getLong("account_no"));
                            }
                        }
                    }

                    if (!legacyAccountNos.isEmpty()) {
                        java.security.SecureRandom rng = new java.security.SecureRandom();
                        Set<Long> existing12 = new HashSet<>();
                        try (PreparedStatement find12 = connection.prepareStatement("SELECT account_no FROM bank_account WHERE account_no >= 100000000000L")) {
                            try (ResultSet rs = find12.executeQuery()) {
                                while (rs.next()) {
                                    existing12.add(rs.getLong("account_no"));
                                }
                            }
                        }

                        // Map legacy account number -> new 12-digit number (100000000000 - 999999999999)
                        Map<Long, Long> mapping = new HashMap<>();
                        for (Long oldNo : legacyAccountNos) {
                            long candidate;
                            do {
                                candidate = 100_000_000_000L + (Math.abs(rng.nextLong()) % 900_000_000_000L);
                            } while (existing12.contains(candidate) || mapping.containsValue(candidate));
                            mapping.put(oldNo, candidate);
                            existing12.add(candidate);
                        }

                        // Temporarily disable referential integrity in H2 to safely update all tables
                        try (Statement stmt = connection.createStatement()) {
                            stmt.execute("SET REFERENTIAL_INTEGRITY FALSE");
                        }

                        try {
                            for (Map.Entry<Long, Long> entry : mapping.entrySet()) {
                                long oldNo = entry.getKey();
                                long newNo = entry.getValue();

                                updateAccountColumn(connection, "bank_account", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "bank_transaction", "source_account", oldNo, newNo);
                                updateAccountColumn(connection, "bank_transaction", "destination_account", oldNo, newNo);
                                updateAccountColumn(connection, "ledger_entry", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "beneficiary", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "scheduled_transfer", "source_account", oldNo, newNo);
                                updateAccountColumn(connection, "scheduled_transfer", "recipient_account", oldNo, newNo);
                                updateAccountColumn(connection, "fraud_alert", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "fixed_deposit", "linked_account", oldNo, newNo);
                                updateAccountColumn(connection, "recurring_deposit", "linked_account", oldNo, newNo);
                                updateAccountColumn(connection, "loan_application", "linked_account", oldNo, newNo);
                                updateAccountColumn(connection, "insurance_policy", "linked_account", oldNo, newNo);
                                updateAccountColumn(connection, "bill_payment", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "debit_card", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "forex_transaction", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "upi_profile", "linked_account", oldNo, newNo);
                                updateAccountColumn(connection, "mf_transaction", "account_no", oldNo, newNo);
                                updateAccountColumn(connection, "sip_schedule", "account_no", oldNo, newNo);
                            }
                        } finally {
                            try (Statement stmt = connection.createStatement()) {
                                stmt.execute("SET REFERENTIAL_INTEGRITY TRUE");
                            }
                        }
                    }

                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(10,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Migrate account numbers to professional 12-digit format");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply 12-digit account number migration", e);
            }
        }
    }

    private static void updateAccountColumn(Connection conn, String table, String column, long oldVal, long newVal) {
        try (PreparedStatement stmt = conn.prepareStatement("UPDATE " + table + " SET " + column + "=? WHERE " + column + "=?")) {
            stmt.setLong(1, newVal);
            stmt.setLong(2, oldVal);
            stmt.executeUpdate();
        } catch (SQLException ignore) {
            // Table or column might not exist in some configurations or partial schemas
        }
    }

    private void migrateAccountNumberConstraints() {
        synchronized (MIGRATION_LOCK) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM schema_version WHERE version=11");
                         ResultSet row = query.executeQuery()) {
                        if (row.next()) { connection.commit(); return; }
                    }
                    try (Statement stmt = connection.createStatement()) {
                        stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_bank_account_no ON bank_account(account_no)");
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO schema_version(version,description,applied_at) VALUES(11,?,CURRENT_TIMESTAMP)")) {
                        insert.setString(1, "Enforce unique account number index");
                        insert.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not apply account number constraint migration", e);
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
