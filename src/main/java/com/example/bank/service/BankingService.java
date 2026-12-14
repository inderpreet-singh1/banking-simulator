package com.example.bank.service;

import com.example.bank.dao.AccountDao;
import com.example.bank.dao.AccountRepository;
import com.example.bank.dao.LedgerDao;
import com.example.bank.dao.TransactionDao;
import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.InsufficientFundsException;
import com.example.bank.exception.IdempotencyConflictException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class BankingService {
    private static final Logger LOG = Logger.getLogger(BankingService.class.getName());
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal MAX_BALANCE = new BigDecimal("99999999999999999.99");
    // Fixed stripes bound local lock memory; H2 row locks also coordinate separate service instances.
    private static final ReentrantLock[] ACCOUNT_LOCKS = java.util.stream.IntStream.range(0, 256)
            .mapToObj(ignored -> new ReentrantLock()).toArray(ReentrantLock[]::new);

    private final Database database;
    private final AccountRepository accounts;
    private final TransactionDao transactions;
    private final PinService pins;
    private final LedgerDao ledger = new LedgerDao();
    private final FraudDetectionService fraud;
    private final TransactionLimitPolicy limits;
    private final TransactionMonitor monitor = new TransactionMonitor();

    public BankingService(Database database) { this(database, new AccountDao()); }

    public BankingService(Database database, AccountRepository accounts) {
        this(database, accounts, new FraudDetectionService(database), TransactionLimitPolicy.configured());
    }

    public BankingService(Database database, AccountRepository accounts, FraudDetectionService fraud) {
        this(database, accounts, fraud, TransactionLimitPolicy.configured());
    }

    public BankingService(Database database, AccountRepository accounts, FraudDetectionService fraud,
                          TransactionLimitPolicy limits) {
        this.database = java.util.Objects.requireNonNull(database);
        this.accounts = java.util.Objects.requireNonNull(accounts);
        this.transactions = new TransactionDao();
        this.pins = new PinService(database, null);
        this.fraud = java.util.Objects.requireNonNull(fraud);
        this.limits = java.util.Objects.requireNonNull(limits);
    }

    public BankAccount createAccount(String owner, AccountType type, BigDecimal openingBalance, UserPrincipal actor) {
        return createAccount(owner, type, openingBalance, actor, null);
    }

    public BankAccount createAccount(String owner, AccountType type, BigDecimal openingBalance, UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to open a bank account.");
        if (actor.role() == Role.CUSTOMER && !pins.hasPin(actor))
            throw new ValidationException("Set a Transaction PIN before opening your first account.");
        Audit audit = new Audit(null, null);
        String normalizedOwner = owner == null ? null : owner.trim().toLowerCase(java.util.Locale.ROOT);
        BigDecimal normalizedOpening = normalizeScale(openingBalance);
        OperationResult<BankAccount> result = process(TransactionType.OPEN_ACCOUNT, normalizedOpening, actor, audit, new long[0], idempotencyKey, connection -> {
            validateAccountCreationInputs(connection, normalizedOwner, type, openingBalance, normalizedOpening, actor);
            long number = accounts.insert(connection, normalizedOwner, type, normalizedOpening);
            audit.destination = number;
            audit.details = "TYPE:" + type.name() + " | BAL:0.00->" + normalizedOpening.toPlainString();
            return accounts.find(connection, number, false);
        }, null);
        if (result.value() != null) return result.value();
        if (result.transaction() != null && result.transaction().destinationAccount() != null) {
            return getAccount(result.transaction().destinationAccount(), actor);
        }
        throw new BankException("Could not retrieve the opened account.");
    }

    private void validateAccountCreationInputs(Connection connection, String normalizedOwner, AccountType type,
                                               BigDecimal rawOpening, BigDecimal normalizedOpening, UserPrincipal actor) throws SQLException {
        if (type == null) throw new ValidationException("Account type is required.");
        requireAmount(rawOpening, type == AccountType.CURRENT);
        if (type == AccountType.SAVINGS && normalizedOpening.compareTo(SavingsAccount.MINIMUM_BALANCE) < 0)
            throw new ValidationException("Savings accounts require an opening balance of at least 500.00.");
        if (normalizedOwner == null || normalizedOwner.isBlank()) throw new ValidationException("Account owner is required.");
        requireAccountCreationAccess(normalizedOwner, actor);
        if (!accounts.userExists(connection, normalizedOwner)) throw new ValidationException("No registered user named '" + normalizedOwner + "'.");
        List<BankAccount> existingAccounts = accounts.list(connection, normalizedOwner);
        if (existingAccounts.size() >= 2) {
            throw new ValidationException("Customer already has the maximum allowed two bank accounts (one Savings and one Current). Further account creation is restricted.");
        }
        for (BankAccount existing : existingAccounts) {
            if (existing.type() == type) {
                String typeLabel = type == AccountType.SAVINGS ? "Savings" : "Current";
                throw new ValidationException("Customer already has a " + typeLabel + " Account. A customer cannot create two " + typeLabel + " Accounts under the same Customer ID.");
            }
        }
    }

    public TransactionRecord deposit(long accountNumber, BigDecimal amount, UserPrincipal actor) {
        return deposit(accountNumber, amount, actor, null);
    }

    public TransactionRecord deposit(long accountNumber, BigDecimal amount, UserPrincipal actor, String idempotencyKey) {
        return deposit(accountNumber, amount, actor, idempotencyKey, null);
    }

    TransactionRecord deposit(long accountNumber, BigDecimal amount, UserPrincipal actor, String idempotencyKey,
                              AtomicMutation mutation) {
        Audit audit = new Audit(null, accountNumber);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.DEPOSIT, normalizedAmount, actor, audit, new long[]{accountNumber}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            BankAccount account = lockAccount(connection, accountNumber, actor);
            requireOwner(account, actor);
            requireActive(account);
            BigDecimal before = account.balance();
            BigDecimal next = before.add(normalizedAmount);
            requireBalanceLimit(next);
            accounts.updateBalance(connection, accountNumber, next);
            audit.details = "BAL:" + before.toPlainString() + "->" + next.toPlainString();
            return null;
        }, mutation).transaction();
    }

    public TransactionRecord withdraw(long accountNumber, BigDecimal amount, UserPrincipal actor) {
        return withdraw(accountNumber, amount, actor, null);
    }

    public TransactionRecord withdraw(long accountNumber, BigDecimal amount, UserPrincipal actor, String idempotencyKey) {
        return withdraw(accountNumber, amount, actor, idempotencyKey, null);
    }

    TransactionRecord withdraw(long accountNumber, BigDecimal amount, UserPrincipal actor, String idempotencyKey,
                               AtomicMutation mutation) {
        Audit audit = new Audit(accountNumber, null);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.WITHDRAW, normalizedAmount, actor, audit, new long[]{accountNumber}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            BankAccount account = lockAccount(connection, accountNumber, actor);
            requireOwner(account, actor);
            requireActive(account);
            BigDecimal before = account.balance();
            if (!account.canWithdraw(normalizedAmount))
                throw new InsufficientFundsException("Withdrawal would take the balance below the account minimum of " + account.minimumBalance() + ".");
            BigDecimal next = before.subtract(normalizedAmount);
            accounts.updateBalance(connection, accountNumber, next);
            audit.details = "BAL:" + before.toPlainString() + "->" + next.toPlainString();
            return null;
        }, mutation).transaction();
    }

    public TransactionRecord transfer(long from, long to, BigDecimal amount, UserPrincipal actor) {
        return transfer(from, to, amount, actor, null);
    }

    public TransactionRecord transfer(long from, long to, BigDecimal amount, UserPrincipal actor, String idempotencyKey) {
        return transfer(from, to, amount, actor, idempotencyKey, null);
    }

    TransactionRecord transfer(long from, long to, BigDecimal amount, UserPrincipal actor, String idempotencyKey,
                               AtomicMutation mutation) {
        Audit audit = new Audit(from, to);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.TRANSFER, normalizedAmount, actor, audit, new long[]{from, to}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            if (from == to) throw new ValidationException("Choose two different accounts for a transfer.");
            BankAccount first = lockAccount(connection, Math.min(from, to), actor);
            BankAccount second = lockAccount(connection, Math.max(from, to), actor);
            BankAccount source = from < to ? first : second;
            BankAccount destination = from < to ? second : first;
            requireOwner(source, actor);
            requireActive(source);
            if (destination.status() != AccountStatus.ACTIVE) {
                if (actor.role() == Role.ADMIN)
                    throw new ValidationException("Account " + to + " is " + destination.status().name().toLowerCase() + ".");
                throw new ValidationException("Account " + to + " cannot receive transfers.");
            }
            if (!source.canWithdraw(normalizedAmount))
                throw new InsufficientFundsException("Transfer would take the source balance below the account minimum of " + source.minimumBalance() + ".");
            BigDecimal sourceBefore = source.balance();
            BigDecimal sourceAfter = sourceBefore.subtract(normalizedAmount);
            BigDecimal destBefore = destination.balance();
            BigDecimal destinationBalance = destBefore.add(normalizedAmount);
            requireBalanceLimit(destinationBalance);
            accounts.updateBalance(connection, from, sourceAfter);
            accounts.updateBalance(connection, to, destinationBalance);
            enforceBeneficiaryTransferLimit(connection, actor, to, normalizedAmount);
            audit.details = "SRC:" + sourceBefore.toPlainString() + "->" + sourceAfter.toPlainString() +
                    ",DST:" + destBefore.toPlainString() + "->" + destinationBalance.toPlainString();
            return null;
        }, mutation).transaction();
    }

    /** Accrues interest on all ACTIVE savings accounts atomically per account. */
    public List<TransactionRecord> accrueSavingsInterest(BigDecimal annualRatePercent, UserPrincipal actor) {
        requireAdmin(actor);
        if (annualRatePercent == null || annualRatePercent.compareTo(BigDecimal.ZERO) <= 0 ||
                annualRatePercent.compareTo(new BigDecimal("100.00")) > 0)
            throw new ValidationException("Annual interest rate must be between 0.01 and 100.00 percent.");
        List<BankAccount> allAccounts = accounts(actor);
        List<TransactionRecord> posted = new ArrayList<>();
        for (BankAccount acct : allAccounts) {
            if (acct.type() == AccountType.SAVINGS && acct.status() == AccountStatus.ACTIVE) {
                BigDecimal interest = acct.balance()
                        .multiply(annualRatePercent)
                        .divide(new BigDecimal("100.00"), 2, java.math.RoundingMode.HALF_EVEN);
                if (interest.compareTo(ZERO) > 0) {
                    posted.add(deposit(acct.accountNumber(), interest, actor));
                }
            }
        }
        return List.copyOf(posted);
    }

    private void enforceBeneficiaryTransferLimit(Connection connection, UserPrincipal actor, long recipient,
                                                 BigDecimal amount) throws SQLException {
        if (actor == null || actor.role() != Role.CUSTOMER) return;
        BigDecimal dailyLimit;
        try (var statement = connection.prepareStatement(
                "SELECT daily_limit FROM beneficiary WHERE owner_username=? AND account_no=? AND is_active=TRUE FOR UPDATE")) {
            statement.setString(1, actor.username()); statement.setLong(2, recipient);
            try (var row = statement.executeQuery()) {
                if (!row.next()) {
                    try (var inactive = connection.prepareStatement(
                            "SELECT 1 FROM beneficiary WHERE owner_username=? AND account_no=?")) {
                        inactive.setString(1, actor.username()); inactive.setLong(2, recipient);
                        try (var match = inactive.executeQuery()) {
                            if (match.next()) throw new ValidationException("This beneficiary is inactive.");
                        }
                    }
                    return;
                }
                dailyLimit = row.getBigDecimal(1);
            }
        }
        BigDecimal sentToday;
        try (var statement = connection.prepareStatement(
                "SELECT COALESCE(SUM(amount),0) FROM bank_transaction WHERE actor_username=? AND destination_account=? " +
                        "AND transaction_type='TRANSFER' AND status='SUCCESS' AND created_at>=CURRENT_DATE")) {
            statement.setString(1, actor.username()); statement.setLong(2, recipient);
            try (var row = statement.executeQuery()) { row.next(); sentToday = row.getBigDecimal(1); }
        }
        if (sentToday.add(amount).compareTo(dailyLimit) > 0)
            throw new ValidationException("Transfer exceeds this beneficiary's remaining daily limit of " + dailyLimit.subtract(sentToday).max(ZERO) + ".");
        try (var statement = connection.prepareStatement(
                "UPDATE beneficiary SET last_used_at=CURRENT_TIMESTAMP WHERE owner_username=? AND account_no=?")) {
            statement.setString(1, actor.username()); statement.setLong(2, recipient); statement.executeUpdate();
        }
    }

    private BigDecimal normalizeScale(BigDecimal amount) {
        if (amount == null) return null;
        if (amount.scale() > 2 && amount.stripTrailingZeros().scale() > 2) return amount;
        return amount.setScale(2, java.math.RoundingMode.HALF_EVEN);
    }

    public TransactionRecord changeStatus(long accountNumber, AccountStatus status, UserPrincipal actor) {
        Audit audit = new Audit(accountNumber, null);
        return process(TransactionType.STATUS_CHANGE, ZERO, actor, audit, new long[]{accountNumber}, connection -> {
            requireAdmin(actor);
            if (status == null) throw new ValidationException("Account status is required.");
            BankAccount account = lockAccount(connection, accountNumber, actor);
            audit.details = account.status() + " -> " + status;
            accounts.updateStatus(connection, accountNumber, status);
            return null;
        }).transaction();
    }

    /** Reverses one successful deposit, withdrawal, or transfer. The administrator action is auditable and atomic. */
    public TransactionRecord reverseTransaction(String originalId, UserPrincipal actor) {
        requireAdmin(actor);
        if (originalId == null || originalId.isBlank()) throw new ValidationException("Transaction ID is required.");
        TransactionRecord original;
        try (Connection connection = database.connection()) { original = transactions.find(connection, originalId.trim()); }
        catch (SQLException e) { throw new BankException("Could not inspect the transaction to reverse.", e); }
        if (original == null) throw new ValidationException("No transaction found with that ID.");
        if (original.status() != TransactionStatus.SUCCESS || !List.of(TransactionType.DEPOSIT, TransactionType.WITHDRAW, TransactionType.TRANSFER).contains(original.type()))
            throw new ValidationException("Only successful deposits, withdrawals, and transfers can be reversed.");

        Long source = switch (original.type()) {
            case DEPOSIT -> original.destinationAccount();
            case WITHDRAW -> null;
            case TRANSFER -> original.destinationAccount();
            default -> null;
        };
        Long destination = switch (original.type()) {
            case DEPOSIT -> null;
            case WITHDRAW -> original.sourceAccount();
            case TRANSFER -> original.sourceAccount();
            default -> null;
        };
        Audit audit = new Audit(source, destination);
        audit.details = "REVERSAL:" + original.id();
        long[] locked = java.util.stream.Stream.of(source, destination).filter(java.util.Objects::nonNull)
                .mapToLong(Long::longValue).toArray();
        return process(TransactionType.REVERSAL, original.amount(), actor, audit, locked, connection -> {
            requireAdmin(actor);
            TransactionRecord lockedOriginal = transactions.findForUpdate(connection, original.id());
            if (lockedOriginal == null || lockedOriginal.status() != TransactionStatus.SUCCESS || lockedOriginal.type() != original.type())
                throw new ValidationException("Only a successful financial transaction can be reversed.");
            if (transactions.hasSuccessfulReversal(connection, lockedOriginal.id()))
                throw new ValidationException("This transaction has already been reversed.");
            BankAccount sourceAccount;
            BankAccount destinationAccount;
            if (source != null && destination != null && source > destination) {
                destinationAccount = lockAccount(connection, destination, actor);
                sourceAccount = lockAccount(connection, source, actor);
            } else {
                sourceAccount = source == null ? null : lockAccount(connection, source, actor);
                destinationAccount = destination == null ? null : lockAccount(connection, destination, actor);
            }
            if (source != null && sourceAccount == null) throw accountNotFound(source, actor);
            if (destination != null && destinationAccount == null) throw accountNotFound(destination, actor);
            if (sourceAccount != null) {
                requireActive(sourceAccount);
                if (!sourceAccount.canWithdraw(lockedOriginal.amount()))
                    throw new InsufficientFundsException("The account no longer has enough available balance to reverse this transaction.");
                accounts.updateBalance(connection, source, sourceAccount.balance().subtract(lockedOriginal.amount()));
            }
            if (destinationAccount != null) {
                BigDecimal next = destinationAccount.balance().add(lockedOriginal.amount());
                requireBalanceLimit(next);
                accounts.updateBalance(connection, destination, next);
            }
            return null;
        }).transaction();
    }

    public BankAccount getAccount(long accountNumber, UserPrincipal actor) {
        try (Connection connection = database.connection()) {
            BankAccount account = accounts.find(connection, accountNumber, false);
            if (account == null) throw accountNotFound(accountNumber, actor);
            requireOwner(account, actor);
            return account;
        } catch (SQLException e) { throw new BankException("Could not read account details.", e); }
    }

    public List<BankAccount> accounts(UserPrincipal actor) {
        try (Connection connection = database.connection()) {
            return accounts.list(connection, actor.role() == Role.ADMIN ? null : actor.username());
        } catch (SQLException e) { throw new BankException("Could not list accounts.", e); }
    }

    public List<TransactionRecord> statement(Long accountNumber, LocalDate from, LocalDate through,
                                             TransactionStatus status, UserPrincipal actor) {
        if (from != null && through != null && from.isAfter(through))
            throw new ValidationException("Start date must be on or before end date.");
        if (actor.role() == Role.CUSTOMER && accountNumber != null) getAccount(accountNumber, actor);
        try (Connection connection = database.connection()) {
            return transactions.statement(connection, accountNumber, from, through, status,
                    actor.role() == Role.ADMIN ? null : actor.username());
        } catch (SQLException e) { throw new BankException("Could not retrieve transaction history.", e); }
    }

    public TransactionPage statementPage(Long accountNumber, LocalDate from, LocalDate through,
                                         TransactionStatus status, int page, int pageSize, UserPrincipal actor) {
        if (from != null && through != null && from.isAfter(through))
            throw new ValidationException("Start date must be on or before end date.");
        if (page < 0) throw new ValidationException("Page number cannot be negative.");
        if (pageSize < 1 || pageSize > 100) throw new ValidationException("Page size must be between 1 and 100.");
        if (actor.role() == Role.CUSTOMER && accountNumber != null) getAccount(accountNumber, actor);
        try (Connection connection = database.connection()) {
            return transactions.statementPage(connection, accountNumber, from, through, status,
                    actor.role() == Role.ADMIN ? null : actor.username(), page, pageSize);
        } catch (SQLException e) { throw new BankException("Could not retrieve the requested transaction page.", e); }
    }

    public StatementSnapshot statementSnapshot(Long accountNumber, LocalDate from, LocalDate through,
                                               TransactionStatus status, UserPrincipal actor) {
        if (from != null && through != null && from.isAfter(through))
            throw new ValidationException("Start date must be on or before end date.");
        String owner = actor.role() == Role.ADMIN ? null : actor.username();
        List<ReentrantLock> held = new ArrayList<>();
        if (accountNumber != null) acquireLocalLocks(new long[]{accountNumber}, held);
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                List<BankAccount> visibleAccounts;
                if (accountNumber == null) visibleAccounts = accounts.list(connection, owner);
                else {
                    BankAccount selected = accounts.find(connection, accountNumber, false);
                    if (selected == null) throw accountNotFound(accountNumber, actor);
                    requireOwner(selected, actor);
                    visibleAccounts = List.of(selected);
                }
                List<TransactionRecord> records = transactions.statement(connection, accountNumber, from, through, status, owner);
                List<AccountStatementBalance> summaries = new ArrayList<>();
                Map<Long, List<TransactionRecord>> ledgers = new HashMap<>();
                Instant start = from == null ? null : from.atStartOfDay(ZoneId.systemDefault()).toInstant();
                for (BankAccount visible : visibleAccounts) {
                    List<TransactionRecord> ledgerRows = transactions.ledger(connection, visible.accountNumber(), through);
                    ledgers.put(visible.accountNumber(), ledgerRows);
                    BigDecimal opening = ZERO;
                    BigDecimal closing = ZERO;
                    for (TransactionRecord transaction : ledgerRows) {
                        if (start != null && transaction.createdAt().isBefore(start)) opening = applyToBalance(opening, transaction, visible.accountNumber());
                        closing = applyToBalance(closing, transaction, visible.accountNumber());
                    }
                    summaries.add(new AccountStatementBalance(visible.accountNumber(), opening, closing));
                }
                Map<String, BigDecimal> running = new HashMap<>();
                if (accountNumber != null) {
                    Map<String, TransactionRecord> events = new HashMap<>();
                    for (TransactionRecord transaction : ledgers.getOrDefault(accountNumber, List.of())) events.put(transaction.id(), transaction);
                    for (TransactionRecord transaction : records) {
                        if (touches(transaction, accountNumber)) events.put(transaction.id(), transaction);
                    }
                    java.util.Set<String> selectedIds = new java.util.HashSet<>();
                    records.forEach(transaction -> selectedIds.add(transaction.id()));
                    BigDecimal balance = ZERO;
                    for (TransactionRecord transaction : events.values().stream()
                            .sorted(Comparator.comparing(TransactionRecord::createdAt).thenComparing(TransactionRecord::id)).toList()) {
                        if (transaction.status() == TransactionStatus.SUCCESS)
                            balance = applyToBalance(balance, transaction, accountNumber);
                        if (selectedIds.contains(transaction.id())) running.put(transaction.id(), balance);
                    }
                }
                connection.commit();
                return new StatementSnapshot(records, summaries, running);
            } catch (RuntimeException | SQLException e) {
                rollback(connection);
                throw e;
            }
        } catch (SQLException e) {
            throw new BankException("Could not retrieve statement balances.", e);
        } finally {
            releaseLocalLocks(held);
        }
    }

    private BigDecimal applyToBalance(BigDecimal balance, TransactionRecord transaction, long accountNumber) {
        if (transaction.status() != TransactionStatus.SUCCESS) return balance;
        return switch (transaction.type()) {
            case OPEN_ACCOUNT, DEPOSIT -> accountMatches(transaction.destinationAccount(), accountNumber)
                    ? balance.add(transaction.amount()) : balance;
            case WITHDRAW -> accountMatches(transaction.sourceAccount(), accountNumber)
                    ? balance.subtract(transaction.amount()) : balance;
            case TRANSFER -> accountMatches(transaction.sourceAccount(), accountNumber)
                    ? balance.subtract(transaction.amount())
                    : accountMatches(transaction.destinationAccount(), accountNumber) ? balance.add(transaction.amount()) : balance;
            case REVERSAL -> accountMatches(transaction.sourceAccount(), accountNumber)
                    ? balance.subtract(transaction.amount())
                    : accountMatches(transaction.destinationAccount(), accountNumber) ? balance.add(transaction.amount()) : balance;
            default -> balance;
        };
    }

    private boolean accountMatches(Long number, long expected) { return number != null && number == expected; }
    private boolean touches(TransactionRecord transaction, long accountNumber) {
        return accountMatches(transaction.sourceAccount(), accountNumber) || accountMatches(transaction.destinationAccount(), accountNumber);
    }

    public TransactionRecord findTransaction(String id, UserPrincipal actor) {
        try (Connection connection = database.connection()) {
            TransactionRecord transaction = transactions.find(connection, id);
            if (transaction == null) throw new ValidationException("No transaction found with that ID.");
            if (actor.role() == Role.CUSTOMER && !transaction.actorUsername().equals(actor.username())) {
                boolean successfulAccountTransaction = transaction.status() == TransactionStatus.SUCCESS &&
                        (accounts.owns(connection, transaction.sourceAccount(), actor.username()) ||
                                accounts.owns(connection, transaction.destinationAccount(), actor.username()));
                if (!successfulAccountTransaction) throw new ValidationException("No transaction found with that ID.");
            }
            return transaction;
        } catch (SQLException e) { throw new BankException("Could not search transaction history.", e); }
    }

    public Map<TransactionStatus, Long> transactionCounts(LocalDate date, UserPrincipal actor) {
        requireAdmin(actor);
        try (Connection connection = database.connection()) { return transactions.counts(connection, date); }
        catch (SQLException e) { throw new BankException("Could not generate the transaction report.", e); }
    }

    public Map<TransactionStatus, Long> transactionCounts(LocalDate from, LocalDate through, UserPrincipal actor) {
        requireAdmin(actor);
        if (from == null || through == null || from.isAfter(through))
            throw new ValidationException("Choose a valid report date range.");
        try (Connection connection = database.connection()) { return transactions.countsBetween(connection, from, through, null); }
        catch (SQLException e) { throw new BankException("Could not generate the transaction report.", e); }
    }

    public MonitoringSnapshot monitoring(UserPrincipal actor) {
        requireAdmin(actor);
        try (Connection connection = database.connection()) {
            List<ActiveOperation> active = monitor.activeOperations();
            return new MonitoringSnapshot(active.size(), monitor.activeThreads(), active,
                    transactions.allStatusCounts(connection), transactions.allTypeCounts(connection),
                    transactions.recent(connection, 50), fraud.recentAlerts(100), monitor.performance());
        } catch (SQLException e) { throw new BankException("Could not retrieve live transaction monitoring.", e); }
    }

    public MonitoringSnapshot monitoring(String ruleCode, FraudAlertStatus status, String query,
                                         LocalDate from, LocalDate through, UserPrincipal actor) {
        requireAdmin(actor);
        if (from != null && through != null && from.isAfter(through))
            throw new ValidationException("Start date must be on or before end date.");
        MonitoringSnapshot snapshot = monitoring(actor);
        return new MonitoringSnapshot(snapshot.activeCount(), snapshot.activeThreads(), snapshot.activeOperations(),
                snapshot.statusCounts(), snapshot.typeCounts(), snapshot.recentTransactions(),
                fraud.searchAlerts(ruleCode, status, query, from, through, 200), snapshot.performance());
    }

    public List<FraudAlert> searchFraudAlerts(String ruleCode, FraudAlertStatus status, String query,
                                              LocalDate from, LocalDate through, UserPrincipal actor) {
        requireAdmin(actor);
        if (from != null && through != null && from.isAfter(through))
            throw new ValidationException("Start date must be on or before end date.");
        return fraud.searchAlerts(ruleCode, status, query, from, through, 500);
    }

    public FraudAnalyticsSnapshot fraudAnalytics(UserPrincipal actor) {
        requireAdmin(actor);
        return fraud.analytics();
    }

    public FraudAlert reviewFraudAlert(String id, FraudAlertStatus status, String notes, UserPrincipal actor) {
        requireAdmin(actor);
        if (id == null || id.isBlank()) throw new ValidationException("Fraud alert ID is required.");
        if (status == null || status == FraudAlertStatus.NEW)
            throw new ValidationException("Choose REVIEWED, DISMISSED, or ESCALATED.");
        String note = notes == null || notes.isBlank() ? null : notes.trim();
        if (note != null && note.length() > 500) throw new ValidationException("Review notes must be 500 characters or fewer.");
        return fraud.review(id.trim(), status, actor.username(), note);
    }

    public List<FraudRuleConfig> fraudRules(UserPrincipal actor) {
        requireAdmin(actor);
        return fraud.rules();
    }

    public FraudRuleConfig updateFraudRule(String ruleCode, boolean enabled, int weight, UserPrincipal actor) {
        requireAdmin(actor);
        if (ruleCode == null || ruleCode.isBlank()) throw new ValidationException("Choose a fraud rule.");
        return fraud.updateRule(ruleCode.trim(), enabled, weight, actor.username());
    }

    public AnalyticsSnapshot analytics(int days, UserPrincipal actor) {
        if (days < 1 || days > 90) throw new ValidationException("Analytics range must be between 1 and 90 days.");
        LocalDate through = LocalDate.now();
        LocalDate from = through.minusDays(days - 1L);
        String owner = actor.role() == Role.ADMIN ? null : actor.username();
        try (Connection connection = database.connection()) {
            return new AnalyticsSnapshot(from, through, transactions.countsBetween(connection, from, through, owner),
                    transactions.dailyMetrics(connection, from, through, owner), accounts.metrics(connection, owner));
        } catch (SQLException e) { throw new BankException("Could not generate transaction analytics.", e); }
    }

    public ReconciliationReport reconcile(UserPrincipal actor) {
        requireAdmin(actor);
        try (Connection connection = database.connection()) {
            return ledger.reconcile(connection);
        } catch (SQLException e) { throw new BankException("Could not reconcile account balances with the ledger.", e); }
    }

    public TransactionLimitPolicy transactionLimits() { return limits; }

    private <T> OperationResult<T> process(TransactionType type, BigDecimal amount, UserPrincipal actor,
                                            Audit audit, long[] lockedAccounts, SqlOperation<T> operation) {
        return process(type, amount, actor, audit, lockedAccounts, null, operation);
    }

    private <T> OperationResult<T> process(TransactionType type, BigDecimal amount, UserPrincipal actor,
                                            Audit audit, long[] lockedAccounts, String requestedIdempotencyKey,
                                            SqlOperation<T> operation) {
        return process(type, amount, actor, audit, lockedAccounts, requestedIdempotencyKey, operation, null);
    }

    private <T> OperationResult<T> process(TransactionType type, BigDecimal amount, UserPrincipal actor,
                                            Audit audit, long[] lockedAccounts, String requestedIdempotencyKey,
                                            SqlOperation<T> operation, AtomicMutation mutation) {
        String id = UUID.randomUUID().toString();
        BigDecimal loggedAmount = amount == null ? ZERO : amount;
        String idempotencyKey = normalizeIdempotencyKey(requestedIdempotencyKey);
        String fingerprint = idempotencyKey == null ? null : fingerprint(type, loggedAmount, audit, actor);
        monitor.begin(id, type, audit.source, audit.destination, loggedAmount);
        boolean succeeded = false;
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                List<ReentrantLock> held = new ArrayList<>();
                try {
                    acquireLocalLocks(lockedAccounts, held);
                } catch (BankException e) {
                    releaseLocalLocks(held);
                    saveFailure(id, type, loggedAmount, actor, audit, e.getMessage(), idempotencyKey, fingerprint);
                    throw e;
                }
                try (Connection connection = database.connection()) {
                    long databaseStarted = System.nanoTime();
                    boolean databaseResponseRecorded = false;
                    connection.setAutoCommit(false);
                    try {
                        if (idempotencyKey != null) {
                            monitor.status(id, "CHECKING_IDEMPOTENCY");
                            TransactionDao.IdempotentRecord existing = transactions.findByIdempotencyKey(connection, idempotencyKey);
                            if (existing != null) {
                                rollback(connection);
                                OperationResult<T> result = replay(existing, fingerprint);
                                monitor.recordDatabaseResponse(System.nanoTime() - databaseStarted);
                                succeeded = true;
                                return result;
                            }
                        }
                        monitor.status(id, "PROCESSING");
                        enforceTransactionLimits(connection, type, loggedAmount, actor);
                        T value = operation.execute(connection);
                        monitor.status(id, "COMMITTING");
                        TransactionRecord record = new TransactionRecord(id, type, audit.source, audit.destination,
                                loggedAmount, TransactionStatus.SUCCESS, null, audit.details, actor.username(), Instant.now());
                        transactions.insert(connection, record, idempotencyKey, fingerprint);
                        ledger.post(connection, record);
                        if (mutation != null) mutation.apply(connection, id);
                        connection.commit();
                        monitor.recordDatabaseResponse(System.nanoTime() - databaseStarted);
                        databaseResponseRecorded = true;
                        succeeded = true;
                        fraud.inspect(record);
                        return new OperationResult<>(value, record);
                    } catch (IdempotencyConflictException e) {
                        if (!databaseResponseRecorded) monitor.recordDatabaseResponse(System.nanoTime() - databaseStarted);
                        rollback(connection);
                        throw e;
                    } catch (BankException e) {
                        if (!databaseResponseRecorded) monitor.recordDatabaseResponse(System.nanoTime() - databaseStarted);
                        rollback(connection);
                        if (idempotencyKey != null) {
                            TransactionDao.IdempotentRecord existing = findIdempotent(idempotencyKey);
                            if (existing != null) {
                                OperationResult<T> result = replay(existing, fingerprint);
                                succeeded = true;
                                return result;
                            }
                        }
                        saveFailure(id, type, loggedAmount, actor, audit, e.getMessage(), idempotencyKey, fingerprint);
                        throw e;
                    } catch (SQLException e) {
                        if (!databaseResponseRecorded) monitor.recordDatabaseResponse(System.nanoTime() - databaseStarted);
                        rollback(connection);
                        if (e.getErrorCode() == 50200 && attempt == 0) continue;
                        if (idempotencyKey != null && isUniqueConstraint(e)) {
                            TransactionDao.IdempotentRecord existing = findIdempotent(idempotencyKey);
                            if (existing != null) return replay(existing, fingerprint);
                        }
                        saveFailure(id, type, loggedAmount, actor, audit, "Database error.", idempotencyKey, fingerprint);
                        throw new BankException("Transaction failed because of a database error.", e);
                    }
                } catch (SQLException e) {
                    if (e.getErrorCode() == 50200 && attempt == 0) continue;
                    saveFailure(id, type, loggedAmount, actor, audit, "Database unavailable.", idempotencyKey, fingerprint);
                    throw new BankException("Transaction failed because the database is unavailable.", e);
                } finally { releaseLocalLocks(held); }
            }
            throw new BankException("Transaction could not obtain an account lock.");
        } finally {
            monitor.finish(id, succeeded);
        }
    }

    private void enforceTransactionLimits(Connection connection, TransactionType type, BigDecimal amount,
                                          UserPrincipal actor) throws SQLException {
        if (type != TransactionType.DEPOSIT && type != TransactionType.WITHDRAW && type != TransactionType.TRANSFER) return;
        if (amount.compareTo(limits.maximumPerTransaction()) > 0)
            throw new ValidationException("This operation exceeds the per-transaction limit of " +
                    limits.maximumPerTransaction().toPlainString() + ".");

        try (var lock = connection.prepareStatement("SELECT username FROM app_user WHERE username=? FOR UPDATE")) {
            lock.setString(1, actor.username());
            try (var row = lock.executeQuery()) {
                if (!row.next()) throw new AuthorizationException("The signed-in account is no longer active.");
            }
        }

        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.time.Instant start = today.atStartOfDay(zone).toInstant();
        java.time.Instant end = today.plusDays(1).atStartOfDay(zone).toInstant();
        BigDecimal used;
        try (var query = connection.prepareStatement(
                "SELECT COALESCE(SUM(amount),0) FROM bank_transaction WHERE actor_username=? AND status='SUCCESS' " +
                        "AND transaction_type IN ('DEPOSIT','WITHDRAW','TRANSFER') AND created_at>=? AND created_at<?")) {
            query.setString(1, actor.username());
            query.setTimestamp(2, java.sql.Timestamp.from(start));
            query.setTimestamp(3, java.sql.Timestamp.from(end));
            try (var row = query.executeQuery()) { row.next(); used = row.getBigDecimal(1); }
        }
        if (used.add(amount).compareTo(limits.maximumPerDay()) > 0)
            throw new ValidationException("This operation would exceed today's transaction limit of " +
                    limits.maximumPerDay().toPlainString() + ".");
    }

    private void saveFailure(String id, TransactionType type, BigDecimal amount, UserPrincipal actor, Audit audit,
                             String reason, String idempotencyKey, String fingerprint) {
        monitor.status(id, "RECORDING_FAILURE");
        try (Connection connection = database.connection()) {
            TransactionRecord record = new TransactionRecord(id, type, audit.source, audit.destination, amount,
                    TransactionStatus.FAILED, truncate(reason), audit.details, actor.username(), Instant.now());
            transactions.insert(connection, record, idempotencyKey, fingerprint);
            fraud.inspect(record);
        } catch (SQLException e) {
            if (idempotencyKey == null || !isUniqueConstraint(e)) LOG.log(Level.SEVERE, "Could not persist failed transaction " + id, e);
        }
    }

    private TransactionDao.IdempotentRecord findIdempotent(String key) {
        try (Connection connection = database.connection()) { return transactions.findByIdempotencyKey(connection, key); }
        catch (SQLException e) { throw new BankException("Could not retrieve the idempotent transaction result.", e); }
    }

    private <T> OperationResult<T> replay(TransactionDao.IdempotentRecord existing, String fingerprint) {
        if (!java.util.Objects.equals(existing.requestFingerprint(), fingerprint))
            throw new IdempotencyConflictException("This idempotency key has already been used for a different request.");
        TransactionRecord transaction = existing.transaction();
        if (transaction.status() == TransactionStatus.FAILED)
            throw new IdempotencyConflictException("This request was already processed and failed: " + transaction.failureReason());
        return new OperationResult<>(null, transaction);
    }

    private String normalizeIdempotencyKey(String key) {
        if (key == null) return null;
        String value = key.trim();
        if (!value.matches("[A-Za-z0-9._:-]{8,128}"))
            throw new ValidationException("Idempotency key must contain 8 to 128 letters, digits, dots, underscores, colons, or dashes.");
        return value;
    }

    private String fingerprint(TransactionType type, BigDecimal amount, Audit audit, UserPrincipal actor) {
        String canonical = type.name() + "|" + actor.username() + "|" + audit.source + "|" + audit.destination + "|" + amount.stripTrailingZeros().toPlainString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is unavailable.", e); }
    }

    private boolean isUniqueConstraint(SQLException error) {
        for (SQLException current = error; current != null; current = current.getNextException())
            if ("23505".equals(current.getSQLState())) return true;
        return false;
    }

    private void acquireLocalLocks(long[] accountNumbers, List<ReentrantLock> held) {
        TreeSet<Integer> stripes = new TreeSet<>();
        for (long number : accountNumbers) stripes.add(Math.floorMod(Long.hashCode(number), ACCOUNT_LOCKS.length));
        try {
            for (int stripe : stripes) {
                ReentrantLock lock = ACCOUNT_LOCKS[stripe];
                long waitStarted = System.nanoTime();
                boolean acquired;
                try { acquired = lock.tryLock(10, TimeUnit.SECONDS); }
                finally { monitor.recordLockWait(System.nanoTime() - waitStarted); }
                if (!acquired) throw new BankException("Could not obtain account lock within 10 seconds.");
                held.add(lock);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BankException("Waiting for an account lock was interrupted.", e);
        }
    }

    private void releaseLocalLocks(List<ReentrantLock> held) {
        for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
    }

    private BankAccount lockAccount(Connection connection, long number, UserPrincipal actor) throws SQLException {
        long waitStarted = System.nanoTime();
        try {
            BankAccount account = accounts.find(connection, number, true);
            if (account == null) throw accountNotFound(number, actor);
            return account;
        } finally { monitor.recordAccountLockAcquisition(System.nanoTime() - waitStarted); }
    }

    private void requireAccountCreationAccess(String owner, UserPrincipal actor) {
        if (actor.role() != Role.ADMIN && !owner.equals(actor.username()))
            throw new AuthorizationException("Customers can only open accounts for themselves.");
    }

    private void requireOwner(BankAccount account, UserPrincipal actor) {
        if (actor.role() != Role.ADMIN && !account.ownerUsername().equals(actor.username()))
            throw accountNotFound(account.accountNumber(), actor);
    }

    private ValidationException accountNotFound(long number, UserPrincipal actor) {
        return new ValidationException("Account " + number + " not found.");
    }

    private void requireAdmin(UserPrincipal actor) {
        if (actor.role() != Role.ADMIN) throw new AuthorizationException("This action requires administrator access.");
    }

    private void requireActive(BankAccount account) {
        if (account.status() != AccountStatus.ACTIVE)
            throw new ValidationException("Account " + account.accountNumber() + " is " + account.status().name().toLowerCase() + ".");
    }

    private void requireAmount(BigDecimal amount, boolean allowZero) {
        if (amount == null) throw new ValidationException("Amount is required.");
        if (amount.scale() > 2 && amount.stripTrailingZeros().scale() > 2)
            throw new ValidationException("Amount can have no more than two decimal places.");
        if (amount.precision() - amount.scale() > 17) throw new ValidationException("Amount is too large.");
        int comparison = amount.compareTo(BigDecimal.ZERO);
        if (comparison < 0 || (!allowZero && comparison == 0))
            throw new ValidationException(allowZero ? "Amount cannot be negative." : "Amount must be greater than zero.");
    }

    private void requireBalanceLimit(BigDecimal balance) {
        if (balance.compareTo(MAX_BALANCE) > 0)
            throw new ValidationException("The resulting balance exceeds the account limit of " + MAX_BALANCE + ".");
    }

    private void rollback(Connection connection) {
        try { connection.rollback(); }
        catch (SQLException e) { LOG.log(Level.WARNING, "Could not roll back transaction", e); }
    }

    private String truncate(String value) {
        if (value == null) return "Operation failed.";
        return value.length() <= 500 ? value : value.substring(0, 500);
    }


    public BankAccount createAccountWithPin(String owner, AccountType type, BigDecimal openingBalance,
                                            char[] pin, char[] confirmPin, PinService pinService, UserPrincipal actor) {
        return createAccountWithPin(owner, type, openingBalance, pin, confirmPin, pinService, actor, null);
    }

    public BankAccount createAccountWithPin(String owner, AccountType type, BigDecimal openingBalance,
                                            char[] pin, char[] confirmPin, PinService pinService, UserPrincipal actor,
                                            String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to open a bank account.");
        String normalizedOwner = owner == null ? null : owner.trim().toLowerCase(java.util.Locale.ROOT);
        BigDecimal normalizedOpening = normalizeScale(openingBalance);
        try (Connection connection = database.connection()) {
            validateAccountCreationInputs(connection, normalizedOwner, type, openingBalance, normalizedOpening, actor);
        } catch (SQLException e) {
            throw new BankException("Could not validate account eligibility.", e);
        }
        if (actor.role() == Role.CUSTOMER && pinService != null && !pinService.hasPin(actor)) {
            pinService.setPin(actor, pin, confirmPin);
        } else if (pin != null && pin.length > 0 && pinService != null) {
            pinService.verifyPin(actor, pin);
        }
        return createAccount(owner, type, openingBalance, actor, idempotencyKey);
    }

    public TransactionRecord deposit(long accountNumber, BigDecimal amount, String description,
                                     UserPrincipal actor, String idempotencyKey) {
        return deposit(accountNumber, amount, description, actor, idempotencyKey, null);
    }

    TransactionRecord deposit(long accountNumber, BigDecimal amount, String description,
                              UserPrincipal actor, String idempotencyKey, AtomicMutation mutation) {
        String note = cleanNote(description);
        Audit audit = new Audit(null, accountNumber);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.DEPOSIT, normalizedAmount, actor, audit, new long[]{accountNumber}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            BankAccount account = lockAccount(connection, accountNumber, actor);
            requireOwner(account, actor);
            requireActive(account);
            BigDecimal before = account.balance();
            BigDecimal next = before.add(normalizedAmount);
            requireBalanceLimit(next);
            accounts.updateBalance(connection, accountNumber, next);
            audit.details = note == null ? ("BAL:" + before.toPlainString() + "->" + next.toPlainString())
                    : truncateDetails(note + " | BAL:" + before.toPlainString() + "->" + next.toPlainString());
            return null;
        }, mutation).transaction();
    }

    public TransactionRecord withdraw(long accountNumber, BigDecimal amount, String description,
                                      UserPrincipal actor, String idempotencyKey) {
        return withdraw(accountNumber, amount, description, actor, idempotencyKey, null);
    }

    TransactionRecord withdraw(long accountNumber, BigDecimal amount, String description,
                               UserPrincipal actor, String idempotencyKey, AtomicMutation mutation) {
        String note = cleanNote(description);
        Audit audit = new Audit(accountNumber, null);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.WITHDRAW, normalizedAmount, actor, audit, new long[]{accountNumber}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            BankAccount account = lockAccount(connection, accountNumber, actor);
            requireOwner(account, actor);
            requireActive(account);
            BigDecimal before = account.balance();
            if (!account.canWithdraw(normalizedAmount))
                throw new InsufficientFundsException("Withdrawal would take the balance below the account minimum of " + account.minimumBalance() + ".");
            BigDecimal next = before.subtract(normalizedAmount);
            accounts.updateBalance(connection, accountNumber, next);
            audit.details = note == null ? ("BAL:" + before.toPlainString() + "->" + next.toPlainString())
                    : truncateDetails(note + " | BAL:" + before.toPlainString() + "->" + next.toPlainString());
            return null;
        }, mutation).transaction();
    }

    public TransactionRecord depositWithPin(long accountNumber, BigDecimal amount, String description,
                                            char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey) {
        return depositWithPin(accountNumber, amount, description, pin, pinService, actor, idempotencyKey, null);
    }

    public TransactionRecord depositWithPin(long accountNumber, BigDecimal amount, String description,
                                            char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey,
                                            AtomicMutation mutation) {
        if (pinService == null) throw new IllegalStateException("PinService is required.");
        try {
            pinService.verifyPin(actor, pin);
        } catch (BankException e) {
            saveFailure(UUID.randomUUID().toString(), TransactionType.DEPOSIT,
                    amount == null ? ZERO : normalizeScale(amount), actor,
                    new Audit(null, accountNumber), "PIN verification failed: " + e.getMessage(), null, null);
            throw e;
        }
        return deposit(accountNumber, amount, description, actor, idempotencyKey, mutation);
    }

    public TransactionRecord withdrawWithPin(long accountNumber, BigDecimal amount, String description,
                                             char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey) {
        return withdrawWithPin(accountNumber, amount, description, pin, pinService, actor, idempotencyKey, null);
    }

    public TransactionRecord withdrawWithPin(long accountNumber, BigDecimal amount, String description,
                                             char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey,
                                             AtomicMutation mutation) {
        if (pinService == null) throw new IllegalStateException("PinService is required.");
        try {
            pinService.verifyPin(actor, pin);
        } catch (BankException e) {
            saveFailure(UUID.randomUUID().toString(), TransactionType.WITHDRAW,
                    amount == null ? ZERO : normalizeScale(amount), actor,
                    new Audit(accountNumber, null), "PIN verification failed: " + e.getMessage(), null, null);
            throw e;
        }
        return withdraw(accountNumber, amount, description, actor, idempotencyKey, mutation);
    }

    public TransactionRecord transferWithPin(long from, long to, BigDecimal amount, String description,
                                             char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey) {
        return transferWithPin(from, to, amount, description, pin, pinService, actor, idempotencyKey, null);
    }

    public TransactionRecord transferWithPin(long from, long to, BigDecimal amount, String description,
                                             char[] pin, PinService pinService, UserPrincipal actor, String idempotencyKey,
                                             AtomicMutation mutation) {
        if (pinService == null) throw new IllegalStateException("PinService is required.");
        try {
            pinService.verifyPin(actor, pin);
        } catch (BankException e) {
            saveFailure(UUID.randomUUID().toString(), TransactionType.TRANSFER,
                    amount == null ? ZERO : normalizeScale(amount), actor,
                    new Audit(from, to), "PIN verification failed: " + e.getMessage(), null, null);
            throw e;
        }
        return transfer(from, to, amount, description, actor, idempotencyKey, mutation);
    }

    public TransactionRecord transfer(long from, long to, BigDecimal amount, String description,
                                      UserPrincipal actor, String idempotencyKey) {
        return transfer(from, to, amount, description, actor, idempotencyKey, null);
    }

    public TransactionRecord transfer(long from, long to, BigDecimal amount, String description,
                                      UserPrincipal actor, String idempotencyKey, AtomicMutation mutation) {
        String note = cleanNote(description);
        Audit audit = new Audit(from, to);
        BigDecimal normalizedAmount = normalizeScale(amount);
        return process(TransactionType.TRANSFER, normalizedAmount, actor, audit, new long[]{from, to}, idempotencyKey, connection -> {
            requireAmount(amount, false);
            if (from == to) throw new ValidationException("Choose two different accounts for a transfer.");
            BankAccount first = lockAccount(connection, Math.min(from, to), actor);
            BankAccount second = lockAccount(connection, Math.max(from, to), actor);
            BankAccount source = from < to ? first : second;
            BankAccount destination = from < to ? second : first;
            requireOwner(source, actor);
            requireActive(source);
            if (destination.status() != AccountStatus.ACTIVE) {
                if (actor.role() == Role.ADMIN)
                    throw new ValidationException("Account " + to + " is " + destination.status().name().toLowerCase() + ".");
                throw new ValidationException("Account " + to + " cannot receive transfers.");
            }
            if (!source.canWithdraw(normalizedAmount))
                throw new InsufficientFundsException("Transfer would take the source balance below the account minimum of " + source.minimumBalance() + ".");
            BigDecimal sourceBefore = source.balance();
            BigDecimal sourceAfter = sourceBefore.subtract(normalizedAmount);
            BigDecimal destBefore = destination.balance();
            BigDecimal destinationBalance = destBefore.add(normalizedAmount);
            requireBalanceLimit(destinationBalance);
            accounts.updateBalance(connection, from, sourceAfter);
            accounts.updateBalance(connection, to, destinationBalance);
            enforceBeneficiaryTransferLimit(connection, actor, to, normalizedAmount);
            String balInfo = "SRC:" + sourceBefore.toPlainString() + "->" + sourceAfter.toPlainString() +
                    ",DST:" + destBefore.toPlainString() + "->" + destinationBalance.toPlainString();
            audit.details = note == null ? balInfo : truncateDetails(note + " | " + balInfo);
            return null;
        }, mutation).transaction();
    }

    public TransactionRecord closeAccount(long accountNumber, UserPrincipal actor) {
        Audit audit = new Audit(accountNumber, null);
        return process(TransactionType.STATUS_CHANGE, ZERO, actor, audit, new long[]{accountNumber}, connection -> {
            BankAccount account = lockAccount(connection, accountNumber, actor);
            requireOwner(account, actor);
            if (account.status() == AccountStatus.CLOSED)
                throw new ValidationException("Account " + accountNumber + " is already closed.");
            if (account.balance().compareTo(ZERO) != 0)
                throw new ValidationException("Withdraw or transfer the remaining balance of " + account.balance().toPlainString() + " before closing this account.");
            audit.details = account.status() + " -> CLOSED";
            accounts.updateStatus(connection, accountNumber, AccountStatus.CLOSED);
            return null;
        }).transaction();
    }

    public TransactionPage searchTransactions(TransactionSearchCriteria criteria, UserPrincipal actor) {
        if (criteria == null) throw new ValidationException("Search criteria are required.");
        if (criteria.fromDate() != null && criteria.throughDate() != null && criteria.fromDate().isAfter(criteria.throughDate()))
            throw new ValidationException("Start date must be on or before end date.");
        if (criteria.minAmount() != null && criteria.maxAmount() != null && criteria.minAmount().compareTo(criteria.maxAmount()) > 0)
            throw new ValidationException("Minimum amount cannot exceed maximum amount.");
        if (actor.role() == Role.CUSTOMER && criteria.accountNumber() != null) {
            getAccount(criteria.accountNumber(), actor);
        }
        try (Connection connection = database.connection()) {
            return transactions.searchPage(connection, criteria, actor.role() == Role.ADMIN ? null : actor.username());
        } catch (SQLException e) {
            throw new BankException("Could not search transaction records.", e);
        }
    }

    public Map<TransactionType, BigDecimal> totalsByType(UserPrincipal actor) {
        try (Connection connection = database.connection()) {
            return transactions.totalsByType(connection, actor.role() == Role.ADMIN ? null : actor.username());
        } catch (SQLException e) {
            throw new BankException("Could not compute transaction totals.", e);
        }
    }

    private String cleanNote(String note) {
        if (note == null) return null;
        String t = note.trim();
        if (t.isEmpty()) return null;
        if (t.chars().anyMatch(Character::isISOControl)) throw new ValidationException("Description contains invalid characters.");
        return t.length() <= 120 ? t : t.substring(0, 120);
    }

    private String truncateDetails(String details) {
        return details.length() <= 200 ? details : details.substring(0, 200);
    }

    @FunctionalInterface private interface SqlOperation<T> { T execute(Connection connection) throws SQLException; }
    @FunctionalInterface public interface AtomicMutation { void apply(Connection connection, String transactionId) throws SQLException; }
    private record OperationResult<T>(T value, TransactionRecord transaction) { }
    private static final class Audit {
        private final Long source;
        private Long destination;
        private String details;
        private Audit(Long source, Long destination) { this.source = source; this.destination = destination; }
    }
}
