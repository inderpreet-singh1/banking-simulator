package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.exception.BankException;
import com.example.bank.model.*;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.UserPrincipal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class BankingApp {
    private static final Logger LOG = Logger.getLogger(BankingApp.class.getName());
    private final Scanner input = new Scanner(System.in);
    private final AuthService auth;
    private final BankingService banking;

    private BankingApp(BankingContext context) {
        this.auth = context.auth();
        banking = context.banking();
    }

    public static void main(String[] args) {
        if (List.of(args).contains("--help")) {
            System.out.println("Usage: java -jar banking-simulator-1.0.0-all.jar [--demo|--seed|--web|--backup <file.sql>|--restore <file.sql>]");
            System.out.println("BANK_DB_URL, BANK_DB_USER and BANK_DB_PASSWORD configure the H2 database.");
            return;
        }
        if (args.length > 0 && (args[0].equals("--backup") || args[0].equals("--restore"))) {
            if (args.length != 2) throw new IllegalArgumentException(args[0] + " requires a SQL file path.");
            try (Database database = Database.configured()) {
                if (args[0].equals("--backup")) {
                    database.initialize();
                    database.backup(Path.of(args[1]));
                    System.out.println("Database backup written to " + Path.of(args[1]).toAbsolutePath().normalize());
                } else {
                    database.restore(Path.of(args[1]));
                    database.initialize();
                    System.out.println("Database restored from " + Path.of(args[1]).toAbsolutePath().normalize());
                }
            }
            return;
        }
        if (List.of(args).contains("--demo")) {
            try (Database demoDatabase = new Database("jdbc:h2:mem:bank_demo;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "")) {
                demoDatabase.initialize();
                AuthService demoAuth = new AuthService(demoDatabase);
                demoAuth.seedIfMissing("admin", "DemoOnlyAdmin!2026".toCharArray(), Role.ADMIN);
                ConcurrentDemo.run(demoDatabase, demoAuth);
            }
            return;
        }
        BankingContext context = BankingContext.open();
        if (List.of(args).contains("--web")) {
            WebBankingApp.start(context);
            return;
        }
        if (List.of(args).contains("--seed")) {
            try (Database database = context.database()) {
                database.runResourceScript("/sample-data.sql");
                System.out.println("Sample accounts and matching opening transactions are ready.");
            }
            return;
        }
        if (System.console() == null) System.err.println("WARNING: No console is attached; password input will be visible.");
        try (Database database = context.database()) { new BankingApp(context).run(); }
    }

    private void run() {
        System.out.println("=== Core Java Banking Simulator ===");
        while (true) {
            try {
                System.out.println("\n1) Login   2) Register customer   0) Exit");
                switch (read("Choose: ")) {
                    case "1" -> session(login());
                    case "2" -> register();
                    case "0" -> { System.out.println("Goodbye."); return; }
                    default -> System.out.println("Choose 1, 2, or 0.");
                }
            } catch (BankException e) { System.out.println("Error: " + e.getMessage()); }
            catch (RuntimeException e) { LOG.log(Level.SEVERE, "Unexpected application error", e); System.out.println("The request could not be completed."); }
        }
    }

    private UserPrincipal login() {
        String username = read("Username: ");
        char[] password = readPassword("Password: ");
        return auth.login(username, password);
    }

    private void register() {
        String username = read("Choose username: ");
        char[] password = readPassword("Choose password (12+ characters): ");
        auth.register(username, password);
        System.out.println("Customer registered. You can now log in.");
    }

    private void session(UserPrincipal user) {
        System.out.println("Signed in as " + user.username() + " (" + user.role() + ").");
        while (true) {
            try {
                if (user.role() == Role.ADMIN) {
                    System.out.println("\n1) List accounts  2) Open account  3) Set account status  4) Daily report  5) Failed transactions  6) Search transaction  7) Statement  8) Change password  9) Reverse transaction  0) Logout");
                    switch (read("Choose: ")) {
                        case "1" -> showAccounts(banking.accounts(user));
                        case "2" -> openAccount(user, true);
                        case "3" -> changeStatus(user);
                        case "4" -> {
                            LocalDate date = dateOrNull(read("Report date YYYY-MM-DD (blank for today): "));
                            LocalDate reportDate = date == null ? LocalDate.now() : date;
                            showReport(reportDate, banking.transactionCounts(reportDate, user));
                        }
                        case "5" -> failedTransactions(user);
                        case "6" -> showTransaction(banking.findTransaction(read("Transaction ID: "), user));
                        case "7" -> statement(user);
                        case "8" -> changePassword(user);
                        case "9" -> showTransaction(banking.reverseTransaction(read("Successful transaction ID to reverse: "), user));
                        case "0" -> { return; }
                        default -> System.out.println("Choose a listed option.");
                    }
                } else {
                    System.out.println("\n1) Open account  2) My accounts  3) Deposit  4) Withdraw  5) Transfer  6) Statement  7) Search transaction  8) Change password  0) Logout");
                    switch (read("Choose: ")) {
                        case "1" -> openAccount(user, false);
                        case "2" -> showAccounts(banking.accounts(user));
                        case "3" -> showTransaction(banking.deposit(number("Account number: "), amount("Amount: "), user));
                        case "4" -> showTransaction(banking.withdraw(number("Account number: "), amount("Amount: "), user));
                        case "5" -> showTransaction(banking.transfer(number("From account: "), number("To account: "), amount("Amount: "), user));
                        case "6" -> statement(user);
                        case "7" -> showTransaction(banking.findTransaction(read("Transaction ID: "), user));
                        case "8" -> changePassword(user);
                        case "0" -> { return; }
                        default -> System.out.println("Choose a listed option.");
                    }
                }
            } catch (BankException e) { System.out.println("Error: " + e.getMessage()); }
            catch (IllegalArgumentException e) { System.out.println("Error: enter a valid number, amount, or date."); }
            catch (RuntimeException e) { LOG.log(Level.SEVERE, "Unexpected session error", e); System.out.println("The request could not be completed."); }
        }
    }

    private void openAccount(UserPrincipal user, boolean admin) {
        String owner = admin ? read("Owner username: ") : user.username();
        AccountType type = enumValue(AccountType.class, read("Type (SAVINGS/CURRENT): "), "Type must be SAVINGS or CURRENT.");
        BigDecimal opening = amount("Opening balance: ");
        BankAccount account = banking.createAccount(owner, type, opening, user);
        System.out.printf("Account opened: %d | %s | balance %s%n", account.accountNumber(), account.type(), account.balance());
    }

    private void changePassword(UserPrincipal user) {
        char[] current = readPassword("Current password: ");
        char[] next = readPassword("New password (12+ characters): ");
        auth.changePassword(user, current, next);
        System.out.println("Password changed.");
    }

    private void changeStatus(UserPrincipal user) {
        long number = number("Account number: ");
        AccountStatus status = enumValue(AccountStatus.class, read("Status (ACTIVE/INACTIVE/FROZEN): "),
                "Status must be ACTIVE, INACTIVE, or FROZEN.");
        showTransaction(banking.changeStatus(number, status, user));
    }

    private void statement(UserPrincipal user) {
        String accountText = read("Account number (blank for all accessible accounts): ");
        Long account = accountText.isBlank() ? null : Long.valueOf(accountText.trim());
        LocalDate from = dateOrNull(read("From date YYYY-MM-DD (blank for any): "));
        LocalDate through = dateOrNull(read("Through date YYYY-MM-DD (blank for any): "));
        String statusText = read("Status SUCCESS/FAILED (blank for any): ");
        TransactionStatus status = statusText.isBlank() ? null : enumValue(TransactionStatus.class, statusText,
                "Status must be SUCCESS or FAILED.");
        var snapshot = banking.statementSnapshot(account, from, through, status, user);
        for (AccountStatementBalance bal : snapshot.accountBalances()) {
            System.out.printf("Account %d | Opening Balance: %s | Closing Balance: %s%n",
                    bal.accountNumber(), bal.openingBalance(), bal.closingBalance());
        }
        List<TransactionRecord> records = snapshot.transactions();
        if (records.isEmpty()) System.out.println("No transactions found.");
        else records.forEach(tx -> {
            showTransaction(tx);
            if (account != null && snapshot.runningBalances().containsKey(tx.id())) {
                System.out.printf("   -> Running Balance for %d: %s%n", account, snapshot.runningBalances().get(tx.id()));
            }
        });
    }

    private void failedTransactions(UserPrincipal user) {
        LocalDate date = dateOrNull(read("Date YYYY-MM-DD (blank for all): "));
        List<TransactionRecord> records = banking.statement(null, date, date, TransactionStatus.FAILED, user);
        if (records.isEmpty()) System.out.println("No failed transactions found.");
        else records.forEach(BankingApp::showTransaction);
    }

    private LocalDate dateOrNull(String value) {
        if (value.isBlank()) return null;
        try { return LocalDate.parse(value.trim()); }
        catch (DateTimeParseException e) { throw new IllegalArgumentException("Invalid date", e); }
    }

    private void showAccounts(List<BankAccount> accounts) {
        if (accounts.isEmpty()) { System.out.println("No accounts found."); return; }
        accounts.forEach(a -> System.out.printf("%d | owner=%s | %s | %s | balance=%s | minimum=%s | opened=%s%n",
                a.accountNumber(), a.ownerUsername(), a.type(), a.status(), a.balance(), a.minimumBalance(), a.createdAt()));
    }

    private static void showTransaction(TransactionRecord tx) {
        System.out.printf("%s | %s | %s | amount=%s | from=%s | to=%s | at=%s",
                tx.id(), tx.type(), tx.status(), tx.amount(), tx.sourceAccount(), tx.destinationAccount(), tx.createdAt());
        if (tx.failureReason() != null) System.out.print(" | reason=" + tx.failureReason());
        if (tx.details() != null) System.out.print(" | details=" + tx.details());
        System.out.println();
    }

    private void showReport(LocalDate date, Map<TransactionStatus, Long> report) {
        System.out.println("Transactions by status for " + date + ":");
        report.forEach((status, count) -> System.out.println("  " + status + ": " + count));
    }

    private <E extends Enum<E>> E enumValue(Class<E> type, String value, String error) {
        try { return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new com.example.bank.exception.ValidationException(error); }
    }

    private String read(String prompt) {
        System.out.print(prompt);
        if (!input.hasNextLine()) { System.exit(0); return ""; }
        return input.nextLine().trim();
    }
    private char[] readPassword(String prompt) {
        java.io.Console console = System.console();
        return console == null ? read(prompt).toCharArray() : console.readPassword("%s", prompt);
    }
    private long number(String prompt) { return Long.parseLong(read(prompt)); }
    private BigDecimal amount(String prompt) { return new BigDecimal(read(prompt)); }
}
