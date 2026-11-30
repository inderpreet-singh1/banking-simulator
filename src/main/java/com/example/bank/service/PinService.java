package com.example.bank.service;

import com.example.bank.dao.SecurityAuditDao;
import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;

/** Manages salted PBKDF2-HMAC-SHA256 transaction PINs, attempt limits, and lockouts. */
public final class PinService {
    public static final int MAX_PIN_FAILURES = 5;
    private static final long PIN_LOCK_MILLIS = 300_000L; // 5 minutes

    public record PinStatus(boolean configured, int failedAttempts, Instant lockedUntil) {
        public boolean isLocked(Instant now) {
            return lockedUntil != null && now.isBefore(lockedUntil);
        }
    }

    private final Database database;
    private final PasswordHasher hasher = new PasswordHasher();
    private final SecurityAuditDao audit = new SecurityAuditDao();
    private final NotificationService notifications;

    public PinService(Database database, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.notifications = notifications;
    }

    public boolean hasPin(UserPrincipal user) {
        if (user == null) return false;
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT 1 FROM transaction_pin WHERE username=?")) {
            stmt.setString(1, user.username());
            try (ResultSet row = stmt.executeQuery()) {
                return row.next();
            }
        } catch (SQLException e) {
            throw new BankException("Could not check transaction PIN status.", e);
        }
    }

    public PinStatus status(UserPrincipal user) {
        if (user == null) throw new AuthorizationException("Sign in to view PIN status.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT failed_attempts,locked_until FROM transaction_pin WHERE username=?")) {
            stmt.setString(1, user.username());
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) return new PinStatus(false, 0, null);
                Timestamp locked = row.getTimestamp("locked_until");
                return new PinStatus(true, row.getInt("failed_attempts"), locked == null ? null : locked.toInstant());
            }
        } catch (SQLException e) {
            throw new BankException("Could not load transaction PIN status.", e);
        }
    }

    public void setPin(UserPrincipal user, char[] pin, char[] confirmPin) {
        if (user == null) throw new AuthorizationException("Sign in to set a transaction PIN.");
        char[] p1 = pin == null ? new char[0] : pin;
        char[] p2 = confirmPin == null ? new char[0] : confirmPin;
        try {
            validatePinFormat(p1);
            if (!Arrays.equals(p1, p2)) throw new ValidationException("Transaction PIN and confirmation PIN do not match.");
            String hash = hasher.hash(p1);
            Instant now = Instant.now();
            try (Connection connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    if (exists(connection, user.username())) {
                        throw new ValidationException("A transaction PIN is already configured. Use Change PIN or Reset PIN.");
                    }
                    try (PreparedStatement stmt = connection.prepareStatement(
                            "INSERT INTO transaction_pin(username,pin_hash,failed_attempts,locked_until,updated_at) VALUES(?,?,0,NULL,?)")) {
                        stmt.setString(1, user.username());
                        stmt.setString(2, hash);
                        stmt.setTimestamp(3, Timestamp.from(now));
                        stmt.executeUpdate();
                    }
                    audit.audit(connection, "PIN_SET", user.username(), now);
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    rollback(connection, e);
                    throw e;
                }
            } catch (SQLException e) {
                if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                    throw new ValidationException("A transaction PIN is already configured. Use Change PIN or Reset PIN.");
                }
                throw new BankException("Could not save transaction PIN.", e);
            }
            if (notifications != null) {
                notifications.notify(user.username(), "SECURITY", "Transaction PIN Enabled",
                        "Your 4-6 digit transaction PIN has been set securely.");
            }
        } finally {
            clear(p1);
            clear(p2);
        }
    }

    public void setPinDirect(Connection connection, String username, char[] pin) throws SQLException {
        if (pin == null || pin.length < 4 || pin.length > 6) return;
        String hash = hasher.hash(pin);
        Instant now = Instant.now();
        try (PreparedStatement stmt = connection.prepareStatement(
                "MERGE INTO transaction_pin(username,pin_hash,failed_attempts,locked_until,updated_at) KEY(username) VALUES(?,?,0,NULL,?)")) {
            stmt.setString(1, username);
            stmt.setString(2, hash);
            stmt.setTimestamp(3, Timestamp.from(now));
            stmt.executeUpdate();
        }
        audit.audit(connection, "PIN_SET", username, now);
    }

    public void changePin(UserPrincipal user, char[] currentPin, char[] newPin, char[] confirmPin) {
        if (user == null) throw new AuthorizationException("Sign in to change your transaction PIN.");
        char[] cur = currentPin == null ? new char[0] : currentPin;
        char[] next = newPin == null ? new char[0] : newPin;
        char[] conf = confirmPin == null ? new char[0] : confirmPin;
        try {
            verifyPin(user, cur);
            validatePinFormat(next);
            if (!Arrays.equals(next, conf)) throw new ValidationException("New PIN and confirmation PIN do not match.");
            String hash = hasher.hash(next);
            Instant now = Instant.now();
            try (Connection connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement stmt = connection.prepareStatement(
                            "UPDATE transaction_pin SET pin_hash=?,failed_attempts=0,locked_until=NULL,updated_at=? WHERE username=?")) {
                        stmt.setString(1, hash);
                        stmt.setTimestamp(2, Timestamp.from(now));
                        stmt.setString(3, user.username());
                        if (stmt.executeUpdate() != 1) throw new ValidationException("No transaction PIN found.");
                    }
                    audit.audit(connection, "PIN_CHANGED", user.username(), now);
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    rollback(connection, e);
                    throw e;
                }
            } catch (SQLException e) {
                throw new BankException("Could not update transaction PIN.", e);
            }
            if (notifications != null) {
                notifications.notify(user.username(), "SECURITY", "Transaction PIN Changed",
                        "Your transaction PIN was updated successfully.");
            }
        } finally {
            clear(cur);
            clear(next);
            clear(conf);
        }
    }

    public void resetPinWithPassword(UserPrincipal user, AuthService auth, char[] accountPassword,
                                     char[] newPin, char[] confirmPin) {
        if (user == null) throw new AuthorizationException("Sign in to reset your transaction PIN.");
        char[] pwd = accountPassword == null ? new char[0] : accountPassword;
        char[] next = newPin == null ? new char[0] : newPin;
        char[] conf = confirmPin == null ? new char[0] : confirmPin;
        try {
            if (!auth.passwordMatches(user.username(), pwd)) {
                throw new AuthorizationException("Account password is incorrect.");
            }
            validatePinFormat(next);
            if (!Arrays.equals(next, conf)) throw new ValidationException("New PIN and confirmation PIN do not match.");
            String hash = hasher.hash(next);
            Instant now = Instant.now();
            try (Connection connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement stmt = connection.prepareStatement(
                            "MERGE INTO transaction_pin(username,pin_hash,failed_attempts,locked_until,updated_at) KEY(username) VALUES(?,?,0,NULL,?)")) {
                        stmt.setString(1, user.username());
                        stmt.setString(2, hash);
                        stmt.setTimestamp(3, Timestamp.from(now));
                        stmt.executeUpdate();
                    }
                    audit.audit(connection, "PIN_RESET", user.username(), now);
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    rollback(connection, e);
                    throw e;
                }
            } catch (SQLException e) {
                throw new BankException("Could not reset transaction PIN.", e);
            }
            if (notifications != null) {
                notifications.notify(user.username(), "SECURITY", "Transaction PIN Reset",
                        "Your transaction PIN was reset using your account password.");
            }
        } finally {
            clear(pwd);
            clear(next);
            clear(conf);
        }
    }

    public void verifyPin(UserPrincipal user, char[] pin) {
        if (user == null) throw new AuthorizationException("Sign in to authorize this transaction.");
        char[] supplied = pin == null ? new char[0] : pin;
        try {
            if (supplied.length == 0) throw new ValidationException("Transaction PIN is required.");
            Instant now = Instant.now();
            try (Connection connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    String storedHash;
                    int failures;
                    Instant lockedUntil;
                    try (PreparedStatement select = connection.prepareStatement(
                            "SELECT pin_hash,failed_attempts,locked_until FROM transaction_pin WHERE username=? FOR UPDATE")) {
                        select.setString(1, user.username());
                        try (ResultSet row = select.executeQuery()) {
                            if (!row.next()) {
                                connection.rollback();
                                throw new ValidationException("Please set a transaction PIN in Security / Safety Centre before transacting.");
                            }
                            storedHash = row.getString("pin_hash");
                            failures = row.getInt("failed_attempts");
                            Timestamp locked = row.getTimestamp("locked_until");
                            lockedUntil = locked == null ? null : locked.toInstant();
                        }
                    }
                    if (lockedUntil != null && now.isBefore(lockedUntil)) {
                        audit.audit(connection, "PIN_BLOCKED", user.username(), now);
                        connection.commit();
                        throw new AuthorizationException("Transaction PIN is temporarily locked due to repeated failed attempts. Try again later.");
                    }
                    if (hasher.verify(supplied, storedHash)) {
                        if (failures > 0 || lockedUntil != null) {
                            try (PreparedStatement reset = connection.prepareStatement(
                                    "UPDATE transaction_pin SET failed_attempts=0,locked_until=NULL WHERE username=?")) {
                                reset.setString(1, user.username());
                                reset.executeUpdate();
                            }
                        }
                        connection.commit();
                        return;
                    }
                    int nextFailures = failures + 1;
                    Instant nextLock = nextFailures >= MAX_PIN_FAILURES ? now.plusMillis(PIN_LOCK_MILLIS) : null;
                    try (PreparedStatement fail = connection.prepareStatement(
                            "UPDATE transaction_pin SET failed_attempts=?,locked_until=? WHERE username=?")) {
                        fail.setInt(1, nextFailures);
                        fail.setTimestamp(2, nextLock == null ? null : Timestamp.from(nextLock));
                        fail.setString(3, user.username());
                        fail.executeUpdate();
                    }
                    audit.audit(connection, nextLock != null ? "PIN_LOCKED" : "PIN_FAILED", user.username(), now);
                    connection.commit();
                    if (nextLock != null) {
                        if (notifications != null) {
                            notifications.notify(user.username(), "SECURITY", "Transaction PIN Locked",
                                    "Your transaction PIN was temporarily locked after " + MAX_PIN_FAILURES + " incorrect attempts.");
                        }
                        throw new AuthorizationException("Incorrect transaction PIN. PIN is now locked for 5 minutes.");
                    }
                    throw new AuthorizationException("Incorrect transaction PIN (" + (MAX_PIN_FAILURES - nextFailures) + " attempts remaining).");
                } catch (SQLException | RuntimeException e) {
                    if (!(e instanceof AuthorizationException || e instanceof ValidationException)) {
                        rollback(connection, e);
                    }
                    throw e;
                }
            } catch (SQLException e) {
                throw new BankException("Could not verify transaction PIN.", e);
            }
        } finally {
            clear(supplied);
        }
    }

    public static void validatePinFormat(char[] pin) {
        if (pin == null || pin.length < 4 || pin.length > 6) {
            throw new ValidationException("Transaction PIN must be 4 to 6 numeric digits.");
        }
        for (char c : pin) {
            if (c < '0' || c > '9') {
                throw new ValidationException("Transaction PIN must contain digits 0-9 only.");
            }
        }
    }

    private boolean exists(Connection connection, String username) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("SELECT 1 FROM transaction_pin WHERE username=?")) {
            stmt.setString(1, username);
            try (ResultSet row = stmt.executeQuery()) {
                return row.next();
            }
        }
    }

    private void rollback(Connection connection, Throwable error) {
        try { connection.rollback(); }
        catch (SQLException rollback) { error.addSuppressed(rollback); }
    }

    private void clear(char[] chars) {
        if (chars != null) Arrays.fill(chars, '\0');
    }
}
