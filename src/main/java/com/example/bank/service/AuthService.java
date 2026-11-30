package com.example.bank.service;

import com.example.bank.dao.UserDao;
import com.example.bank.dao.SecurityAuditDao;
import com.example.bank.dao.PasswordResetDao;
import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.logging.Logger;

public final class AuthService {
    private static final Logger LOG = Logger.getLogger(AuthService.class.getName());
    private static final String DUMMY_HASH = new PasswordHasher().hash("unused-dummy-password".toCharArray());
    private static final int MAX_FAILURES = 5;
    private static final long LOCK_MILLIS = 60_000;

    private final Database database;
    private final UserDao users = new UserDao();
    private final SecurityAuditDao security = new SecurityAuditDao();
    private final PasswordResetDao resets = new PasswordResetDao();
    private final PasswordHasher hasher = new PasswordHasher();
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(Database database) { this.database = database; }

    public void register(String username, char[] password) {
        try {
            String normalized = normalizeUsername(username);
            validatePassword(password);
            try (var connection = database.connection()) {
                connection.setAutoCommit(false);
                users.insert(connection, normalized, hasher.hash(password), Role.CUSTOMER);
                security.audit(connection, "USER_REGISTERED", normalized, Instant.now());
                connection.commit();
            } catch (SQLException e) {
                if (e.getSQLState() != null && e.getSQLState().startsWith("23"))
                    throw new ValidationException("That username is already registered.");
                throw new BankException("Registration could not be completed.", e);
            }
        } finally { clear(password); }
    }

    public UserPrincipal login(String username, char[] password) {
        String normalized = normalizeLogin(username);
        char[] supplied = password == null ? new char[0] : password;
        try {
            Instant now = Instant.now();
            String identityHash = SecurityAuditDao.identityHash(normalized);
            UserDao.UserRow user;
            SecurityAuditDao.LoginState state;
            try (var connection = database.connection()) {
                state = security.state(connection, identityHash);
                if (state.lockedAt(now)) {
                    hasher.verify(supplied, DUMMY_HASH);
                    state = security.recordLogin(connection, normalized.length() <= 64 ? normalized : "<unknown user>",
                            identityHash, false, now, MAX_FAILURES, LOCK_MILLIS);
                    logFailure("<unknown user>");
                    throw new AuthorizationException("Incorrect username or password.");
                }
                user = normalized.length() > 64 ? null : users.find(connection, normalized);
                boolean valid = hasher.verify(supplied, user == null ? DUMMY_HASH : user.passwordHash());
                if (user == null || !valid) {
                    state = security.recordLogin(connection, user == null ? "<unknown user>" : normalized,
                            identityHash, false, now, MAX_FAILURES, LOCK_MILLIS);
                    logFailure(user == null ? "<unknown user>" : normalized);
                    throw new AuthorizationException("Incorrect username or password.");
                }
                state = security.recordLogin(connection, normalized, identityHash, true, now, MAX_FAILURES, LOCK_MILLIS);
            }
            catch (SQLException e) { throw new BankException("Login could not be completed.", e); }
            if (state.lockedAt(now)) {
                logFailure("<unknown user>");
                throw new AuthorizationException("Incorrect username or password.");
            }
            return new UserPrincipal(user.username(), user.role());
        } finally { clear(supplied); }
    }

    public void changePassword(UserPrincipal user, char[] currentPassword, char[] newPassword) {
        char[] current = currentPassword == null ? new char[0] : currentPassword;
        char[] next = newPassword == null ? new char[0] : newPassword;
        try {
            validatePassword(next);
            try (var connection = database.connection()) {
                UserDao.UserRow row = users.find(connection, user.username());
                if (row == null || !hasher.verify(current, row.passwordHash()))
                    throw new AuthorizationException("Current password is incorrect.");
                connection.setAutoCommit(false);
                users.updatePassword(connection, user.username(), hasher.hash(next));
                security.audit(connection, "PASSWORD_CHANGED", user.username(), Instant.now());
                connection.commit();
            } catch (SQLException e) { throw new BankException("Password could not be changed.", e); }
        } finally { clear(current); clear(next); }
    }

    public String displayName(UserPrincipal user) {
        if (user == null) throw new AuthorizationException("Please sign in to view your profile.");
        try (var connection = database.connection()) {
            return users.displayName(connection, user.username());
        } catch (SQLException e) { throw new BankException("Profile could not be loaded.", e); }
    }

    public void updateDisplayName(UserPrincipal user, String requestedName) {
        if (user == null) throw new AuthorizationException("Please sign in to update your profile.");
        if (requestedName == null) throw new ValidationException("Display name cannot be empty.");
        String displayName = requestedName.trim();
        if (displayName.isEmpty() || displayName.length() > 80 || displayName.chars().anyMatch(Character::isISOControl))
            throw new ValidationException("Display name must contain 1–80 printable characters.");
        Instant now = Instant.now();
        try (var connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                if (!users.exists(connection, user.username())) throw new AuthorizationException("This user account is no longer available.");
                users.updateDisplayName(connection, user.username(), displayName);
                security.audit(connection, "PROFILE_UPDATED", user.username(), now);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        } catch (SQLException e) { throw new BankException("Profile could not be updated.", e); }
    }

