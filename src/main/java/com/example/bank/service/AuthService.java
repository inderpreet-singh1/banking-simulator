package com.example.bank.service;

import com.example.bank.dao.AccountDao;
import com.example.bank.dao.CustomerKycDao;
import com.example.bank.dao.LedgerDao;
import com.example.bank.dao.PasswordResetDao;
import com.example.bank.dao.SecurityAuditDao;
import com.example.bank.dao.TransactionDao;
import com.example.bank.dao.UserDao;
import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.AccountType;
import com.example.bank.model.CustomerKyc;
import com.example.bank.model.Role;
import com.example.bank.model.SavingsAccount;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionStatus;
import com.example.bank.model.TransactionType;
import com.example.bank.model.UserProfile;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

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

    public record CustomerRegistrationData(
            String username,
            char[] password,
            String fullName,
            LocalDate dob,
            String email,
            String mobile,
            boolean mobileVerified,
            String address,
            boolean hasForm60,
            String panNumber,
            String panName,
            String ckycId,
            String aadhaarNumber,
            boolean aadhaarConsent,
            AccountType accountType,
            BigDecimal openingBalance,
            char[] pin,
            char[] confirmPin
    ) {}

    public record RegistrationResult(
            String customerId,
            String username,
            String fullName,
            long accountNumber,
            AccountType accountType,
            BigDecimal balance,
            String panStatus,
            String maskedPan,
            String maskedMobile,
            String maskedAadhaar
    ) {}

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

    public RegistrationResult registerCustomer(CustomerRegistrationData data) {
        if (data == null) throw new ValidationException("Registration data is required.");
        char[] password = data.password() == null ? new char[0] : data.password();
        try {
            String normalizedUser = normalizeUsername(data.username());
            validatePassword(password);

            String fullName = data.fullName() == null ? "" : data.fullName().trim();
            if (fullName.length() < 2) {
                throw new ValidationException("Full Name must be at least 2 characters.");
            }
            if (data.dob() != null && data.dob().isAfter(LocalDate.now().minusYears(18))) {
                throw new ValidationException("Applicant must be at least 18 years old to open a self-operated bank account.");
            }

            String mobile = data.mobile() == null ? "" : data.mobile().trim();
            if (!CustomerKyc.isValidMobile(mobile)) {
                throw new ValidationException("Please enter a valid 10-digit Indian mobile number (e.g., +91 9876543210).");
            }

            boolean hasForm60 = data.hasForm60();
            String cleanPan = CustomerKyc.normalizePan(data.panNumber());
            if (!hasForm60) {
                if (cleanPan == null || !CustomerKyc.isValidPan(cleanPan)) {
                    throw new ValidationException("Invalid PAN format. PAN must be exactly 10 characters: 5 letters, 4 digits, 1 letter (e.g. ABCDE1234F). Or check Form 60 if eligible.");
                }
            }

            String aadhaarLast4 = null;
            if (data.aadhaarConsent() && data.aadhaarNumber() != null && !data.aadhaarNumber().isBlank()) {
                String cleanAadhaar = data.aadhaarNumber().replaceAll("[^0-9]", "");
                if (cleanAadhaar.length() == 12) {
                    aadhaarLast4 = cleanAadhaar.substring(8);
                } else if (cleanAadhaar.length() == 4) {
                    aadhaarLast4 = cleanAadhaar;
                } else {
                    throw new ValidationException("Please enter a valid 12-digit Aadhaar number for simulated verification.");
                }
            }

            AccountType accType = data.accountType() == null ? AccountType.SAVINGS : data.accountType();
            BigDecimal opening = data.openingBalance() == null
                    ? (accType == AccountType.SAVINGS ? new BigDecimal("500.00") : BigDecimal.ZERO)
                    : data.openingBalance();
            if (opening.compareTo(BigDecimal.ZERO) < 0) {
                throw new ValidationException("Opening deposit cannot be negative.");
            }
            if (accType == AccountType.SAVINGS && opening.compareTo(SavingsAccount.MINIMUM_BALANCE) < 0) {
                throw new ValidationException("Savings accounts require an opening deposit of at least ₹500.00.");
            }

            if (data.pin() != null && data.pin().length > 0) {
                if (data.pin().length < 4 || data.pin().length > 6) {
                    throw new ValidationException("Transaction PIN must be 4 to 6 digits.");
                }
                if (data.confirmPin() == null || !Arrays.equals(data.pin(), data.confirmPin())) {
                    throw new ValidationException("Transaction PIN and confirmation PIN do not match.");
                }
            }

            try (var connection = database.connection()) {
                connection.setAutoCommit(false);
                try {
                    if (users.exists(connection, normalizedUser)) {
                        throw new ValidationException("The username '" + normalizedUser + "' is already registered. Please choose another username.");
                    }

                    CustomerKycDao kycDao = new CustomerKycDao();
                    if (!hasForm60 && cleanPan != null && kycDao.panExists(connection, cleanPan, null)) {
                        throw new ValidationException("A customer with PAN " + CustomerKyc.maskPan(cleanPan) + " is already registered. Duplicate customer registration using the same PAN is prohibited under RBI guidelines.");
                    }

                    String customerId = kycDao.generateUniqueCustomerId(connection);

                    // 1. Insert user
                    users.insert(connection, normalizedUser, hasher.hash(password), Role.CUSTOMER, customerId);

                    // 2. Insert KYC
                    String panStatus = hasForm60 ? "UNVERIFIED" : "SIMULATED_DEMO_VERIFIED";
                    String kycStatus = hasForm60 ? "PENDING" : "VERIFIED";
                    String aadhaarStatus = (aadhaarLast4 != null) ? "SIMULATED_EKYC_LINKED" : "NOT_LINKED";
                    CustomerKyc kyc = new CustomerKyc(
                            customerId,
                            normalizedUser,
                            fullName,
                            data.dob(),
                            data.email(),
                            mobile,
                            data.mobileVerified(),
                            data.address(),
                            hasForm60,
                            hasForm60 ? null : cleanPan,
                            data.panName() == null || data.panName().isBlank() ? fullName : data.panName().trim(),
                            panStatus,
                            data.ckycId() == null || data.ckycId().isBlank() ? null : data.ckycId().trim(),
                            aadhaarLast4,
                            data.aadhaarConsent(),
                            aadhaarStatus,
                            "DEMO_SIMULATION",
                            kycStatus,
                            Instant.now(),
                            Instant.now()
                    );
                    if (kycDao.find(connection, normalizedUser) != null) {
                        kycDao.update(connection, kyc);
                    } else {
                        kycDao.insert(connection, kyc);
                    }

                    // 3. Update Profile
                    users.updateProfile(connection, normalizedUser, fullName, data.email(), mobile, data.address(), true, true, true);

                    // 4. Create Initial Bank Account
                    AccountDao accountDao = new AccountDao();
                    long accountNo = accountDao.insert(connection, normalizedUser, accType, opening);

                    // 5. If opening balance > 0, record initial transaction & ledger
                    if (opening.compareTo(BigDecimal.ZERO) > 0) {
                        String txId = UUID.randomUUID().toString();
                        TransactionRecord tx = new TransactionRecord(
                                txId, TransactionType.OPEN_ACCOUNT, null, accountNo,
                                opening, TransactionStatus.SUCCESS, null,
                                "Account opening initial deposit", normalizedUser, Instant.now()
                        );
                        new TransactionDao().insert(connection, tx);
                        new LedgerDao().post(connection, tx);
                    }

                    // 6. Set Transaction PIN if provided
                    if (data.pin() != null && data.pin().length >= 4) {
                        new PinService(database, null).setPinDirect(connection, normalizedUser, data.pin());
                    }

                    security.audit(connection, "CUSTOMER_REGISTERED_WITH_KYC", normalizedUser, Instant.now());
                    connection.commit();

                    return new RegistrationResult(
                            customerId,
                            normalizedUser,
                            fullName,
                            accountNo,
                            accType,
                            opening,
                            panStatus,
                            CustomerKyc.maskPan(hasForm60 ? null : cleanPan),
                            CustomerKyc.maskMobile(mobile),
                            CustomerKyc.maskAadhaar(aadhaarLast4)
                    );
                } catch (SQLException | RuntimeException e) {
                    try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    if (e instanceof ValidationException ve) throw ve;
                    if (e.getMessage() != null && (e.getMessage().contains("uq_customer_kyc_pan") || e.getMessage().contains("PAN"))) {
                        throw new ValidationException("A customer with this PAN is already registered. Duplicate PAN registration is prohibited.");
                    }
                    if (e.getMessage() != null && (e.getMessage().contains("PRIMARY KEY") || e.getMessage().contains("uq_bank_account_owner_type"))) {
                        throw new ValidationException("Account creation conflict detected.");
                    }
                    throw new BankException("Registration could not be completed: " + e.getMessage(), e);
                }
            } catch (SQLException e) {
                throw new BankException("Database connection error during registration.", e);
            }
        } finally {
            clear(password);
            if (data.pin() != null) clear(data.pin());
            if (data.confirmPin() != null) clear(data.confirmPin());
        }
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
            return new UserPrincipal(user.username(), user.role(), user.customerId());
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

    public UserProfile profile(UserPrincipal user) {
        if (user == null) throw new AuthorizationException("Please sign in to view your profile.");
        try (var connection = database.connection()) {
            return users.profile(connection, user.username());
        } catch (SQLException e) { throw new BankException("Profile could not be loaded.", e); }
    }

    public UserProfile updateProfile(UserPrincipal user, String requestedName, String email, String mobile,
                                     String address, boolean notifyTx, boolean notifySec, boolean notifyUpcoming) {
        if (user == null) throw new AuthorizationException("Please sign in to update your profile.");
        if (requestedName == null) throw new ValidationException("Display name cannot be empty.");
        String displayName = requestedName.trim();
        if (displayName.isEmpty() || displayName.length() > 80 || displayName.chars().anyMatch(Character::isISOControl))
            throw new ValidationException("Display name must contain 1–80 printable characters.");
        String cleanEmail = cleanOptional(email, 120);
        if (cleanEmail != null && !cleanEmail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"))
            throw new ValidationException("Enter a valid email address.");
        String cleanMobile = cleanOptional(mobile, 20);
        if (cleanMobile != null && !cleanMobile.matches("^[+0-9\\s-]{7,20}$"))
            throw new ValidationException("Enter a valid mobile number (7–20 digits/symbols).");
        String cleanAddress = cleanOptional(address, 250);
        Instant now = Instant.now();
        try (var connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                if (!users.exists(connection, user.username()))
                    throw new AuthorizationException("This user account is no longer available.");
                users.updateProfile(connection, user.username(), displayName, cleanEmail, cleanMobile,
                        cleanAddress, notifyTx, notifySec, notifyUpcoming);
                security.audit(connection, "PROFILE_UPDATED", user.username(), now);
                connection.commit();
                return users.profile(connection, user.username());
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        } catch (SQLException e) { throw new BankException("Profile could not be updated.", e); }
    }

    public List<UserDao.CustomerSummary> listCustomers(UserPrincipal admin, String query) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("This action requires administrator access.");
        try (var connection = database.connection()) {
            return users.listCustomers(connection, query);
        } catch (SQLException e) { throw new BankException("Could not list customers.", e); }
    }

    public List<SecurityAuditDao.SecurityEvent> securityEvents(UserPrincipal actor, String usernameFilter,
                                                               String eventTypeFilter, int limit) {
        if (actor == null) throw new AuthorizationException("Sign in to view security events.");
        String effectiveUser = actor.role() == Role.ADMIN ? usernameFilter : actor.username();
        try (var connection = database.connection()) {
            return security.listEvents(connection, effectiveUser, eventTypeFilter, limit);
        } catch (SQLException e) { throw new BankException("Could not load security audit events.", e); }
    }

    private String cleanOptional(String value, int maxLen) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > maxLen || trimmed.chars().anyMatch(Character::isISOControl))
            throw new ValidationException("Field exceeds maximum length of " + maxLen + " characters.");
        return trimmed;
    }
}
