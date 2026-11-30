package com.example.bank;

import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.*;
import com.example.bank.service.UserPrincipal;
import com.example.bank.service.AnalyticsSnapshot;
import com.example.bank.service.MonitoringSnapshot;
import com.example.bank.service.StatementSnapshot;
import com.example.bank.service.PdfDocumentService;
import com.example.bank.service.CsvDocumentService;
import com.example.bank.service.XlsxDocumentService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Local, server-rendered browser interface over the same services as the console app. */
public final class WebBankingApp implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(WebBankingApp.class.getName());
    private static final int MAX_FORM_BYTES = 32_768;
    private static final long SESSION_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(30);
    private static final long SESSION_CLEANUP_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(1);
    private static final int MAX_ACTIVE_SESSIONS = 5_000;
    private static final int MAX_SESSIONS_PER_USER = 5;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final BankingContext context;
    private final HttpServer server;
    private final boolean secureCookies;
    private final ExecutorService workers = Executors.newFixedThreadPool(8);
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final PdfDocumentService pdfs = new PdfDocumentService();
    private final CsvDocumentService csvs = new CsvDocumentService();
    private final XlsxDocumentService excels = new XlsxDocumentService();
    private volatile long nextSessionCleanupAt;

    private WebBankingApp(BankingContext context, String host, int port) throws IOException {
        this.context = context;
        SSLContext tls = configuredTlsContext();
        if (tls == null) {
            server = HttpServer.create(new InetSocketAddress(host, port), 64);
            secureCookies = false;
        } else {
            HttpsServer https = HttpsServer.create(new InetSocketAddress(host, port), 64);
            https.setHttpsConfigurator(new HttpsConfigurator(tls) {
                @Override public void configure(HttpsParameters parameters) {
                    parameters.setSSLParameters(getSSLContext().getDefaultSSLParameters());
                }
            });
            server = https;
            secureCookies = true;
        }
        server.createContext("/", this::handle);
        server.setExecutor(workers);
    }

    private WebBankingApp(BankingContext context) {
        this.context = context;
        this.server = null;
        this.secureCookies = false;
    }

    static WebBankingApp forTesting(BankingContext context) { return new WebBankingApp(context); }

    public static void start(BankingContext context) {
        String host = "127.0.0.1";
        int port;
        try { port = Integer.parseInt(System.getenv().getOrDefault("BANK_WEB_PORT", "8080")); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("BANK_WEB_PORT must be a valid port number.", e); }
        if (port < 1 || port > 65535) throw new IllegalArgumentException("BANK_WEB_PORT must be between 1 and 65535.");
        try {
            WebBankingApp app = launch(context, host, port);
            Runtime.getRuntime().addShutdownHook(new Thread(app::close, "bank-web-shutdown"));
            System.out.println("Banking web interface listening at " + (app.secureCookies ? "https" : "http") + "://" + host + ":" + port + "/");
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the banking web interface.", e);
        }
    }

    public static WebBankingApp launch(BankingContext context, String host, int port) throws IOException {
        WebBankingApp app = new WebBankingApp(context, host, port);
        app.server.start();
        return app;
    }

    public int localPort() { return server.getAddress().getPort(); }

    private static SSLContext configuredTlsContext() {
        String location = System.getenv("BANK_WEB_KEYSTORE");
        if (location == null || location.isBlank()) return null;
        String secret = System.getenv("BANK_WEB_KEYSTORE_PASSWORD");
        if (secret == null || secret.isBlank()) throw new IllegalStateException("BANK_WEB_KEYSTORE_PASSWORD is required when BANK_WEB_KEYSTORE is configured.");
        char[] password = secret.toCharArray();
        try (var input = Files.newInputStream(Path.of(location))) {
            String type = System.getenv().getOrDefault("BANK_WEB_KEYSTORE_TYPE", "PKCS12");
            KeyStore keyStore = KeyStore.getInstance(type);
            keyStore.load(input, password);
            KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(managers.getKeyManagers(), null, null);
            return context;
        } catch (Exception e) {
            throw new IllegalStateException("Could not load the configured web TLS key store.", e);
        } finally {
            java.util.Arrays.fill(password, '\0');
        }
    }

    void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (path.startsWith("/assets/")) { serveAsset(exchange, path); return; }

            Session session = session(exchange);
            if ("GET".equals(method)) {
                switch (path) {
                    case "/", "/dashboard" -> sendHtml(exchange, 200, dashboard(session, query(exchange)));
                    case "/login" -> sendHtml(exchange, 200, loginPage(session, query(exchange).get("notice")));
                    case "/register" -> sendHtml(exchange, 200, registerPage(session, null));
                    case "/reset-password" -> sendHtml(exchange, 200, resetPasswordPage(session, null));
                    case "/profile" -> sendHtml(exchange, 200, profilePage(session, query(exchange)));
                    case "/account" -> sendHtml(exchange, 200, accountDetailsPage(session, query(exchange)));
                    case "/statement" -> sendHtml(exchange, 200, statementPage(session, query(exchange)));
                    case "/reports" -> sendHtml(exchange, 200, reportPage(session, query(exchange)));
                    case "/reconciliation" -> sendHtml(exchange, 200, reconciliationPage(session));
                    case "/transaction" -> sendHtml(exchange, 200, transactionPage(session, query(exchange)));
                    case "/statement.pdf" -> statementPdf(exchange, session, query(exchange));
                    case "/statement.csv" -> statementCsv(exchange, session, query(exchange));
                    case "/statement.xlsx" -> statementXlsx(exchange, session, query(exchange));
                    case "/fraud-report.csv" -> fraudReportCsv(exchange, session, query(exchange));
                    case "/fraud-report.xlsx" -> fraudReportXlsx(exchange, session, query(exchange));
                    case "/receipt.pdf" -> receiptPdf(exchange, session, query(exchange));
                    case "/api/monitor" -> {
                        Map<String, String> filters = query(exchange);
                        String status = filters.get("fraudStatus");
                        UserPrincipal monitorActor = principal(session);
                        MonitoringSnapshot monitor = context.banking().monitoring(
                                filters.get("fraudRule"), status == null || status.isBlank() ? null : enumValue(FraudAlertStatus.class, status),
                                filters.get("fraudSearch"), parseDate(filters.get("fraudFrom")), parseDate(filters.get("fraudThrough")), monitorActor);
                        sendJson(exchange, 200, monitoringJson(monitor, context.banking().fraudAnalytics(monitorActor)));
                    }
                    case "/api/analytics" -> sendJson(exchange, 200, analyticsJson(context.banking().analytics(parseDays(query(exchange)), principal(session))));
                    default -> sendHtml(exchange, 404, errorPage("Page not found.", "/"));
                }
                return;
            }
            if (!"POST".equals(method)) { sendHtml(exchange, 405, errorPage("That request method is not supported.", "/")); return; }

            Map<String, String> form = form(exchange);
            requireCsrf(session, form.get("csrf"));
            switch (path) {
                case "/login" -> login(exchange, session, form);
                case "/register" -> register(exchange, session, form);
                case "/reset-password" -> resetPassword(exchange, session, form);
                case "/logout" -> logout(exchange, session);
                case "/accounts" -> createAccount(exchange, session, form);
                case "/deposit" -> deposit(exchange, session, form);
                case "/withdraw" -> withdraw(exchange, session, form);
                case "/transfer" -> transfer(exchange, session, form);
                case "/status" -> status(exchange, session, form);
                case "/reverse" -> reverse(exchange, session, form);
                case "/password" -> password(exchange, session, form);
                case "/profile" -> updateProfile(exchange, session, form);
                case "/fraud-alert" -> reviewFraudAlert(exchange, session, form);
                case "/fraud-rule" -> updateFraudRule(exchange, session, form);
                case "/password-reset/issue" -> issuePasswordReset(exchange, session, form);
                default -> sendHtml(exchange, 404, errorPage("Page not found.", "/"));
            }
        } catch (SessionCapacityException e) {
            sendHtml(exchange, 503, errorPage(e.getMessage(), "/login"));
        } catch (BankException | IllegalArgumentException e) {
            sendHtml(exchange, 400, errorPage(e.getMessage(), "/"));
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Web request failed", e);
            sendHtml(exchange, 500, errorPage("The request could not be completed. Please try again.", "/"));
        }
    }

    private void login(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        try {
            UserPrincipal principal = context.auth().login(form.get("username"), chars(form.get("password")));
            rotateSession(exchange, session, principal);
            redirect(exchange, "/dashboard?notice=" + encode("Welcome, " + principal.username() + "."));
        } catch (BankException e) {
            sendHtml(exchange, 401, loginPage(session, e.getMessage()));
        }
    }

    private void register(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        try {
            context.auth().register(form.get("username"), chars(form.get("password")));
            sendHtml(exchange, 200, loginPage(session, "Registration complete. You can now sign in."));
        } catch (BankException e) {
            sendHtml(exchange, 400, registerPage(session, e.getMessage()));
        }
    }

    private void logout(HttpExchange exchange, Session session) throws IOException {
        sessions.remove(session.id);
        Session fresh = newSession();
        storeSession(fresh);
        setCookie(exchange, fresh.id);
        redirect(exchange, "/login?notice=" + encode("You have signed out."));
    }

    private void createAccount(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        String owner = user.role() == Role.ADMIN ? required(form, "owner") : user.username();
        AccountType type = enumValue(AccountType.class, required(form, "type"));
        BigDecimal opening = decimal(form, "opening");
        context.banking().createAccount(owner, type, opening, user);
        redirect(exchange, "/dashboard?notice=" + encode("Account opened successfully."));
    }

    private void deposit(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().deposit(number(form, "account"), decimal(form, "amount"), principal(session), required(form, "idempotencyKey"));
        redirect(exchange, "/dashboard?notice=" + encode("Deposit completed."));
    }

    private void withdraw(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().withdraw(number(form, "account"), decimal(form, "amount"), principal(session), required(form, "idempotencyKey"));
        redirect(exchange, "/dashboard?notice=" + encode("Withdrawal completed."));
    }

    private void transfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().transfer(number(form, "source"), number(form, "destination"), decimal(form, "amount"), principal(session), required(form, "idempotencyKey"));
        redirect(exchange, "/dashboard?notice=" + encode("Transfer completed."));
    }

    private void status(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().changeStatus(number(form, "account"), enumValue(AccountStatus.class, required(form, "status")), principal(session));
        redirect(exchange, "/dashboard?notice=" + encode("Account status updated."));
    }

    private void reverse(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        TransactionRecord reversal = context.banking().reverseTransaction(required(form, "transactionId"), principal(session));
        redirect(exchange, "/dashboard?notice=" + encode("Transaction reversal recorded: " + reversal.id()));
    }

    private void password(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        context.auth().changePassword(user, chars(form.get("currentPassword")), chars(form.get("newPassword")));
        int revoked = revokeOtherSessions(user.username(), session);
        context.auth().recordSessionRevocation(user, revoked);
        LOG.info(() -> "Password changed; revoked other active sessions for " + user.username());
        redirect(exchange, "/dashboard?notice=" + encode("Password changed."));
    }

    private void updateProfile(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        try {
            context.auth().updateDisplayName(principal(session), required(form, "displayName"));
            redirect(exchange, "/profile?notice=" + encode("Profile updated."));
        } catch (BankException e) {
            sendHtml(exchange, 400, errorPage(e.getMessage(), "/profile"));
        }
    }

    private void reviewFraudAlert(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().reviewFraudAlert(required(form, "alertId"),
                enumValue(FraudAlertStatus.class, required(form, "status")), form.get("notes"), principal(session));
        redirect(exchange, "/dashboard?notice=" + encode("Fraud alert review saved."));
    }

    private void updateFraudRule(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        int weight;
        try { weight = Integer.parseInt(required(form, "weight")); }
        catch (NumberFormatException e) { throw new ValidationException("Fraud risk weight must be a whole number from 1 to 100."); }
        context.banking().updateFraudRule(required(form, "ruleCode"), "true".equals(form.get("enabled")), weight, principal(session));
        redirect(exchange, "/dashboard?notice=" + encode("Fraud rule settings saved."));
    }

    private void issuePasswordReset(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        String username = required(form, "username");
        String token = context.auth().issuePasswordReset(username, principal(session));
        session.setFlashNotice("One-time reset code for " + username.trim().toLowerCase(java.util.Locale.ROOT)
                + " (expires in 15 minutes): " + token + ". Deliver it through a verified private channel.");
        redirect(exchange, "/dashboard");
    }

    private void resetPassword(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        String username = required(form, "username");
        try {
            context.auth().resetPassword(username, required(form, "token"), chars(form.get("newPassword")));
            int revoked = revokeUserSessions(username.trim().toLowerCase(java.util.Locale.ROOT));
            LOG.info(() -> "Password reset completed; revoked " + revoked + " sessions for " + username.trim().toLowerCase(java.util.Locale.ROOT));
            sendHtml(exchange, 200, loginPage(session, "Password reset. Sign in with your new password."));
        } catch (BankException e) { sendHtml(exchange, 400, resetPasswordPage(session, e.getMessage())); }
    }

    private String dashboard(Session session, Map<String, String> query) {
        UserPrincipal user = session.principal;
        if (user == null) return loginPage(session, query.get("error"));
        List<BankAccount> accounts = context.banking().accounts(user);
        StringBuilder body = new StringBuilder("<header class=\"page-head\"><div><p class=\"eyebrow\">BANKING SIMULATOR</p><h1>Your banking</h1><p>Signed in as <strong>")
                .append(esc(user.username())).append("</strong> · ").append(user.role()).append("</p></div><button type=button id=theme-toggle class=\"button secondary\" aria-pressed=false>Dark mode</button><form method=post action=/logout>")
                .append(csrf(session)).append("<button class=\"button secondary\">Sign out</button></form></header>");
        String message = query.get("notice");
        if (message == null) message = session.takeFlashNotice();
        notice(body, message);
        body.append("<div class=\"dashboard-layout\"><aside class=\"sidebar\"><div class=\"sidebar-brand\"><span class=\"sidebar-mark\">B</span><span><strong>Banking</strong><small>SIMULATOR</small></span></div><p class=\"sidebar-label\">WORKSPACE</p><nav class=\"sidebar-nav\" aria-label=\"Dashboard navigation\">")
                .append("<a href=\"#accounts\">Accounts</a><a href=\"#new-account\">Open account</a><a href=\"#analytics\">Analytics</a><a href=\"#money-movement\">Deposit / withdraw</a><a href=\"#transfer\">Send money</a><a href=\"/statement\">Statements</a><a href=\"#transaction-lookup\">Transaction search</a><a href=\"/profile\">Profile &amp; security</a>");
        if (user.role() == Role.ADMIN) body.append("<p class=\"sidebar-label\">ADMIN</p><a href=\"#admin-settings\">Account controls</a><a href=\"#live-monitor\">Live monitor</a><a href=\"/reports\">Reports</a><a href=\"/reconciliation\">Ledger reconciliation</a>");
        body.append("</nav><div class=\"sidebar-footer\"><span class=\"badge sidebar-role\">").append(user.role()).append("</span><small>Secure banking workspace</small></div></aside><main class=\"dashboard-content\">");
        body.append("<section id=accounts class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ACCOUNTS</p><h2>Account overview</h2></div><a class=\"text-link\" href=/statement>View statements →</a></div>");
        body.append(accountTable(accounts, user.role() == Role.ADMIN)).append("</section>");

        body.append("<section id=analytics class=\"panel analytics-panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ACTIVITY ANALYTICS</p><h2>Transaction trends</h2></div><label>Range<select id=analytics-days><option value=7>7 days</option><option value=30 selected>30 days</option><option value=90>90 days</select></label></div><p id=analytics-summary class=\"muted skeleton-loading\" aria-busy=true>Loading live account and transaction statistics…</p><canvas id=activity-chart class=canvas-loading aria-label=\"Daily deposit, withdrawal, and transfer totals\" role=img></canvas><div id=account-statistics class=stat-grid aria-busy=true><span class=skeleton-tile></span><span class=skeleton-tile></span><span class=skeleton-tile></span></div><p id=chart-tooltip class=chart-tooltip aria-live=polite></p></section>");
        if (user.role() == Role.ADMIN) body.append("<section id=live-monitor class=panel data-csrf=\"").append(esc(session.csrf)).append("\"><div class=section-head><div><p class=eyebrow>LIVE OPERATIONS</p><h2>Transaction monitor</h2></div><span class=live-indicator>LIVE · refreshes every 2 seconds</span></div><div class=monitor-stats><div class=stat><span>Processing</span><strong id=monitor-active>—</strong></div><div class=stat><span>Successful</span><strong id=monitor-success>—</strong></div><div class=stat><span>Failed</span><strong id=monitor-failed>—</strong></div><div class=stat><span>Active threads</span><strong id=monitor-threads>—</strong></div></div><p id=monitor-thread-names class=\"muted skeleton-loading\" aria-busy=true>Loading live monitor…</p><div id=monitor-performance class=\"performance-strip skeleton-loading\" aria-live=polite aria-busy=true>Loading processing-time and throughput metrics…</div><div class=performance-charts><article class=performance-chart><h3>Execution time (ms)</h3><canvas id=performance-execution aria-label=Average and maximum execution time over recent monitor updates role=img></canvas></article><article class=performance-chart><h3>Database response (ms)</h3><canvas id=performance-database aria-label=Average database response time over recent monitor updates role=img></canvas></article><article class=performance-chart><h3>Throughput (TPS)</h3><canvas id=performance-tps aria-label=Transactions per second over recent monitor updates role=img></canvas></article></div><div class=grid two><div><h3>In progress</h3><div id=monitor-active-list class=monitor-list aria-busy=true></div></div><div><h3>Recent transactions</h3><div id=monitor-recent class=monitor-list aria-busy=true></div></div></div><h3>Fraud alerts</h3><p id=fraud-analytics-summary class=muted>Loading fraud alert analytics…</p><form id=fraud-alert-filters class=fraud-alert-filters><label>Rule<select id=fraud-rule-filter><option value=>All rules</option><option>LARGE_AMOUNT</option><option>RAPID_ACTIVITY</option><option>REPEATED_FAILURES</option><option>WITHDRAWAL_PATTERN</option></select></label><label>Review status<select id=fraud-status-filter><option value=>All statuses</option><option>NEW</option><option>REVIEWED</option><option>DISMISSED</option><option>ESCALATED</option></select></label><label>Search<input id=fraud-search-filter type=search maxlength=80 placeholder=Actor, account, or transaction ID></label><label>From<input id=fraud-from-filter type=date></label><label>Through<input id=fraud-through-filter type=date></label><button class=\"button secondary\">Filter alerts</button></form><div id=fraud-alerts class=monitor-list aria-busy=true></div></section>");

        body.append("<section class=\"grid two\"><article class=\"panel\" id=new-account><p class=\"eyebrow\">NEW ACCOUNT</p><h2>Open an account</h2><form method=post action=/accounts class=form-grid>")
                .append(csrf(session));
        if (user.role() == Role.ADMIN) body.append(field("Owner username", "owner", "text", ""));
        body.append("<label>Account type<select name=type required><option value=SAVINGS>Savings</option><option value=CURRENT>Current</option></select></label>")
                .append(field("Opening balance", "opening", "number", "0.00", "min=\"0\" step=\"0.01\""))
                .append("<button class=\"button\">Open account</button></form></article>");
        body.append("<article class=\"panel\" id=money-movement><p class=\"eyebrow\">MONEY MOVEMENT</p><h2>Deposit or withdraw</h2><p class=muted>Limit per transaction: ")
                .append(context.banking().transactionLimits().maximumPerTransaction().toPlainString()).append(" · Daily limit: ")
                .append(context.banking().transactionLimits().maximumPerDay().toPlainString()).append("</p><form method=post action=/deposit class=form-grid data-confirm-deposit data-once>")
                .append(csrf(session)).append(keyField()).append(field("Account number", "account", "number", ""))
                .append(field("Amount", "amount", "number", "", "min=\"0.01\" step=\"0.01\""))
                .append("<button class=\"button credit\">Deposit</button></form><hr><form method=post action=/withdraw class=form-grid data-confirm-withdraw data-once>")
                .append(csrf(session)).append(keyField()).append(field("Account number", "account", "number", ""))
                .append(field("Amount", "amount", "number", "", "min=\"0.01\" step=\"0.01\""))
                .append("<button class=\"button debit\">Withdraw</button></form></article></section>");

        body.append("<section id=transfer class=\"panel\"><p class=\"eyebrow\">TRANSFER</p><h2>Send money</h2><form method=post action=/transfer class=inline-form data-confirm-transfer data-once>")
                .append(csrf(session)).append(keyField()).append(field("From account", "source", "number", ""))
                .append(field("To account", "destination", "number", ""))
                .append(field("Amount", "amount", "number", "", "min=\"0.01\" step=\"0.01\""))
                .append("<button class=\"button\">Transfer</button></form></section>");

        body.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">SECURITY</p><h2>Change password</h2></div></div><form method=post action=/password class=inline-form>")
                .append(csrf(session)).append(field("Current password", "currentPassword", "password", ""))
                .append(field("New password", "newPassword", "password", "", "min=\"12\" maxlength=\"128\""))
                .append("<button class=\"button secondary\">Update password</button></form></section>");
        body.append("<section id=transaction-lookup class=\"panel\"><p class=\"eyebrow\">LOOKUP</p><h2>Find a transaction</h2><form method=get action=/transaction class=inline-form>")
                .append(field("Transaction ID", "id", "text", "", "required maxlength=\"36\""))
                .append("<button class=\"button secondary\">Search</button></form></section>");
        if (user.role() == Role.ADMIN) body.append(adminPanel(session));
        body.append("</main></div>");
        return page("Dashboard", body.toString());
    }

    private String adminPanel(Session session) {
        StringBuilder out = new StringBuilder("<section id=admin-settings class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">ADMIN</p><h2>Change account status</h2><form method=post action=/status class=form-grid>")
                .append(csrf(session)).append(field("Account number", "account", "number", ""))
                .append("<label>Status<select name=status required><option>ACTIVE</option><option>INACTIVE</option><option>FROZEN</option></select></label><button class=\"button\">Save status</button></form></article>")
                .append("<article class=\"panel\"><p class=\"eyebrow\">ADMIN</p><h2>Reverse a transaction</h2><p class=muted>Only successful deposits, withdrawals, and transfers can be reversed once.</p><form method=post action=/reverse class=form-grid data-confirm-reversal>")
                .append(csrf(session)).append(field("Original transaction ID", "transactionId", "text", "", "required maxlength=\"36\""))
                .append("<button class=\"button debit\">Review and reverse</button></form></article><article class=\"panel\"><p class=\"eyebrow\">SECURITY</p><h2>Issue a password reset</h2><p class=muted>Copy the one-time code and deliver it through a verified private channel. It expires in 15 minutes.</p><form method=post action=/password-reset/issue class=form-grid>")
                .append(csrf(session)).append(field("Customer username", "username", "text", "", "required maxlength=\"64\""))
                .append("<button class=\"button secondary\">Generate reset code</button></form></article></section><section id=admin-reports class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">ADMIN REPORTS</p><h2>Daily activity</h2><form method=get action=/reports class=form-grid>")
                .append(field("Date", "date", "date", LocalDate.now().toString())).append("<button class=\"button secondary\">Open report</button></form><p><a class=\"text-link\" href=/reports>View all failed transactions →</a></p></article></section>");
        out.append("<section class=\"panel fraud-rule-panel\"><div class=section-head><div><p class=eyebrow>FRAUD CONTROLS</p><h2>Risk scoring rules</h2></div><span class=muted>Alerts annotate transactions; changes are audited.</span></div><div class=fraud-rule-list>");
        for (FraudRuleConfig rule : context.banking().fraudRules(principal(session))) {
            out.append("<form method=post action=/fraud-rule class=fraud-rule-row>").append(csrf(session))
                    .append("<input type=hidden name=ruleCode value=\"").append(esc(rule.ruleCode())).append("\"><strong>")
                    .append(esc(rule.ruleCode().replace('_', ' '))).append("</strong><label class=rule-toggle><input type=checkbox name=enabled value=true")
                    .append(rule.enabled() ? " checked" : "").append("> Enabled</label><label>Risk weight<input name=\"weight\" type=number min=1 max=100 required value=\"")
                    .append(rule.weight()).append("\"></label><button class=\"button secondary\">Save</button></form>");
        }
        out.append("</div></section>");
        return out.toString();
    }

    private String statementPage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        String selectedAccount = query.getOrDefault("account", "");
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        Long account = selectedAccount.isBlank() ? null : parseLong(selectedAccount);
        int pageNumber = parsePage(query);
        TransactionPage result = context.banking().statementPage(account, from, through, status, pageNumber, 25, user);
        if (result.totalPages() > 0 && pageNumber >= result.totalPages()) {
            pageNumber = (int) Math.min(Integer.MAX_VALUE, result.totalPages() - 1);
            result = context.banking().statementPage(account, from, through, status, pageNumber, 25, user);
        }
        StringBuilder body = header(user, "Transaction statement", "/dashboard");
        body.append("<section class=\"panel\"><p class=\"eyebrow\">HISTORY</p><h2>Filter transactions</h2><form method=get action=/statement class=inline-form>")
                .append(field("Account (blank for all)", "account", "number", selectedAccount))
                .append(field("From", "from", "date", from == null ? "" : from.toString()))
                .append(field("Through", "through", "date", through == null ? "" : through.toString()))
                .append("<label>Status<select name=status><option value=\"\">Any status</option>");
        for (TransactionStatus item : TransactionStatus.values()) body.append("<option").append(item == status ? " selected" : "").append(">").append(item).append("</option>");
        body.append("</select></label><button class=\"button\">Filter</button></form>")
                .append("<a class=\"button secondary download-link\" href=\"").append(statementPdfUrl(account, from, through, status)).append("\">Download PDF statement</a>")
                .append(" <a class=\"button secondary download-link\" href=\"").append(statementCsvUrl(account, from, through, status)).append("\">Export CSV</a>")
                .append(" <a class=\"button secondary download-link\" href=\"").append(statementXlsxUrl(account, from, through, status)).append("\">Export Excel</a>")
                .append(transactionTable(result.transactions()))
                .append(paginationControls(result, page -> statementPageUrl(account, from, through, status, page)))
                .append("</section>");
        return page("Statements", body.toString());
    }

    private String reportPage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        if (user.role() != Role.ADMIN) throw new com.example.bank.exception.AuthorizationException("This action requires administrator access.");
        YearMonth month = parseMonth(query.get("month"));
        LocalDate date = parseDate(query.get("date"));
        if (month == null && date == null) date = LocalDate.now();
        LocalDate from = month == null ? date : month.atDay(1);
        LocalDate through = month == null ? date : month.atEndOfMonth();
        String periodLabel = month == null ? from.toString() : month.toString();
        Map<TransactionStatus, Long> counts = month == null ? context.banking().transactionCounts(from, user)
                : context.banking().transactionCounts(from, through, user);
        int pageNumber = parsePage(query);
        TransactionPage failed = context.banking().statementPage(null, from, through, TransactionStatus.FAILED, pageNumber, 25, user);
        if (failed.totalPages() > 0 && pageNumber >= failed.totalPages()) {
            pageNumber = (int) Math.min(Integer.MAX_VALUE, failed.totalPages() - 1);
            failed = context.banking().statementPage(null, from, through, TransactionStatus.FAILED, pageNumber, 25, user);
        }
        StringBuilder body = header(user, "Transaction report", "/dashboard");
        body.append("<section class=\"panel\"><p class=\"eyebrow\">ADMIN REPORT</p><h2>Activity for ").append(periodLabel).append("</h2><div class=grid two><form method=get action=/reports class=inline-form>")
                .append(field("Daily report date", "date", "date", month == null ? from.toString() : "")).append("<button class=\"button\">Run daily report</button></form><form method=get action=/reports class=inline-form>")
                .append(field("Monthly report", "month", "month", month == null ? "" : month.toString())).append("<button class=\"button\">Run monthly report</button></form></div><a class=\"button secondary download-link\" href=\"")
                .append(statementCsvUrl(null, from, through, null)).append("\">Export period CSV</a> <a class=\"button secondary download-link\" href=\"")
                .append(statementXlsxUrl(null, from, through, null)).append("\">Export period Excel</a><div class=\"stat-grid\">");
        for (TransactionStatus status : TransactionStatus.values()) body.append("<div class=\"stat\"><span>").append(status).append("</span><strong>").append(counts.get(status)).append("</strong></div>");
        body.append("</div><p><a class=\"button secondary download-link\" href=\"/fraud-report.csv?from=").append(encode(from.toString()))
                .append("&amp;through=").append(encode(through.toString())).append("\">Export up to 500 fraud alerts CSV</a> <a class=\"button secondary download-link\" href=\"/fraud-report.xlsx?from=")
                .append(encode(from.toString())).append("&amp;through=").append(encode(through.toString())).append("\">Export fraud alerts Excel</a></p><h3>Failed transactions</h3>").append(transactionTable(failed.transactions()))
                .append(paginationControls(failed, page -> "/reports?" + (month == null ? "date=" + encode(from.toString()) : "month=" + encode(month.toString())) + "&page=" + page))
                .append("</section>");
        return page("Admin report", body.toString());
    }

    private YearMonth parseMonth(String value) {
        if (value == null || value.isBlank()) return null;
        try { return YearMonth.parse(value); }
        catch (java.time.format.DateTimeParseException e) { throw new ValidationException("Enter a valid report month."); }
    }

    private String paginationControls(TransactionPage page, java.util.function.IntFunction<String> url) {
        long first = page.totalRecords() == 0 ? 0 : (long) page.page() * page.pageSize() + 1;
        long last = Math.min(page.totalRecords(), (page.page() + 1L) * page.pageSize());
        StringBuilder html = new StringBuilder("<nav class=\"pagination\" aria-label=\"Transaction pages\"><span class=muted>Showing ")
                .append(first).append("–").append(last).append(" of ").append(page.totalRecords()).append(" transactions</span>");
        if (page.page() > 0) html.append("<a class=\"button secondary\" rel=prev href=\"").append(esc(url.apply(page.page() - 1))).append("\">Previous</a>");
        else html.append("<span class=\"button secondary disabled\" aria-disabled=true>Previous</span>");
        html.append("<span class=\"pagination-current\">Page ")
                .append(page.totalPages() == 0 ? 0 : page.page() + 1).append(" of ").append(page.totalPages()).append("</span>");
        if (page.page() + 1L < page.totalPages()) html.append("<a class=\"button secondary\" rel=next href=\"").append(esc(url.apply(page.page() + 1))).append("\">Next</a>");
        else html.append("<span class=\"button secondary disabled\" aria-disabled=true>Next</span>");
        return html.append("</nav>").toString();
    }

    private String statementPageUrl(Long account, LocalDate from, LocalDate through,
                                    TransactionStatus status, int page) {
        List<String> params = new java.util.ArrayList<>();
        if (account != null) params.add("account=" + encode(account.toString()));
        if (from != null) params.add("from=" + encode(from.toString()));
        if (through != null) params.add("through=" + encode(through.toString()));
        if (status != null) params.add("status=" + encode(status.name()));
        params.add("page=" + page);
        return "/statement?" + String.join("&", params);
    }

    private String reconciliationPage(Session session) {
        UserPrincipal user = principal(session);
        ReconciliationReport report = context.banking().reconcile(user);
        StringBuilder body = new StringBuilder(header(user, "Ledger reconciliation", "/dashboard"));
        body.append("<section class=\"panel\"><p class=\"eyebrow\">ACCOUNTING CONTROL</p><h2>Balance reconciliation</h2><div class=\"stat-grid\"><div class=\"stat\"><span>Total debits</span><strong>")
                .append(report.totalDebits().toPlainString()).append("</strong></div><div class=\"stat\"><span>Total credits</span><strong>")
                .append(report.totalCredits().toPlainString()).append("</strong></div></div>");
        body.append(report.isBalanced() ? "<div class=\"alert\">Ledger and account balances reconcile.</div>"
                : "<div class=\"alert error\">Reconciliation found one or more balance variances.</div>");
        body.append("<p class=muted>Checked at ").append(esc(report.checkedAt().toString())).append("</p>");
        if (!report.variances().isEmpty()) {
            body.append("<div class=table-wrap><table><thead><tr><th>Account</th><th>Current balance</th><th>Ledger balance</th><th>Variance</th></tr></thead><tbody>");
            for (ReconciliationReport.BalanceVariance variance : report.variances()) {
                body.append("<tr><td class=mono>").append(variance.accountNumber()).append("</td><td class=money>")
                        .append(variance.accountBalance().toPlainString()).append("</td><td class=money>")
                        .append(variance.ledgerBalance().toPlainString()).append("</td><td class=money debit>")
                        .append(variance.variance().toPlainString()).append("</td></tr>");
            }
            body.append("</tbody></table></div>");
        }
        return page("Ledger reconciliation", body.append("</section>").toString());
    }

    private String transactionPage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        String id = query.getOrDefault("id", "").trim();
        StringBuilder body = header(user, "Transaction lookup", "/dashboard");
        body.append("<section class=\"panel\"><p class=\"eyebrow\">LOOKUP</p><h2>Find by transaction ID</h2><form method=get action=/transaction class=inline-form>")
                .append(field("Transaction ID", "id", "text", id, "required maxlength=\"36\""))
                .append("<button class=\"button\">Search</button></form>");
        if (!id.isBlank()) body.append(transactionTable(List.of(context.banking().findTransaction(id, user))));
        else body.append("<p class=\"muted\">Search shows only transactions you are permitted to view.</p>");
        body.append("</section>");
        return page("Transaction lookup", body.toString());
    }

    private void statementPdf(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String accountText = query.getOrDefault("account", "");
        Long account = accountText.isBlank() ? null : parseLong(accountText);
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        StatementSnapshot snapshot = context.banking().statementSnapshot(account, from, through, status, user);
        byte[] pdf = pdfs.statement(user.username(), account, from, through, status, snapshot);
        String suffix = account == null ? "all" : account.toString();
        sendPdf(exchange, pdf, "bank-statement-" + suffix + ".pdf");
    }

    private void statementCsv(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String accountText = query.getOrDefault("account", "");
        Long account = accountText.isBlank() ? null : parseLong(accountText);
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        byte[] csv = csvs.transactions(statementRecords(user, account, from, through, status));
        sendCsv(exchange, csv, "bank-statement-" + (account == null ? "all" : account) + ".csv");
    }

    private void statementXlsx(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String accountText = query.getOrDefault("account", "");
        Long account = accountText.isBlank() ? null : parseLong(accountText);
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        sendXlsx(exchange, excels.transactions(statementRecords(user, account, from, through, status)),
                "bank-statement-" + (account == null ? "all" : account) + ".xlsx");
    }

    private List<TransactionRecord> statementRecords(UserPrincipal user, Long account, LocalDate from,
                                                       LocalDate through, TransactionStatus status) {
        List<TransactionRecord> records = new java.util.ArrayList<>();
        int page = 0;
        while (true) {
            TransactionPage result = context.banking().statementPage(account, from, through, status, page, 100, user);
            records.addAll(result.transactions());
            if (page + 1 >= result.totalPages()) return List.copyOf(records);
            page++;
        }
    }

    private void fraudReportCsv(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        String statusText = query.get("status");
        FraudAlertStatus status = statusText == null || statusText.isBlank() ? null : enumValue(FraudAlertStatus.class, statusText);
        List<FraudAlert> alerts = context.banking().searchFraudAlerts(query.get("rule"), status, query.get("search"),
                parseDate(query.get("from")), parseDate(query.get("through")), principal(session));
        sendCsv(exchange, csvs.fraudAlerts(alerts), "fraud-alerts.csv");
    }

    private void fraudReportXlsx(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        String statusText = query.get("status");
        FraudAlertStatus status = statusText == null || statusText.isBlank() ? null : enumValue(FraudAlertStatus.class, statusText);
        List<FraudAlert> alerts = context.banking().searchFraudAlerts(query.get("rule"), status, query.get("search"),
                parseDate(query.get("from")), parseDate(query.get("through")), principal(session));
        sendXlsx(exchange, excels.fraudAlerts(alerts), "fraud-alerts.xlsx");
    }

    private void receiptPdf(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String id = required(query, "id");
        TransactionRecord transaction = context.banking().findTransaction(id, user);
        sendPdf(exchange, pdfs.receipt(transaction), "transaction-receipt-" + transaction.id() + ".pdf");
    }

    private void sendPdf(HttpExchange exchange, byte[] pdf, String filename) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/pdf");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename.replaceAll("[^A-Za-z0-9._-]", "_") + "\"");
        securityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, pdf.length);
        try (var output = exchange.getResponseBody()) { output.write(pdf); }
    }

    private void sendCsv(HttpExchange exchange, byte[] csv, String filename) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/csv; charset=utf-8");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename.replaceAll("[^A-Za-z0-9._-]", "_") + "\"");
        securityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, csv.length);
        try (var output = exchange.getResponseBody()) { output.write(csv); }
    }

    private void sendXlsx(HttpExchange exchange, byte[] workbook, String filename) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename.replaceAll("[^A-Za-z0-9._-]", "_") + "\"");
        securityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, workbook.length);
        try (var output = exchange.getResponseBody()) { output.write(workbook); }
    }

    private String statementPdfUrl(Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        List<String> params = new java.util.ArrayList<>();
        if (account != null) params.add("account=" + encode(account.toString()));
        if (from != null) params.add("from=" + encode(from.toString()));
        if (through != null) params.add("through=" + encode(through.toString()));
        if (status != null) params.add("status=" + encode(status.name()));
        return "/statement.pdf" + (params.isEmpty() ? "" : "?" + String.join("&", params));
    }

    private String statementCsvUrl(Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        return statementPdfUrl(account, from, through, status).replace("/statement.pdf", "/statement.csv");
    }

    private String statementXlsxUrl(Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        return statementPdfUrl(account, from, through, status).replace("/statement.pdf", "/statement.xlsx");
    }

    private int parseDays(Map<String, String> query) {
        String value = query.getOrDefault("days", "30");
        try { return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw new ValidationException("Analytics range must be 1, 7, 30, or 90 days."); }
    }

    private int parsePage(Map<String, String> query) {
        String value = query.getOrDefault("page", "0");
        try {
            int page = Integer.parseInt(value);
            if (page < 0) throw new NumberFormatException();
            return page;
        } catch (NumberFormatException e) {
            throw new ValidationException("Page number must be a non-negative whole number.");
        }
    }

    private String monitoringJson(MonitoringSnapshot snapshot, FraudAnalyticsSnapshot fraudAnalytics) {
        StringBuilder json = new StringBuilder("{\"activeCount\":").append(snapshot.activeCount()).append(",\"activeThreads\":[");
        for (int i = 0; i < snapshot.activeThreads().size(); i++) { if (i > 0) json.append(','); json.append(jsonString(snapshot.activeThreads().get(i))); }
        json.append("],\"statusCounts\":{");
        appendEnumCounts(json, snapshot.statusCounts());
        json.append("},\"typeCounts\":{");
        appendEnumCounts(json, snapshot.typeCounts());
        var performance = snapshot.performance();
        json.append("},\"performance\":{\"completed\":").append(performance.completedTransactions())
                .append(",\"successes\":").append(performance.successfulTransactions())
                .append(",\"failures\":").append(performance.failedTransactions())
                .append(",\"maximumConcurrent\":").append(performance.maximumConcurrentTransactions())
                .append(",\"averageExecutionMillis\":").append(performance.averageExecutionMillis())
                .append(",\"maximumExecutionMillis\":").append(performance.maximumExecutionMillis())
                .append(",\"transactionsPerSecond\":").append(performance.transactionsPerSecond())
                .append(",\"databaseOperations\":").append(performance.databaseOperations())
                .append(",\"averageDatabaseMillis\":").append(performance.averageDatabaseMillis())
                .append(",\"maximumDatabaseMillis\":").append(performance.maximumDatabaseMillis())
                .append(",\"lockContentions\":").append(performance.lockContentions())
                .append(",\"averageLockWaitMillis\":").append(performance.averageLockWaitMillis())
                .append(",\"maximumLockWaitMillis\":").append(performance.maximumLockWaitMillis())
                .append(",\"accountLockAcquisitions\":").append(performance.accountLockAcquisitions())
                .append(",\"averageAccountLockMillis\":").append(performance.averageAccountLockMillis())
                .append(",\"maximumAccountLockMillis\":").append(performance.maximumAccountLockMillis()).append('}');
        json.append(",\"activeOperations\":[");
        for (int i = 0; i < snapshot.activeOperations().size(); i++) {
            var operation = snapshot.activeOperations().get(i); if (i > 0) json.append(',');
            json.append("{\"requestId\":").append(jsonString(operation.requestId())).append(",\"type\":").append(jsonString(operation.type().name()))
                    .append(",\"source\":").append(jsonLong(operation.sourceAccount())).append(",\"destination\":").append(jsonLong(operation.destinationAccount()))
                    .append(",\"amount\":").append(jsonString(operation.amount().toPlainString())).append(",\"thread\":").append(jsonString(operation.threadName()))
                    .append(",\"status\":").append(jsonString(operation.status())).append(",\"startedAt\":").append(jsonString(operation.startedAt().toString())).append('}');
        }
        json.append("],\"recentTransactions\":[");
        for (int i = 0; i < snapshot.recentTransactions().size(); i++) {
            TransactionRecord tx = snapshot.recentTransactions().get(i); if (i > 0) json.append(',');
            json.append("{\"id\":").append(jsonString(tx.id())).append(",\"type\":").append(jsonString(tx.type().name()))
                    .append(",\"status\":").append(jsonString(tx.status().name())).append(",\"amount\":").append(jsonString(tx.amount().toPlainString()))
                    .append(",\"actor\":").append(jsonString(tx.actorUsername())).append(",\"createdAt\":").append(jsonString(tx.createdAt().toString()))
                    .append(",\"source\":").append(jsonLong(tx.sourceAccount())).append(",\"destination\":").append(jsonLong(tx.destinationAccount())).append('}');
        }
        json.append("],\"fraudAlerts\":[");
        for (int i = 0; i < snapshot.fraudAlerts().size(); i++) {
            var alert = snapshot.fraudAlerts().get(i); if (i > 0) json.append(',');
            json.append("{\"id\":").append(jsonString(alert.id())).append(",\"transactionId\":").append(jsonString(alert.transactionId()))
                    .append(",\"actor\":").append(jsonString(alert.actorUsername())).append(",\"account\":").append(jsonLong(alert.accountNumber()))
                    .append(",\"rule\":").append(jsonString(alert.ruleCode())).append(",\"severity\":").append(jsonString(alert.severity()))
                    .append(",\"riskScore\":").append(alert.riskScore())
                    .append(",\"description\":").append(jsonString(alert.description())).append(",\"createdAt\":").append(jsonString(alert.createdAt().toString()))
                    .append(",\"acknowledged\":").append(alert.acknowledged())
                    .append(",\"reviewStatus\":").append(jsonString(alert.reviewStatus().name()))
                    .append(",\"reviewedBy\":").append(jsonString(alert.reviewedBy()))
                    .append(",\"reviewedAt\":").append(jsonString(alert.reviewedAt() == null ? null : alert.reviewedAt().toString())).append('}');
        }
        json.append("],\"fraudAnalytics\":{\"total\":").append(fraudAnalytics.totalAlerts())
                .append(",\"open\":").append(fraudAnalytics.openAlerts()).append(",\"highRisk\":").append(fraudAnalytics.highRiskAlerts())
                .append(",\"averageRiskScore\":").append(fraudAnalytics.averageRiskScore().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
                .append(",\"byRule\":{");
        appendStringLongCounts(json, fraudAnalytics.alertsByRule());
        json.append("},\"byStatus\":{");
        appendEnumCounts(json, fraudAnalytics.alertsByStatus());
        return json.append("}}}").toString();
    }

    private void appendStringLongCounts(StringBuilder json, Map<String, Long> counts) {
        boolean first = true;
        for (var entry : counts.entrySet()) {
            if (!first) json.append(',');
            first = false;
            json.append(jsonString(entry.getKey())).append(':').append(entry.getValue());
        }
    }

    private String analyticsJson(AnalyticsSnapshot snapshot) {
        StringBuilder json = new StringBuilder("{\"from\":").append(jsonString(snapshot.from().toString()))
                .append(",\"through\":").append(jsonString(snapshot.through().toString())).append(",\"statusCounts\":{");
        appendEnumCounts(json, snapshot.statusCounts());
        json.append("},\"dailyTransactions\":[");
        for (int i = 0; i < snapshot.dailyTransactions().size(); i++) {
            var metric = snapshot.dailyTransactions().get(i); if (i > 0) json.append(',');
            json.append("{\"date\":").append(jsonString(metric.date().toString())).append(",\"type\":").append(jsonString(metric.type().name()))
                    .append(",\"successes\":").append(metric.successfulCount()).append(",\"failures\":").append(metric.failedCount())
                    .append(",\"amount\":").append(jsonString(metric.successfulAmount().toPlainString())).append('}');
        }
        json.append("],\"accounts\":[");
        for (int i = 0; i < snapshot.accountMetrics().size(); i++) {
            var metric = snapshot.accountMetrics().get(i); if (i > 0) json.append(',');
            json.append("{\"type\":").append(jsonString(metric.type().name())).append(",\"status\":").append(jsonString(metric.status().name()))
                    .append(",\"count\":").append(metric.accountCount()).append(",\"balance\":").append(jsonString(metric.totalBalance().toPlainString())).append('}');
        }
        return json.append("]}").toString();
    }

    private void appendEnumCounts(StringBuilder json, Map<? extends Enum<?>, Long> counts) {
        int index = 0;
        for (var entry : counts.entrySet()) { if (index++ > 0) json.append(','); json.append(jsonString(entry.getKey().name())).append(':').append(entry.getValue()); }
    }

    private String jsonString(String value) {
        if (value == null) return "null";
        StringBuilder escaped = new StringBuilder("\"");
        for (char character : value.toCharArray()) {
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> { if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character)); else escaped.append(character); }
            }
        }
        return escaped.append('"').toString();
    }

    private String jsonLong(Long value) { return value == null ? "null" : value.toString(); }

    private String loginPage(Session session, String message) {
        StringBuilder body = new StringBuilder("<main class=\"auth-layout\"><section class=\"auth-card\"><p class=\"eyebrow\">CONCURRENT BANKING SIMULATOR</p><h1>Welcome back</h1><p class=\"muted\">Sign in to manage your accounts and transfers.</p>");
        notice(body, message);
        body.append("<form method=post action=/login class=form-grid>").append(csrf(session))
                .append(field("Username", "username", "text", "", "autocomplete=\"username\" required maxlength=\"64\""))
                .append(field("Password", "password", "password", "", "autocomplete=\"current-password\" required maxlength=\"128\""))
                .append("<button class=\"button full\">Sign in</button></form><p class=\"muted\"><a href=/reset-password>Reset password with an administrator-issued code</a></p><p class=\"muted\">New here? <a href=/register>Create a customer account</a></p></section><div class=\"auth-aside\"><p class=\"eyebrow\">BUILT FOR CONSISTENCY</p><h2>Every transfer is handled atomically.</h2><p>Secure account access, clear history, and concurrent transaction processing.</p></div></main>");
        return page("Sign in", body.toString());
    }

    private String registerPage(Session session, String message) {
        StringBuilder body = new StringBuilder("<main class=\"auth-layout\"><section class=\"auth-card\"><p class=\"eyebrow\">CUSTOMER REGISTRATION</p><h1>Create account access</h1><p class=\"muted\">Choose a username and a password with at least 12 characters.</p>");
        notice(body, message);
        body.append("<form method=post action=/register class=form-grid>").append(csrf(session))
                .append(field("Username", "username", "text", "", "autocomplete=\"username\" required minlength=\"3\" maxlength=\"64\""))
                .append(field("Password", "password", "password", "", "autocomplete=\"new-password\" required minlength=\"12\" maxlength=\"128\""))
                .append("<button class=\"button full\">Register</button></form><p class=\"muted\"><a href=/login>Return to sign in</a></p></section></main>");
        return page("Register", body.toString());
    }

    private String resetPasswordPage(Session session, String message) {
        StringBuilder body = new StringBuilder("<main class=auth-layout><section class=auth-card><p class=eyebrow>ACCOUNT RECOVERY</p><h1>Reset password</h1><p class=muted>Enter your username and the unexpired, single-use reset code provided by an administrator.</p>");
        notice(body, message);
        body.append("<form method=post action=/reset-password class=form-grid>").append(csrf(session))
                .append(field("Username", "username", "text", "", "autocomplete=\"username\" required maxlength=\"64\""))
                .append(field("One-time reset code", "token", "text", "", "required maxlength=\"128\" autocomplete=\"one-time-code\""))
                .append(field("New password", "newPassword", "password", "", "required minlength=\"12\" maxlength=\"128\" autocomplete=\"new-password\""))
                .append("<button class=\"button full\">Reset password</button></form><p class=muted><a href=/login>Back to sign in</a></p></section></main>");
        return page("Reset password", body.toString());
    }

    private String accountTable(List<BankAccount> accounts, boolean showOwners) {
        StringBuilder out = new StringBuilder("<div class=\"table-wrap\"><table><thead><tr><th>Account</th>");
        if (showOwners) out.append("<th>Owner</th>");
        out.append("<th>Type</th><th>Status</th><th>Balance</th><th>Minimum</th></tr></thead><tbody>");
        for (BankAccount account : accounts) {
            out.append("<tr><td class=\"mono\"><a href=\"/account?number=").append(account.accountNumber()).append("\">")
                    .append(account.accountNumber()).append(" · Details</a></td>");
            if (showOwners) out.append("<td>").append(esc(account.ownerUsername())).append("</td>");
            out.append("<td>").append(account.type()).append("</td><td><span class=\"badge ").append(account.status().name().toLowerCase()).append("\">").append(account.status()).append("</span></td><td class=\"money balance\">")
                    .append(account.balance().toPlainString()).append("</td><td>").append(account.minimumBalance().toPlainString()).append("</td></tr>");
        }
        if (accounts.isEmpty()) out.append("<tr><td colspan=\"").append(showOwners ? "6" : "5").append("\" class=\"empty\">No accounts yet. Open your first account above.</td></tr>");
        return out.append("</tbody></table></div>").toString();
    }

    private String profilePage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        String displayName = context.auth().displayName(user);
        List<BankAccount> visibleAccounts = context.banking().accounts(user);
        BigDecimal combined = visibleAccounts.stream().map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        StringBuilder body = header(user, "Profile and security", "/dashboard");
        notice(body, query.get("notice"));
        body.append("<section class=\"panel profile-summary\"><p class=eyebrow>PROFILE</p><h2>Account access</h2><dl class=detail-grid>")
                .append(detail("Display name", displayName))
                .append(detail("Username", user.username())).append(detail("Role", user.role().toString()))
                .append(detail("Visible accounts", Integer.toString(visibleAccounts.size())))
                .append(detail("Combined balance", combined.toPlainString())).append("</dl></section>")
                .append("<section class=\"panel\"><p class=eyebrow>PROFILE</p><h2>Edit display name</h2><p class=muted>Your sign-in username stays the same.</p><form method=post action=/profile class=inline-form>")
                .append(csrf(session)).append(field("Display name", "displayName", "text", displayName,
                        "required minlength=\"1\" maxlength=\"80\" autocomplete=\"name\""))
                .append("<button class=\"button secondary\">Save profile</button></form></section>")
                .append("<section class=\"panel\"><p class=eyebrow>SECURITY</p><h2>Change password</h2><p class=muted>Use a unique password of at least 12 characters. Other active browser sessions are revoked after a successful change.</p><form method=post action=/password class=inline-form>")
                .append(csrf(session)).append(field("Current password", "currentPassword", "password", "", "required autocomplete=\"current-password\""))
                .append(field("New password", "newPassword", "password", "", "required minlength=\"12\" maxlength=\"128\" autocomplete=\"new-password\""))
                .append("<button class=\"button secondary\">Update password</button></form></section>");
        return page("Profile", body.toString());
    }

    private String detail(String label, String value) {
        return "<div class=detail-item><dt>" + esc(label) + "</dt><dd>" + esc(value) + "</dd></div>";
    }

    private String accountDetailsPage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        long number = parseLong(required(query, "number"));
        BankAccount account = context.banking().getAccount(number, user);
        TransactionPage activity = context.banking().statementPage(number, null, null, null, 0, 10, user);
        StringBuilder body = header(user, "Account details", "/dashboard#accounts");
        body.append("<section class=\"panel profile-summary\"><p class=eyebrow>ACCOUNT ").append(account.accountNumber())
                .append("</p><h2>").append(account.type()).append(" account</h2><dl class=detail-grid>")
                .append(detail("Owner", account.ownerUsername())).append(detail("Status", account.status().toString()))
                .append(detail("Current balance", account.balance().toPlainString()))
                .append(detail("Minimum balance", account.minimumBalance().toPlainString()))
                .append(detail("Opened", account.createdAt().atZone(ZoneId.systemDefault()).toString()))
                .append("</dl><div class=detail-actions><a class=button href=\"/statement?account=").append(account.accountNumber())
                .append("\">View full statement</a><a class=\"button secondary\" href=\"/statement.pdf?account=")
                .append(account.accountNumber()).append("\">Download PDF</a></div></section>")
                .append("<section class=\"panel\"><div class=section-head><div><p class=eyebrow>RECENT ACTIVITY</p><h2>Latest transactions</h2></div><a class=text-link href=\"/statement?account=")
                .append(account.accountNumber()).append("\">All account activity →</a></div>")
                .append(transactionTable(activity.transactions())).append(paginationControls(activity,
                        page -> "/statement?account=" + account.accountNumber() + "&page=" + page)).append("</section>");
        return page("Account details", body.toString());
    }

    private String transactionTable(List<TransactionRecord> transactions) {
        StringBuilder out = new StringBuilder("<div class=\"table-wrap\"><table><thead><tr><th>Transaction</th><th>Type</th><th>Status</th><th>From</th><th>To</th><th>Amount</th><th>When</th><th>Notes</th></tr></thead><tbody>");
        for (TransactionRecord tx : transactions) {
            String amountClass = switch (tx.type()) {
                case DEPOSIT -> "money credit";
                case WITHDRAW -> "money debit";
                default -> "money";
            };
            out.append("<tr><td class=\"mono\"><a href=\"/receipt.pdf?id=").append(encode(tx.id())).append("\">").append(esc(tx.id())).append(" · PDF</a></td><td>").append(tx.type()).append("</td><td><span class=\"badge ").append(tx.status().name().toLowerCase()).append("\">").append(tx.status())
                    .append("</span></td><td>").append(tx.sourceAccount() == null ? "—" : tx.sourceAccount()).append("</td><td>").append(tx.destinationAccount() == null ? "—" : tx.destinationAccount())
                    .append("</td><td class=\"").append(amountClass).append("\">").append(tx.amount().toPlainString()).append("</td><td>").append(esc(tx.createdAt().atZone(ZoneId.systemDefault()).toString())).append("</td><td>")
                    .append(esc(tx.failureReason() != null ? tx.failureReason() : tx.details() == null ? "" : tx.details())).append("</td></tr>");
        }
        if (transactions.isEmpty()) out.append("<tr><td colspan=\"8\" class=\"empty\">No transactions match those filters.</td></tr>");
        return out.append("</tbody></table></div>").toString();
    }

    private StringBuilder header(UserPrincipal user, String title, String back) {
        return new StringBuilder("<header class=\"page-head\"><div><p class=\"eyebrow\">BANKING SIMULATOR</p><h1>").append(esc(title)).append("</h1><p>Signed in as <strong>").append(esc(user.username())).append("</strong></p></div><a class=\"button secondary\" href=\"").append(back).append("\">Back</a></header>");
    }

    private String page(String title, String body) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>" + esc(title) + " · Banking</title>" +
                "<link rel=\"stylesheet\" href=\"/assets/app.css\"><script defer src=\"/assets/app.js\"></script></head><body><div class=\"shell\">" + body +
                "<dialog id=confirm-dialog class=confirm-dialog aria-labelledby=confirm-title aria-describedby=confirm-message><p class=eyebrow>CONFIRM ACTION</p><h2 id=confirm-title>Review transaction</h2><p id=confirm-message></p><div class=dialog-actions><button type=button class=\"button secondary\" data-confirm-cancel>Cancel</button><button type=button class=\"button\" data-confirm-accept>Confirm</button></div></dialog>" +
                "<footer>Core Java · JDBC · H2 · Concurrent transaction simulator</footer></div></body></html>";
    }

    private String errorPage(String message, String back) {
        return page("Request error", "<main class=\"auth-layout\"><section class=\"auth-card\"><p class=\"eyebrow\">REQUEST NOT COMPLETED</p><h1>Please check and try again</h1><div class=\"alert error\">" + esc(message == null ? "The request could not be completed." : message) + "</div><p><a class=\"button\" href=\"" + back + "\">Return</a></p></section></main>");
    }

    private void serveAsset(HttpExchange exchange, String path) throws IOException {
        String resource = switch (path) {
            case "/assets/app.css" -> "/web/app.css";
            case "/assets/app.js" -> "/web/app.js";
            default -> null;
        };
        if (resource == null) { sendHtml(exchange, 404, errorPage("Asset not found.", "/")); return; }
        try (var input = WebBankingApp.class.getResourceAsStream(resource)) {
            if (input == null) { sendHtml(exchange, 404, errorPage("Asset not found.", "/")); return; }
            byte[] bytes = input.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", resource.endsWith(".css") ? "text/css; charset=utf-8" : "text/javascript; charset=utf-8");
            securityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        }
    }

    private Session session(HttpExchange exchange) {
        cleanupExpiredSessions(System.currentTimeMillis());
        String cookie = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookie != null) {
            for (String part : cookie.split(";")) {
                String[] pair = part.trim().split("=", 2);
                if (pair.length == 2 && pair[0].equals("BANKSESSION")) {
                    Session existing = sessions.get(pair[1]);
                    if (existing != null && System.currentTimeMillis() - existing.lastAccess < SESSION_IDLE_MILLIS) {
                        existing.lastAccess = System.currentTimeMillis();
                        return existing;
                    }
                    if (existing != null) sessions.remove(existing.id, existing);
                }
            }
        }
        Session created = newSession();
        storeSession(created);
        setCookie(exchange, created.id);
        return created;
    }

    private void cleanupExpiredSessions(long now) {
        if (now < nextSessionCleanupAt) return;
        synchronized (this) {
            if (now < nextSessionCleanupAt) return;
            sessions.entrySet().removeIf(entry -> now - entry.getValue().lastAccess >= SESSION_IDLE_MILLIS);
            nextSessionCleanupAt = now + SESSION_CLEANUP_INTERVAL_MILLIS;
        }
    }

    private int revokeOtherSessions(String username, Session current) {
        int[] revoked = {0};
        sessions.forEach((id, candidate) -> {
            UserPrincipal principal = candidate.principal;
            if (candidate != current && principal != null && principal.username().equals(username)
                    && sessions.remove(id, candidate)) revoked[0]++;
        });
        return revoked[0];
    }

    private int revokeUserSessions(String username) {
        int[] revoked = {0};
        sessions.forEach((id, candidate) -> {
            UserPrincipal principal = candidate.principal;
            if (principal != null && principal.username().equalsIgnoreCase(username)
                    && sessions.remove(id, candidate)) revoked[0]++;
        });
        return revoked[0];
    }

    private Session newSession() {
        byte[] idBytes = new byte[32];
        byte[] tokenBytes = new byte[32];
        random.nextBytes(idBytes);
        random.nextBytes(tokenBytes);
        return new Session(Base64.getUrlEncoder().withoutPadding().encodeToString(idBytes), Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes));
    }

    private void rotateSession(HttpExchange exchange, Session old, UserPrincipal principal) {
        Session fresh = newSession();
        fresh.principal = principal;
        synchronized (sessions) {
            sessions.remove(old.id, old);
            List<Session> existing = sessions.values().stream().filter(candidate -> candidate.principal != null
                    && candidate.principal.username().equals(principal.username()))
                    .sorted(java.util.Comparator.comparingLong(candidate -> candidate.lastAccess)).toList();
            int excess = existing.size() - MAX_SESSIONS_PER_USER + 1;
            for (int i = 0; i < excess; i++) sessions.remove(existing.get(i).id, existing.get(i));
            storeSession(fresh);
        }
        setCookie(exchange, fresh.id);
    }

    private void storeSession(Session session) {
        synchronized (sessions) {
            if (sessions.size() >= MAX_ACTIVE_SESSIONS) {
                Session anonymous = sessions.values().stream().filter(candidate -> candidate.principal == null)
                        .min(java.util.Comparator.comparingLong(candidate -> candidate.lastAccess)).orElse(null);
                if (anonymous != null) sessions.remove(anonymous.id, anonymous);
                else throw new SessionCapacityException("The maximum number of active sessions has been reached. Try again later.");
            }
            sessions.put(session.id, session);
        }
    }

    private void setCookie(HttpExchange exchange, String id) {
        exchange.getResponseHeaders().add("Set-Cookie", "BANKSESSION=" + id + "; Path=/; HttpOnly; SameSite=Strict" + (secureCookies ? "; Secure" : ""));
    }

    private String csrf(Session session) { return "<input type=\"hidden\" name=\"csrf\" value=\"" + session.csrf + "\">"; }
    private String keyField() { return "<input type=\"hidden\" name=\"idempotencyKey\" value=\"" + UUID.randomUUID() + "\">"; }

    private void requireCsrf(Session session, String submitted) {
        if (submitted == null || !MessageDigest.isEqual(session.csrf.getBytes(StandardCharsets.UTF_8), submitted.getBytes(StandardCharsets.UTF_8)))
            throw new ValidationException("The form expired or could not be verified. Reload the page and try again.");
    }

    private UserPrincipal principal(Session session) {
        if (session.principal == null) throw new com.example.bank.exception.AuthorizationException("Please sign in to continue.");
        return session.principal;
    }

    private Map<String, String> form(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase().startsWith("application/x-www-form-urlencoded"))
            throw new ValidationException("Unsupported form encoding.");
        long declared = -1;
        try { declared = Long.parseLong(exchange.getRequestHeaders().getFirst("Content-Length")); }
        catch (Exception ignored) { }
        if (declared > MAX_FORM_BYTES) throw new ValidationException("The form is too large.");
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_FORM_BYTES + 1);
        if (bytes.length > MAX_FORM_BYTES) throw new ValidationException("The form is too large.");
        return decodeForm(new String(bytes, StandardCharsets.UTF_8));
    }

    private Map<String, String> query(HttpExchange exchange) { return decodeForm(exchange.getRequestURI().getRawQuery()); }

    private Map<String, String> decodeForm(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isBlank()) return result;
        for (String item : raw.split("&")) {
            String[] pair = item.split("=", 2);
            String key = decode(pair[0]);
            String value = pair.length == 2 ? decode(pair[1]) : "";
            if (result.putIfAbsent(key, value) != null) throw new ValidationException("Duplicate form field.");
        }
        return result;
    }

    private String decode(String value) { return URLDecoder.decode(value, StandardCharsets.UTF_8); }
    private String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private void sendHtml(HttpExchange exchange, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        securityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        securityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private void securityHeaders(HttpExchange exchange) {
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
        exchange.getResponseHeaders().set("Referrer-Policy", "same-origin");
        exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; form-action 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'");
    }

    private void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        securityHeaders(exchange);
        exchange.sendResponseHeaders(303, -1);
        exchange.close();
    }

    private void notice(StringBuilder out, String message) {
        if (message != null && !message.isBlank()) out.append("<div class=\"alert toast\" role=status aria-live=polite>").append(esc(message)).append("</div>");
    }

    private String field(String label, String name, String type, String value) { return field(label, name, type, value, ""); }
    private String field(String label, String name, String type, String value, String attributes) {
        return "<label>" + esc(label) + "<input type=\"" + type + "\" name=\"" + name + "\" value=\"" + esc(value) + "\" " + attributes + "></label>";
    }

    private String required(Map<String, String> values, String key) {
        String value = values.get(key);
        if (value == null || value.isBlank()) throw new ValidationException("Please complete all required fields.");
        return value.trim();
    }
    private long number(Map<String, String> values, String key) {
        try { return Long.parseLong(required(values, key)); }
        catch (NumberFormatException e) { throw new ValidationException("Enter a valid account number."); }
    }
    private BigDecimal decimal(Map<String, String> values, String key) {
        try { return new BigDecimal(required(values, key)); }
        catch (NumberFormatException e) { throw new ValidationException("Enter a valid amount."); }
    }
    private long parseLong(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (NumberFormatException e) { throw new ValidationException("Enter a valid account number."); }
    }
    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value.trim(), DATE); }
        catch (RuntimeException e) { throw new ValidationException("Enter a date in YYYY-MM-DD format."); }
    }
    private <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        try { return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (RuntimeException e) { throw new ValidationException("Choose a valid " + type.getSimpleName().toLowerCase() + "."); }
    }
    private char[] chars(String value) { return value == null ? new char[0] : value.toCharArray(); }
    private String esc(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    @Override public void close() {
        if (server != null) server.stop(1);
        workers.shutdown();
        try { if (!workers.awaitTermination(2, TimeUnit.SECONDS)) workers.shutdownNow(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); workers.shutdownNow(); }
        context.database().close();
    }

    private static final class Session {
        private final String id;
        private final String csrf;
        private volatile UserPrincipal principal;
        private volatile long lastAccess = System.currentTimeMillis();
        private volatile String flashNotice;
        private Session(String id, String csrf) { this.id = id; this.csrf = csrf; }
        private void setFlashNotice(String notice) { flashNotice = notice; }
        private String takeFlashNotice() {
            String notice = flashNotice;
            flashNotice = null;
            return notice;
        }
    }

    private static final class SessionCapacityException extends RuntimeException {
        private SessionCapacityException(String message) { super(message); }
    }
}