    public void recordSessionRevocation(UserPrincipal user, int revokedCount) {
        if (revokedCount < 1) return;
        try (var connection = database.connection()) {
            security.audit(connection, "SESSIONS_REVOKED", user.username(), Instant.now());
        } catch (SQLException e) { throw new BankException("Security event could not be recorded.", e); }
    }

    /** Issues a 15-minute one-time reset token. The caller must deliver it out of band. */
    public String issuePasswordReset(String username, UserPrincipal administrator) {
        if (administrator == null || administrator.role() != Role.ADMIN)
            throw new AuthorizationException("This action requires administrator access.");
        String normalized = normalizeUsername(username);
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        try (var connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                if (!users.exists(connection, normalized)) throw new ValidationException("No registered user has that username.");
                resets.invalidate(connection, normalized, now);
                resets.insert(connection, hashResetToken(token), normalized, administrator.username(), now, now.plusSeconds(900));
                security.audit(connection, "PASSWORD_RESET_ISSUED", normalized, now);
                connection.commit();
                return token;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) { throw new BankException("Could not issue a password reset token.", e); }
    }

    /** Completes a reset using an unexpired single-use token and invalidates login lockout state. */
    public void resetPassword(String username, String token, char[] newPassword) {
        char[] next = newPassword == null ? new char[0] : newPassword;
        try {
            String normalized = normalizeUsername(username);
            validatePassword(next);
            if (token == null || token.isBlank() || token.length() > 128)
                throw new ValidationException("Reset code is invalid or expired.");
            Instant now = Instant.now();
            try (var connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    if (!resets.consume(connection, hashResetToken(token.trim()), normalized, now))
                        throw new ValidationException("Reset code is invalid or expired.");
                    users.updatePassword(connection, normalized, hasher.hash(next));
                    resets.invalidate(connection, normalized, now);
                    try (var statement = connection.prepareStatement("DELETE FROM auth_login_state WHERE identity_hash=?")) {
                        statement.setString(1, SecurityAuditDao.identityHash(normalized));
                        statement.executeUpdate();
                    }
                    security.audit(connection, "PASSWORD_RESET_COMPLETED", normalized, now);
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    connection.rollback();
                    throw e;
                }
            } catch (SQLException e) { throw new BankException("Password reset could not be completed.", e); }
        } finally { clear(next); }
    }

    private String hashResetToken(String token) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is unavailable.", e); }
    }

    public void seedIfMissing(String username, char[] password, Role role) {
        try {
            validatePassword(password);
            String normalized = normalizeUsername(username);
            try (var connection = database.connection()) {
                if (!users.exists(connection, normalized)) users.insert(connection, normalized, hasher.hash(password), role);
            } catch (SQLException e) { throw new BankException("Could not initialize user '" + normalized + "'.", e); }
        } finally { clear(password); }
    }

    public void seedOrUpdate(String username, char[] password, Role role) {
        try {
            validatePassword(password);
            String normalized = normalizeUsername(username);
            String hash = hasher.hash(password);
            try (var connection = database.connection()) {
                if (users.exists(connection, normalized)) users.updateSeedCredentials(connection, normalized, hash, role);
                else users.insert(connection, normalized, hash, role);
            } catch (SQLException e) { throw new BankException("Could not apply configured credentials for '" + normalized + "'.", e); }
        } finally { clear(password); }
    }

    public boolean passwordMatches(String username, char[] password) {
        char[] supplied = password == null ? new char[0] : password;
        try (var connection = database.connection()) {
            UserDao.UserRow user = users.find(connection, normalizeLogin(username));
            return user != null && hasher.verify(supplied, user.passwordHash());
        } catch (SQLException e) { throw new BankException("Could not verify configured credentials.", e); }
        finally { clear(supplied); }
    }

    private String normalizeUsername(String username) {
        String normalized = normalizeLogin(username);
        if (!normalized.matches("[a-z0-9._-]{3,64}"))
            throw new ValidationException("Username must be 3–64 letters, digits, dots, dashes or underscores.");
        return normalized;
    }

    private String normalizeLogin(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    private void validatePassword(char[] password) {
        if (password == null || password.length < 12 || password.length > 128)
            throw new ValidationException("Password must contain 12–128 characters.");
    }

    private void logFailure(String username) { LOG.warning("Failed login attempt for username " + username); }

    private void clear(char[] password) {
        if (password != null) Arrays.fill(password, '\0');
    }
}
