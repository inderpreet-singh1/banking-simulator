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
import com.example.bank.service.AuthService.CustomerRegistrationData;
import com.example.bank.service.AuthService.RegistrationResult;
import com.example.bank.web.AdminPages;
import com.example.bank.web.CustomerPages;
import com.example.bank.web.ModulePages;
import com.example.bank.web.PublicPages;
import com.example.bank.web.WebUi;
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
    public static final String ASSET_VERSION = "2.0.6." + Long.toHexString(System.currentTimeMillis());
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
        context.startBackgroundJobs();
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
                    case "/personal" -> sendHtml(exchange, 200, page("Personal Banking", PublicPages.personalPage(context, session.principal != null)));
                    case "/business" -> sendHtml(exchange, 200, page("Business Banking", PublicPages.businessPage(context, session.principal != null)));
                    case "/wealth" -> sendHtml(exchange, 200, page("Wealth Management", PublicPages.wealthPage(context, session.principal != null)));
                    case "/about", "/about-us" -> sendHtml(exchange, 200, page("About Us", PublicPages.aboutPage(session.principal != null)));
                    case "/profile" -> sendAppPage(exchange, session, "My Profile", "/profile", query(exchange), u -> ModulePages.fullProfilePage(context, u, session.csrf));
                    case "/services" -> sendAppPage(exchange, session, "Services Directory", "/services", query(exchange), CustomerPages::servicesDirectory);
                    case "/apply" -> sendAppPage(exchange, session, "Apply Now", "/apply", query(exchange), u -> CustomerPages.applyNowHub());
                    case "/pay" -> sendAppPage(exchange, session, "Payments Hub", "/pay", query(exchange), u -> CustomerPages.payHub());
                    case "/accounts" -> sendAppPage(exchange, session, "My Accounts", "/accounts", query(exchange), u -> CustomerPages.accountsPage(context, u, session.csrf));
                    case "/open-account" -> sendAppPage(exchange, session, "Open Account", "/open-account", query(exchange), u -> CustomerPages.openAccountPage(context, u, session.csrf, query(exchange).get("type"), query(exchange).get("created")));
                    case "/send-money" -> sendAppPage(exchange, session, "Send Money", "/send-money", query(exchange), u -> CustomerPages.sendMoneyPage(context, u, session.csrf, query(exchange).get("to")));
                    case "/deposit" -> sendAppPage(exchange, session, "Deposit Money", "/deposit", query(exchange), u -> CustomerPages.depositPage(context, u, session.csrf, query(exchange).get("account")));
                    case "/withdraw" -> sendAppPage(exchange, session, "Withdraw Money", "/withdraw", query(exchange), u -> CustomerPages.withdrawPage(context, u, session.csrf, query(exchange).get("account")));
                    case "/transactions" -> sendAppPage(exchange, session, "Transaction Search", "/transactions", query(exchange), u -> CustomerPages.transactionSearchPage(context, u, query(exchange)));
                    case "/beneficiaries" -> sendAppPage(exchange, session, "Beneficiaries", "/beneficiaries", query(exchange), u -> CustomerPages.beneficiariesPage(context, u, session.csrf, query(exchange).get("q")));
                    case "/scheduled-transfers" -> sendAppPage(exchange, session, "Scheduled Transfers", "/scheduled-transfers", query(exchange), u -> CustomerPages.scheduledTransfersPage(context, u, session.csrf));
                    case "/notifications" -> sendAppPage(exchange, session, "Notifications", "/notifications", query(exchange), u -> CustomerPages.notificationsPage(context, u, session.csrf));
                    case "/support" -> sendAppPage(exchange, session, "Customer Support", "/support", query(exchange), u -> CustomerPages.supportPage(context, u, session.csrf));
                    case "/fd-rd" -> sendAppPage(exchange, session, "FD & RD", "/fd-rd", query(exchange), u -> ModulePages.fdRdPage(context, u, session.csrf));
                    case "/my-money" -> sendAppPage(exchange, session, "My Money", "/my-money", query(exchange), u -> ModulePages.myMoneyPage(context, u));
                    case "/credit-cards" -> sendAppPage(exchange, session, "Credit Cards", "/credit-cards", query(exchange), u -> ModulePages.creditCardsPage(context, u, session.csrf));
                    case "/loans" -> sendAppPage(exchange, session, "Loans", "/loans", query(exchange), u -> ModulePages.loansPage(context, u, session.csrf));
                    case "/insurance" -> sendAppPage(exchange, session, "Insurance", "/insurance", query(exchange), u -> ModulePages.insurancePage(context, u, session.csrf));
                    case "/safety-centre" -> sendAppPage(exchange, session, "Safety Centre", "/safety-centre", query(exchange), u -> ModulePages.safetyCentrePage(context, u, session.csrf));
                    case "/bill-pay" -> sendAppPage(exchange, session, "Bill Pay & Recharge", "/bill-pay", query(exchange), u -> ModulePages.billPayPage(context, u, session.csrf));
                    case "/cards-forex" -> sendAppPage(exchange, session, "Debit Card & Forex", "/cards-forex", query(exchange), u -> ModulePages.cardsForexPage(context, u, session.csrf));
                    case "/upi" -> sendAppPage(exchange, session, "BHIM UPI Simulator", "/upi", query(exchange), u -> ModulePages.upiPage(context, u, session.csrf));
                    case "/mutual-funds" -> sendAppPage(exchange, session, "Mutual Funds & SIP", "/mutual-funds", query(exchange), u -> ModulePages.mutualFundsPage(context, u, session.csrf));
                    case "/tax-reports" -> sendAppPage(exchange, session, "Tax & Reports", "/tax-reports", query(exchange), u -> ModulePages.taxReportsPage(context, u));
                    case "/admin" -> sendAdminPage(exchange, session, "Admin Dashboard", "/admin", query(exchange), u -> AdminPages.adminDashboard(context, u, session.csrf));
                    case "/admin/customers" -> sendAdminPage(exchange, session, "Customer Management", "/admin/customers", query(exchange), u -> AdminPages.customersPage(context, u, session.csrf, query(exchange).get("q")));
                    case "/admin/approvals" -> sendAdminPage(exchange, session, "Approvals Queue", "/admin/approvals", query(exchange), u -> AdminPages.approvalsPage(context, u, session.csrf));
                    case "/admin/audit" -> sendAdminPage(exchange, session, "Audit & Settings", "/admin/audit", query(exchange), u -> AdminPages.auditAndSettingsPage(context, u, session.csrf, query(exchange).get("user")));
                    case "/api/verify-recipient" -> verifyRecipientJson(exchange, session, query(exchange));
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
                case "/deposit" -> runWithPageError(exchange, "/deposit", () -> deposit(exchange, session, form));
                case "/withdraw" -> runWithPageError(exchange, "/withdraw", () -> withdraw(exchange, session, form));
                case "/transfer" -> runWithPageError(exchange, "/send-money", () -> transfer(exchange, session, form));
                case "/status" -> status(exchange, session, form);
                case "/reverse" -> reverse(exchange, session, form);
                case "/password" -> password(exchange, session, form);
                case "/profile" -> updateProfile(exchange, session, form);
                case "/fraud-alert" -> reviewFraudAlert(exchange, session, form);
                case "/fraud-rule" -> updateFraudRule(exchange, session, form);
                case "/password-reset/issue" -> issuePasswordReset(exchange, session, form);
                case "/accounts/close" -> runWithPageError(exchange, "/accounts", () -> closeAccount(exchange, session, form));
                case "/pin/set" -> runWithPageError(exchange, "/safety-centre", () -> setPin(exchange, session, form));
                case "/pin/change" -> runWithPageError(exchange, "/safety-centre", () -> changePin(exchange, session, form));
                case "/pin/reset" -> runWithPageError(exchange, "/safety-centre", () -> resetPin(exchange, session, form));
                case "/beneficiaries/add" -> runWithPageError(exchange, "/beneficiaries", () -> addBeneficiary(exchange, session, form));
                case "/beneficiaries/edit" -> runWithPageError(exchange, "/beneficiaries", () -> editBeneficiary(exchange, session, form));
                case "/beneficiaries/delete" -> runWithPageError(exchange, "/beneficiaries", () -> deleteBeneficiary(exchange, session, form));
                case "/beneficiaries/favorite" -> runWithPageError(exchange, "/beneficiaries", () -> favoriteBeneficiary(exchange, session, form));
                case "/beneficiaries/active" -> runWithPageError(exchange, "/beneficiaries", () -> activateBeneficiary(exchange, session, form));
                case "/beneficiaries/limit" -> runWithPageError(exchange, "/beneficiaries", () -> limitBeneficiary(exchange, session, form));
                case "/scheduled-transfers/create" -> runWithPageError(exchange, "/scheduled-transfers", () -> createScheduledTransfer(exchange, session, form));
                case "/scheduled-transfers/edit" -> runWithPageError(exchange, "/scheduled-transfers", () -> editScheduledTransfer(exchange, session, form));
                case "/scheduled-transfers/cancel" -> runWithPageError(exchange, "/scheduled-transfers", () -> cancelScheduledTransfer(exchange, session, form));
                case "/scheduled-transfers/pause" -> runWithPageError(exchange, "/scheduled-transfers", () -> pauseScheduledTransfer(exchange, session, form));
                case "/scheduled-transfers/resume" -> runWithPageError(exchange, "/scheduled-transfers", () -> resumeScheduledTransfer(exchange, session, form));
                case "/notifications/read" -> markNotificationRead(exchange, session, form);
                case "/notifications/read-all" -> markAllNotificationsRead(exchange, session);
                case "/support" -> runWithPageError(exchange, "/support", () -> submitSupport(exchange, session, form));
                case "/fd/open" -> runWithPageError(exchange, "/fd-rd", () -> openFd(exchange, session, form));
                case "/fd/close" -> runWithPageError(exchange, "/fd-rd", () -> closeFd(exchange, session, form));
                case "/rd/open" -> runWithPageError(exchange, "/fd-rd", () -> openRd(exchange, session, form));
                case "/rd/pay" -> runWithPageError(exchange, "/fd-rd", () -> payRd(exchange, session, form));
                case "/rd/close" -> runWithPageError(exchange, "/fd-rd", () -> closeRd(exchange, session, form));
                case "/credit-cards/apply" -> runWithPageError(exchange, "/credit-cards", () -> applyCreditCard(exchange, session, form));
                case "/credit-cards/spend" -> runWithPageError(exchange, "/credit-cards", () -> spendCreditCard(exchange, session, form));
                case "/credit-cards/pay" -> runWithPageError(exchange, "/credit-cards", () -> payCreditCard(exchange, session, form));
                case "/credit-cards/controls" -> runWithPageError(exchange, "/credit-cards", () -> controlsCreditCard(exchange, session, form));
                case "/loans/apply" -> runWithPageError(exchange, "/loans", () -> applyLoan(exchange, session, form));
                case "/loans/pay" -> runWithPageError(exchange, "/loans", () -> payLoan(exchange, session, form));
                case "/insurance/apply" -> runWithPageError(exchange, "/insurance", () -> applyInsurance(exchange, session, form));
                case "/bill-pay" -> runWithPageError(exchange, "/bill-pay", () -> payBill(exchange, session, form));
                case "/debit-cards/issue" -> runWithPageError(exchange, "/cards-forex", () -> issueDebitCard(exchange, session, form));
                case "/debit-cards/controls" -> runWithPageError(exchange, "/cards-forex", () -> controlsDebitCard(exchange, session, form));
                case "/forex/convert" -> runWithPageError(exchange, "/cards-forex", () -> convertForex(exchange, session, form));
                case "/upi/create" -> runWithPageError(exchange, "/upi", () -> createUpi(exchange, session, form));
                case "/upi/send" -> runWithPageError(exchange, "/upi", () -> sendUpi(exchange, session, form));
                case "/upi/request" -> runWithPageError(exchange, "/upi", () -> requestUpi(exchange, session, form));
                case "/upi/respond" -> runWithPageError(exchange, "/upi", () -> respondUpi(exchange, session, form));
                case "/mutual-funds/buy" -> runWithPageError(exchange, "/mutual-funds", () -> buyMutualFund(exchange, session, form));
                case "/mutual-funds/redeem" -> runWithPageError(exchange, "/mutual-funds", () -> redeemMutualFund(exchange, session, form));
                case "/mutual-funds/sip" -> runWithPageError(exchange, "/mutual-funds", () -> startSip(exchange, session, form));
                case "/admin/loans/review" -> reviewLoan(exchange, session, form);
                case "/admin/cards/review" -> reviewCard(exchange, session, form);
                case "/admin/insurance/review" -> reviewInsurance(exchange, session, form);
                case "/admin/settings" -> updateSystemSetting(exchange, session, form);
                case "/admin/forex-rate" -> updateForexRate(exchange, session, form);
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
        String requestedRole = form.getOrDefault("loginRole", "").trim().toLowerCase();
        try {
            UserPrincipal principal = context.auth().login(form.get("username"), chars(form.get("password")));

            // Phase 5: Role verification and strict role separation
            if ("admin".equals(requestedRole) && principal.role() != Role.ADMIN) {
                sendHtml(exchange, 401, loginPage(session, "Invalid admin credentials. Please check your username and password.", "admin"));
                return;
            }
            if ("customer".equals(requestedRole) && principal.role() == Role.ADMIN) {
                sendHtml(exchange, 401, loginPage(session, "This account has administrative privileges. Please use the Admin Login tab.", "customer"));
                return;
            }

            rotateSession(exchange, session, principal);
            if ("admin".equals(requestedRole)) {
                redirect(exchange, "/admin?notice=" + encode("Welcome to Admin Portal, " + principal.username() + "."));
            } else {
                redirect(exchange, "/dashboard?notice=" + encode("Welcome, " + principal.username() + "."));
            }
        } catch (BankException e) {
            String roleForPage = "admin".equals(requestedRole) ? "admin" : "customer";
            String errorMsg = "admin".equals(requestedRole)
                    ? "Invalid admin credentials. Please check your username and password."
                    : e.getMessage();
            sendHtml(exchange, 401, loginPage(session, errorMsg, roleForPage));
        }
    }

    private void register(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        boolean isMultiStep = form.containsKey("fullName") || form.containsKey("panNumber") || form.containsKey("mobile");
        try {
            if (isMultiStep) {
                String username = required(form, "username");
                String password = required(form, "password");
                String confirmPassword = form.get("confirmPassword");
                if (confirmPassword != null && !confirmPassword.isBlank() && !password.equals(confirmPassword)) {
                    throw new ValidationException("Passwords do not match.");
                }
                String fullName = required(form, "fullName");
                LocalDate dob = parseDate(form.get("dob"));
                if (dob == null) {
                    throw new ValidationException("Please provide a valid Date of Birth (YYYY-MM-DD).");
                }
                String email = form.get("email");
                String mobile = required(form, "mobile");
                String otp = form.get("otp");
                boolean mobileVerified = "true".equalsIgnoreCase(form.get("mobileVerified")) || "482915".equals(otp);
                String address = form.get("address");
                boolean hasForm60 = "true".equalsIgnoreCase(form.get("hasForm60")) || "FORM_60".equalsIgnoreCase(form.get("kycOption"));
                String panNumber = form.get("panNumber");
                String panName = form.get("panName");
                String ckycId = form.get("ckycId");
                String aadhaarNumber = form.get("aadhaarNumber");
                boolean aadhaarConsent = "true".equalsIgnoreCase(form.get("aadhaarConsent")) || form.containsKey("aadhaarConsent");
                AccountType accountType = "CURRENT".equalsIgnoreCase(form.get("accountType")) ? AccountType.CURRENT : AccountType.SAVINGS;
                String openBalStr = form.get("openingBalance");
                BigDecimal openingBalance;
                if (openBalStr == null || openBalStr.isBlank()) {
                    openingBalance = (accountType == AccountType.SAVINGS ? new BigDecimal("500.00") : BigDecimal.ZERO);
                } else {
                    try {
                        openingBalance = new BigDecimal(openBalStr.trim());
                    } catch (NumberFormatException e) {
                        throw new ValidationException("Opening deposit must be a valid monetary amount.");
                    }
                }
                String pinStr = form.get("pin");
                String confirmPinStr = form.get("confirmPin");
                char[] pin = (pinStr == null || pinStr.isBlank()) ? null : pinStr.toCharArray();
                char[] confirmPin = (confirmPinStr == null || confirmPinStr.isBlank()) ? null : confirmPinStr.toCharArray();

                CustomerRegistrationData regData = new CustomerRegistrationData(
                        username,
                        password.toCharArray(),
                        fullName,
                        dob,
                        email,
                        mobile,
                        mobileVerified,
                        address,
                        hasForm60,
                        panNumber,
                        panName,
                        ckycId,
                        aadhaarNumber,
                        aadhaarConsent,
                        accountType,
                        openingBalance,
                        pin,
                        confirmPin
                );
                RegistrationResult result = context.auth().registerCustomer(regData);
                sendHtml(exchange, 200, registrationSuccessPage(result, session));
            } else {
                context.auth().register(form.get("username"), chars(form.get("password")));
                sendHtml(exchange, 200, loginPage(session, "Registration complete. You can now sign in."));
            }
        } catch (BankException e) {
            sendHtml(exchange, 400, registerPage(session, e.getMessage(), isMultiStep ? form : null));
        }
    }

    private void logout(HttpExchange exchange, Session session) throws IOException {
        sessions.remove(session.id);
        Session fresh = newSession();
        storeSession(fresh);
        setCookie(exchange, fresh.id);
        redirect(exchange, "/login?notice=" + encode("You have signed out."));
    }

    @FunctionalInterface
    private interface PostAction { void run() throws IOException; }

    private void runWithPageError(HttpExchange exchange, String errorRedirectPath, PostAction action) throws IOException {
        try {
            action.run();
        } catch (com.example.bank.exception.AuthorizationException e) {
            throw e;
        } catch (BankException e) {
            redirect(exchange, errorRedirectPath + "?error=" + encode(e.getMessage()));
        }
    }

    private void createAccount(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        String owner = user.role() == Role.ADMIN ? required(form, "owner") : user.username();
        AccountType type = enumValue(AccountType.class, required(form, "type"));
        BigDecimal opening = decimal(form, "opening");
        String pin = form.get("pin");
        String confirmPin = form.get("confirmPin");
        String idempotencyKey = form.get("idempotencyKey");
        try {
            BankAccount created;
            if (user.role() == Role.CUSTOMER) {
                created = context.banking().createAccountWithPin(owner, type, opening, chars(pin), chars(confirmPin),
                        context.pins(), user, idempotencyKey);
            } else {
                created = context.banking().createAccount(owner, type, opening, user, idempotencyKey);
            }
            context.notifications().notify(owner, "TRANSACTION", "New Account Opened",
                    type + " account " + created.accountNumber() + " opened with initial balance ₹" + created.balance().toPlainString() + ".");
            redirect(exchange, "/open-account?created=" + created.accountNumber() + "&notice=" + encode("Account " + created.accountNumber() + " opened successfully."));
        } catch (BankException e) {
            redirect(exchange, "/open-account?type=" + encode(type.name()) + "&error=" + encode(e.getMessage()));
        }
    }

    private void deposit(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        long accountNo = number(form, "account");
        BigDecimal amount = decimal(form, "amount");
        String idempotencyKey = required(form, "idempotencyKey");
        String pinStr = form.get("pin");
        String createPin = form.get("createPin");
        String confirmPin = form.get("confirmPin");
        if ((pinStr == null || pinStr.isBlank()) && createPin != null && !createPin.isBlank()) {
            context.pins().setPin(user, chars(createPin), chars(confirmPin));
            pinStr = createPin;
        }
        TransactionRecord tx;
        if (form.containsKey("pin") || (createPin != null && !createPin.isBlank())) {
            tx = context.banking().depositWithPin(accountNo, amount,
                    form.get("description"), chars(pinStr), context.pins(), user, idempotencyKey);
        } else {
            tx = context.banking().deposit(accountNo, amount,
                    form.get("description"), user, idempotencyKey);
        }
        context.notifications().notify(user.username(), "TRANSACTION", "Deposit Completed",
                "Deposited " + tx.amount() + " into account " + tx.destinationAccount() + ".");
        redirect(exchange, "/transaction?id=" + encode(tx.id()) + "&notice=" + encode("Deposit completed."));
    }

    private void withdraw(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        long accountNo = number(form, "account");
        BigDecimal amount = decimal(form, "amount");
        String idempotencyKey = required(form, "idempotencyKey");
        String pinStr = form.get("pin");
        String createPin = form.get("createPin");
        String confirmPin = form.get("confirmPin");
        if ((pinStr == null || pinStr.isBlank()) && createPin != null && !createPin.isBlank()) {
            context.pins().setPin(user, chars(createPin), chars(confirmPin));
            pinStr = createPin;
        }
        TransactionRecord tx;
        if (form.containsKey("pin") || (createPin != null && !createPin.isBlank())) {
            tx = context.banking().withdrawWithPin(accountNo, amount,
                    form.get("description"), chars(pinStr), context.pins(), user, idempotencyKey);
        } else {
            tx = context.banking().withdraw(accountNo, amount,
                    form.get("description"), user, idempotencyKey);
        }
        context.notifications().notify(user.username(), "TRANSACTION", "Withdrawal Completed",
                "Withdrew " + tx.amount() + " from account " + tx.sourceAccount() + ".");
        redirect(exchange, "/transaction?id=" + encode(tx.id()) + "&notice=" + encode("Withdrawal completed."));
    }

    private void transfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        UserPrincipal user = principal(session);
        long source = number(form, "source");
        long destination = number(form, "destination");
        BigDecimal amount = decimal(form, "amount");
        String idempotencyKey = required(form, "idempotencyKey");
        String pin = form.get("pin");
        String createPin = form.get("createPin");
        String confirmPin = form.get("confirmPin");
        if ((pin == null || pin.isBlank()) && createPin != null && !createPin.isBlank()) {
            context.pins().setPin(user, chars(createPin), chars(confirmPin));
            pin = createPin;
        }
        TransactionRecord tx = context.banking().transferWithPin(source, destination,
                amount, form.get("description"), chars(pin), context.pins(), user, idempotencyKey);
        context.notifications().notify(user.username(), "TRANSACTION", "Transfer Sent",
                "Transferred " + tx.amount() + " from " + tx.sourceAccount() + " to " + tx.destinationAccount() + ".");
        redirect(exchange, "/transaction?id=" + encode(tx.id()) + "&notice=" + encode("Transfer completed."));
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
            boolean hasFullFields = form.containsKey("email") || form.containsKey("mobile") || form.containsKey("address");
            if (hasFullFields) {
                context.auth().updateProfile(principal(session), required(form, "displayName"),
                        form.get("email"), form.get("mobile"), form.get("address"),
                        "true".equals(form.get("notifyTx")),
                        "true".equals(form.get("notifySec")),
                        "true".equals(form.get("notifyUp")));
            } else {
                context.auth().updateDisplayName(principal(session), required(form, "displayName"));
            }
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
        String message = query.get("notice");
        if (message == null) message = session.takeFlashNotice();
        String content = CustomerPages.dashboard(context, user, session.csrf);
        if (user.role() == Role.ADMIN) {
            content = content + AdminPages.adminDashboard(context, user, session.csrf);
        }
        String displayName = context.auth().displayName(user);
        int unread = context.notifications().unreadCount(user);
        return WebUi.page("Dashboard", "/dashboard", user, displayName, unread, session.csrf, message, query.get("error"), content);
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
        List<BankAccount> accessibleAccounts = context.banking().accounts(user);
        TransactionPage result = context.banking().statementPage(account, from, through, status, pageNumber, 25, user);
        if (result.totalPages() > 0 && pageNumber >= result.totalPages()) {
            pageNumber = (int) Math.min(Integer.MAX_VALUE, result.totalPages() - 1);
            result = context.banking().statementPage(account, from, through, status, pageNumber, 25, user);
        }
        StatementSnapshot snapshot = context.banking().statementSnapshot(account, from, through, status, user);
        BankAccount selectedObj = account == null ? null : accessibleAccounts.stream()
                .filter(a -> a.accountNumber() == account).findFirst().orElse(null);

        StringBuilder body = new StringBuilder();
        body.append("<section class=\"panel statement-header-panel\">")
                .append("<div class=\"statement-header-row\">")
                .append("<div class=\"statement-header-main\">")
                .append("<p class=\"eyebrow\">ACCOUNT STATEMENTS</p>")
                .append("<div class=\"account-detail-title-row\">")
                .append("<h2>").append(selectedObj != null ? esc(selectedObj.type() + " Account Statement") : "Transaction Statements").append("</h2>");
        if (selectedObj != null) {
            body.append("<span class=\"acct-no-badge\">").append(selectedObj.accountNumber()).append("</span>")
                    .append("<span class=\"badge ").append(statusBadgeClass(selectedObj.status())).append(" account-status-pill\">")
                    .append(selectedObj.status()).append("</span>");
        }
        body.append("</div>");
        if (selectedObj != null) {
            String holderDisplay = holderDisplayName(user, selectedObj.ownerUsername());
            body.append("<p class=\"account-detail-holder\">Account Holder: <strong>").append(esc(holderDisplay)).append("</strong>");
            if (!holderDisplay.equals(selectedObj.ownerUsername())) {
                body.append(" <span class=\"muted\">(@").append(esc(selectedObj.ownerUsername())).append(")</span>");
            }
            body.append("</p>");
        } else {
            body.append("<p class=\"account-detail-holder\">Showing statements across <strong>")
                    .append(accessibleAccounts.size()).append("</strong> accessible account(s).</p>");
        }
        body.append("</div>")
                .append("<div class=\"statement-export-actions\">")
                .append("<a class=\"button secondary\" href=\"/accounts\">← Back to My Accounts</a>")
                .append("<a class=\"button secondary download-link\" href=\"").append(statementPdfUrl(account, from, through, status)).append("\">Download PDF statement</a>")
                .append("<a class=\"button secondary download-link\" href=\"").append(statementCsvUrl(account, from, through, status)).append("\">Export CSV</a>")
                .append("<a class=\"button secondary download-link\" href=\"").append(statementXlsxUrl(account, from, through, status)).append("\">Export Excel</a>")
                .append("</div></div></section>");

        String periodLabel = (from == null && through == null) ? "All statement dates"
                : (from == null ? "Through " + through : through == null ? "From " + from : from + " to " + through);
        body.append("<section class=\"kpi-grid four-col statement-summary-grid\">");
        if (selectedObj != null) {
            AccountStatementBalance stmtBal = snapshot.accountBalances().stream()
                    .filter(b -> b.accountNumber() == selectedObj.accountNumber())
                    .findFirst().orElse(null);
            BigDecimal openingBal = stmtBal != null ? stmtBal.openingBalance() : selectedObj.balance();
            BigDecimal closingBal = stmtBal != null ? stmtBal.closingBalance() : selectedObj.balance();
            body.append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">OPENING BALANCE</span></div>")
                    .append("<strong>").append(WebUi.money(openingBal)).append("</strong>")
                    .append("<span class=\"kpi-sub\">Before period start</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">CLOSING BALANCE</span></div>")
                    .append("<strong class=\"credit\">").append(WebUi.money(closingBal)).append("</strong>")
                    .append("<span class=\"kpi-sub\">").append(esc(periodLabel)).append("</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">AVAILABLE BALANCE</span></div>")
                    .append("<strong>").append(WebUi.money(selectedObj.balance())).append("</strong>")
                    .append("<span class=\"kpi-sub\">Min. balance: ").append(WebUi.money(selectedObj.minimumBalance())).append("</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">MATCHING TRANSACTIONS</span></div>")
                    .append("<strong>").append(result.totalRecords()).append("</strong>")
                    .append("<span class=\"kpi-sub\">").append(status == null ? "All statuses" : "Status: " + status).append("</span></div>");
        } else {
            BigDecimal combinedActive = accessibleAccounts.stream()
                    .filter(a -> a.status() == AccountStatus.ACTIVE)
                    .map(BankAccount::balance)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            body.append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">ACCOUNTS INCLUDED</span></div>")
                    .append("<strong>").append(accessibleAccounts.size()).append("</strong>")
                    .append("<span class=\"kpi-sub\">Combined view</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">ACTIVE BALANCE</span></div>")
                    .append("<strong class=\"credit\">").append(WebUi.money(combinedActive)).append("</strong>")
                    .append("<span class=\"kpi-sub\">Across active accounts</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">MATCHING TRANSACTIONS</span></div>")
                    .append("<strong>").append(result.totalRecords()).append("</strong>")
                    .append("<span class=\"kpi-sub\">").append(esc(periodLabel)).append("</span></div>")
                    .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">STATUS FILTER</span></div>")
                    .append("<strong>").append(status == null ? "All Statuses" : status.toString()).append("</strong>")
                    .append("<span class=\"kpi-sub\">Select account for ledger balance</span></div>");
        }
        body.append("</section>");

        boolean hasFilters = account != null || from != null || through != null || status != null;
        body.append("<section class=\"panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">LEDGER &amp; FILTERS</p><h2>Statement Ledger</h2></div>")
                .append("<span class=\"muted\">").append(esc(periodLabel)).append("</span></div>")
                .append("<form method=get action=/statement class=\"statement-filter-form\">");
        if (user.role() == Role.CUSTOMER) {
            body.append("<label>Account<select name=account><option value=\"\">All My Accounts</option>");
            for (BankAccount a : accessibleAccounts) {
                boolean sel = account != null && account == a.accountNumber();
                body.append("<option value=\"").append(a.accountNumber()).append("\"").append(sel ? " selected" : "").append(">")
                        .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(WebUi.moneyPlain(a.balance())).append(")</option>");
            }
            body.append("</select></label>");
        } else {
            body.append(field("Account (blank for all)", "account", "number", selectedAccount));
        }
        body.append(field("From", "from", "date", from == null ? "" : from.toString()))
                .append(field("Through", "through", "date", through == null ? "" : through.toString()))
                .append("<label>Status<select name=status><option value=\"\">Any status</option>");
        for (TransactionStatus item : TransactionStatus.values()) body.append("<option").append(item == status ? " selected" : "").append(">").append(item).append("</option>");
        body.append("</select></label><div class=\"statement-filter-actions\"><button class=\"button\">Filter</button>");
        if (hasFilters) {
            body.append("<a class=\"button secondary\" href=\"/statement\">Reset</a>");
        }
        body.append("</div></form>")
                .append(statementLedgerTable(result.transactions(), account, accessibleAccounts, snapshot.runningBalances()))
                .append(paginationControls(result, page -> statementPageUrl(account, from, through, status, page)))
                .append("</section>");
        return wrapWebPage(session, "Statements", "/statement", body.toString());
    }

    private String statementLedgerTable(List<TransactionRecord> transactions, Long focusedAccount,
                                        List<BankAccount> accessibleAccounts, Map<String, BigDecimal> runningBalances) {
        java.util.Set<Long> ownedNumbers = new java.util.HashSet<>();
        for (BankAccount acc : accessibleAccounts) ownedNumbers.add(acc.accountNumber());
        StringBuilder out = new StringBuilder("<div class=\"table-wrap\"><table class=\"statement-ledger-table\"><thead><tr>")
                .append("<th>Transaction ID</th><th>Date &amp; Time</th><th>Description</th>")
                .append("<th class=\"num-col\">Debit</th><th class=\"num-col\">Credit</th><th class=\"num-col\">Closing Balance</th><th>Status</th>")
                .append("</tr></thead><tbody>");
        for (TransactionRecord tx : transactions) {
            String shortId = tx.id().substring(0, Math.min(8, tx.id().length()));
            boolean isSuccess = tx.status() != TransactionStatus.FAILED;
            boolean isDebit = false;
            boolean isCredit = false;
            if (isSuccess) {
                switch (tx.type()) {
                    case OPEN_ACCOUNT, DEPOSIT -> isCredit = true;
                    case WITHDRAW -> isDebit = true;
                    case TRANSFER, REVERSAL -> {
                        if (focusedAccount != null) {
                            isDebit = focusedAccount.equals(tx.sourceAccount());
                            isCredit = focusedAccount.equals(tx.destinationAccount());
                        } else {
                            boolean srcOwned = tx.sourceAccount() != null && ownedNumbers.contains(tx.sourceAccount());
                            boolean dstOwned = tx.destinationAccount() != null && ownedNumbers.contains(tx.destinationAccount());
                            if (srcOwned && !dstOwned) isDebit = true;
                            else if (!srcOwned && dstOwned) isCredit = true;
                            else {
                                isDebit = tx.sourceAccount() != null;
                                isCredit = tx.destinationAccount() != null;
                            }
                        }
                    }
                    case STATUS_CHANGE -> { /* Non-monetary status audit event */ }
                }
            }
            String route = switch (tx.type()) {
                case OPEN_ACCOUNT -> "Account Opening Credit · " + (tx.destinationAccount() == null ? "—" : "A/C " + tx.destinationAccount());
                case DEPOSIT -> "Cash / Direct Deposit → " + (tx.destinationAccount() == null ? "—" : "A/C " + tx.destinationAccount());
                case WITHDRAW -> "Cash Withdrawal ← " + (tx.sourceAccount() == null ? "—" : "A/C " + tx.sourceAccount());
                case TRANSFER -> {
                    String src = tx.sourceAccount() == null ? "—" : "A/C " + tx.sourceAccount();
                    String dst = tx.destinationAccount() == null ? "—" : "A/C " + tx.destinationAccount();
                    yield "Transfer · " + src + " → " + dst;
                }
                case REVERSAL -> {
                    String src = tx.sourceAccount() == null ? "—" : "A/C " + tx.sourceAccount();
                    String dst = tx.destinationAccount() == null ? "—" : "A/C " + tx.destinationAccount();
                    yield "Transaction Reversal · " + src + " → " + dst;
                }
                case STATUS_CHANGE -> {
                    Long targetAcct = tx.destinationAccount() != null ? tx.destinationAccount() : tx.sourceAccount();
                    yield "Account Status Update · " + (targetAcct == null ? "—" : "A/C " + targetAcct);
                }
            };
            String extraNote = tx.failureReason() != null && !tx.failureReason().isBlank()
                    ? tx.failureReason()
                    : (tx.details() != null && !tx.details().isBlank() ? tx.details() : "");

            out.append("<tr>")
                    .append("<td class=\"nowrap-cell\"><div class=\"stmt-tx-id\"><span class=\"mono stmt-tx-code\" title=\"")
                    .append(esc(tx.id())).append("\">").append(esc(shortId)).append("…</span>")
                    .append("<a class=\"tx-pdf-pill\" href=\"/receipt.pdf?id=").append(encode(tx.id())).append("\">PDF</a></div></td>")
                    .append("<td class=\"nowrap-cell\">").append(esc(WebUi.fmtTime(tx.createdAt()))).append("</td>")
                    .append("<td><div class=\"stmt-desc-title\">").append(esc(route)).append("</div>");
            if (!extraNote.isBlank()) {
                out.append("<div class=\"stmt-desc-note\">").append(esc(extraNote)).append("</div>");
            }
            out.append("</td>");
            if (isDebit) {
                out.append("<td class=\"num-col money debit nowrap-cell\">- ").append(WebUi.money(tx.amount())).append("</td>");
            } else {
                out.append("<td class=\"num-col muted\">—</td>");
            }
            if (isCredit) {
                out.append("<td class=\"num-col money credit nowrap-cell\">+ ").append(WebUi.money(tx.amount())).append("</td>");
            } else {
                out.append("<td class=\"num-col muted\">—</td>");
            }
            BigDecimal closingBal = (focusedAccount != null && runningBalances != null) ? runningBalances.get(tx.id()) : null;
            if (closingBal != null) {
                out.append("<td class=\"num-col stmt-running-bal nowrap-cell\"><strong>").append(WebUi.money(closingBal)).append("</strong></td>");
            } else {
                out.append("<td class=\"num-col muted\">—</td>");
            }
            out.append("<td class=\"nowrap-cell\"><span class=\"badge ").append(tx.status().name().toLowerCase()).append("\">")
                    .append(tx.status()).append("</span></td></tr>");
        }
        if (transactions.isEmpty()) {
            out.append("<tr><td colspan=\"7\" class=\"empty\">No transactions match those filters.</td></tr>");
        }
        return out.append("</tbody></table></div>").toString();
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
        return wrapWebPage(session, "Admin report", "/reports", body.toString());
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
        return wrapWebPage(session, "Ledger reconciliation", "/reconciliation", body.append("</section>").toString());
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
        return wrapWebPage(session, "Transaction lookup", "/transactions", body.toString());
    }

    private void statementPdf(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String accountText = query.getOrDefault("account", "");
        Long account = accountText.isBlank() ? null : parseLong(accountText);
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        StatementSnapshot snapshot = context.banking().statementSnapshot(account, from, through, status, user);
        List<TransactionRecord> exportRows = filteredExportRecords(query, user, account, from, through, status);
        StatementSnapshot effective = exportRows.size() == snapshot.transactions().size()
                ? snapshot : new StatementSnapshot(exportRows, snapshot.accountBalances(), snapshot.runningBalances());
        byte[] pdf = pdfs.statement(user.username(), account, from, through, status, effective);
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
        byte[] csv = csvs.transactions(filteredExportRecords(query, user, account, from, through, status));
        sendCsv(exchange, csv, "bank-statement-" + (account == null ? "all" : account) + ".csv");
    }

    private List<TransactionRecord> filteredExportRecords(Map<String, String> query, UserPrincipal user,
                                                            Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        boolean advanced = hasNonBlank(query, "txId") || hasNonBlank(query, "q") || hasNonBlank(query, "exact")
                || hasNonBlank(query, "min") || hasNonBlank(query, "max") || hasNonBlank(query, "type") || hasNonBlank(query, "sort");
        if (!advanced) return statementRecords(user, account, from, through, status);
        TransactionSearchCriteria criteria = new TransactionSearchCriteria(
                query.get("txId"), account, query.get("q"),
                hasNonBlank(query, "exact") ? new BigDecimal(query.get("exact").trim()) : null,
                hasNonBlank(query, "min") ? new BigDecimal(query.get("min").trim()) : null,
                hasNonBlank(query, "max") ? new BigDecimal(query.get("max").trim()) : null,
                from, through,
                hasNonBlank(query, "type") ? enumValue(TransactionType.class, query.get("type")) : null,
                status,
                hasNonBlank(query, "sort") ? TransactionSearchCriteria.SortOrder.valueOf(query.get("sort").trim()) : TransactionSearchCriteria.SortOrder.NEWEST,
                0, 100);
        return context.banking().searchTransactions(criteria, user).transactions();
    }

    private boolean hasNonBlank(Map<String, String> query, String key) {
        String v = query.get(key);
        return v != null && !v.isBlank();
    }

    private void statementXlsx(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        String accountText = query.getOrDefault("account", "");
        Long account = accountText.isBlank() ? null : parseLong(accountText);
        LocalDate from = parseDate(query.get("from"));
        LocalDate through = parseDate(query.get("through"));
        TransactionStatus status = query.getOrDefault("status", "").isBlank() ? null : enumValue(TransactionStatus.class, query.get("status"));
        sendXlsx(exchange, excels.transactions(filteredExportRecords(query, user, account, from, through, status)),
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
        return loginPage(session, message, "customer");
    }

    private String loginPage(Session session, String message, String selectedRole) {
        boolean isAdmin = "admin".equalsIgnoreCase(selectedRole);
        StringBuilder body = new StringBuilder("<div class=\"auth-viewport\">");
        
        // Premium Navigation Header
        body.append(PublicPages.authTopbar(null, session.principal != null));
        
        body.append("<main class=\"auth-stage\">");
        
        // Left Column: Hero Content
        body.append("<section class=\"auth-col-promo\">");
        body.append("<div class=\"hero-accent-bar\"></div>");
        body.append("<h1 class=\"auth-headline\">Banking made<br><span class=\"cyan-highlight\">simpler.</span></h1>");
        body.append("<p class=\"auth-lead\">Your finances, your control. Experience smarter and seamless digital banking.</p>");
        body.append("<div class=\"auth-feature-list\">");
        
        // Feature 1: Secure Transactions (Shield with checkmark)
        body.append("<div class=\"auth-feature-item\">");
        body.append("<div class=\"feature-item-icon\"><svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"#16C7E8\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><polyline points=\"9 12 11 14 15 10\"/></svg></div>");
        body.append("<div class=\"feature-item-content\"><div class=\"feature-item-title\">Secure Transactions</div><div class=\"feature-item-desc\">Your money and data are protected.</div></div>");
        body.append("</div>");
        
        // Feature 2: Smart Account Management (Credit card)
        body.append("<div class=\"auth-feature-item\">");
        body.append("<div class=\"feature-item-icon\"><svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"#16C7E8\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect x=\"2\" y=\"5\" width=\"20\" height=\"14\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/><line x1=\"6\" y1=\"15\" x2=\"10\" y2=\"15\"/></svg></div>");
        body.append("<div class=\"feature-item-content\"><div class=\"feature-item-title\">Smart Account Management</div><div class=\"feature-item-desc\">Manage accounts, transfers and payments easily.</div></div>");
        body.append("</div>");
        
        // Feature 3: Seamless Banking Experience (Lightning bolt)
        body.append("<div class=\"auth-feature-item\">");
        body.append("<div class=\"feature-item-icon\"><svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"#16C7E8\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg></div>");
        body.append("<div class=\"feature-item-content\"><div class=\"feature-item-title\">Seamless Banking Experience</div><div class=\"feature-item-desc\">Fast, reliable and convenient banking, anytime.</div></div>");
        body.append("</div>");
        
        body.append("</div></section>");

        // Right Column: Light Blue Glass Authentication Card
        body.append("<section class=\"auth-col-card\"><div class=\"auth-card-white auth-glass-panel\">");
        body.append("<div class=\"auth-tab-bar\">")
                .append("<button type=\"button\" class=\"auth-tab-btn").append(isAdmin ? "" : " active").append("\" data-tab-role=\"customer\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg> <span>Customer Login</span></button>")
                .append("<button type=\"button\" class=\"auth-tab-btn").append(isAdmin ? " active" : "").append("\" data-tab-role=\"admin\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/></svg> <span>Admin Login</span></button>")
                .append("</div>");
        body.append("<div class=\"auth-card-inner\"><h2>Welcome back</h2><p class=\"auth-subhead\">")
                .append(isAdmin ? "Sign in with administrator credentials for executive controls." : "Sign in to access your AVENOR BANK account.")
                .append("</p>");
        notice(body, message);
        body.append("<form method=\"post\" action=\"/login\" class=\"auth-login-form\" data-once>").append(csrf(session));
        body.append("<input type=\"hidden\" name=\"loginRole\" id=\"login-role-input\" value=\"").append(isAdmin ? "admin" : "customer").append("\">");
        body.append("<div class=\"field-wrap\"><label for=\"login-user\">Username</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg><input id=\"login-user\" name=\"username\" type=\"text\" autocomplete=\"username\" required maxlength=\"64\" placeholder=\"").append(isAdmin ? "Enter administrator username (e.g. admin)" : "Enter username").append("\"></div></div>");
        body.append("<div class=\"field-wrap\"><div class=\"field-label-split\"><label for=\"login-pass\">Password</label><a href=\"/reset-password\" class=\"field-link\">Forgot password?</a></div><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg><input id=\"login-pass\" name=\"password\" type=\"password\" autocomplete=\"current-password\" required maxlength=\"128\" placeholder=\"Enter password\"><button type=\"button\" class=\"pwd-toggle\" data-toggle-password aria-label=\"Show password\"><svg class=\"eye-icon\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg></button></div></div>");
        body.append("<div class=\"field-wrap-checkbox\"><label class=\"remember-lbl\"><input type=\"checkbox\" name=\"remember\"> <span>Remember this device</span></label></div>");
        body.append("<button class=\"button auth-royal-btn\" id=\"login-submit-btn\"><span>").append(isAdmin ? "Sign In as Admin" : "Sign In").append("</span> <span class=\"btn-arrow\">→</span></button>");
        body.append("</form>");
        body.append("<div class=\"auth-extra-links\"><p class=\"new-account-p\">New to AVENOR BANK? <a href=\"/register\" class=\"reg-link\">Create a Customer Account</a></p><p class=\"admin-reset-p\"><a href=\"/reset-password\" class=\"muted-link\">Reset password with an administrator-issued code</a></p></div>");
        body.append("</div></div></section>");
        body.append("</main></div>");
        return page("Sign In", body.toString());
    }

    private String registerPage(Session session, String message) {
        return registerPage(session, message, null);
    }

    private String val(Map<String, String> previous, String key, String fallback) {
        if (previous == null) return fallback;
        String v = previous.get(key);
        return v == null ? fallback : v;
    }

    private String registerPage(Session session, String message, Map<String, String> previous) {
        String maxAdultDob = LocalDate.now().minusYears(18).toString();
        String prevKycOpt = "FORM_60".equalsIgnoreCase(val(previous, "kycOption", "PAN")) || "true".equalsIgnoreCase(val(previous, "hasForm60", "")) ? "FORM_60" : "PAN";
        String prevAcctType = "CURRENT".equalsIgnoreCase(val(previous, "accountType", "SAVINGS")) ? "CURRENT" : "SAVINGS";
        String prevMobVerified = "true".equalsIgnoreCase(val(previous, "mobileVerified", "false")) || "482915".equals(val(previous, "otp", "")) ? "true" : "false";
        String defaultOpening = "CURRENT".equals(prevAcctType) ? "0.00" : "500.00";

        StringBuilder body = new StringBuilder("<div class=\"auth-viewport\">")
                .append(PublicPages.authTopbar(null, session.principal != null));
        body.append("<main class=\"auth-centered-stage\"><div class=\"auth-card-white reg-wizard-card\">");
        body.append("<div class=\"auth-card-inner\">");
        body.append("<div class=\"auth-badge\"><span class=\"badge-dot\"></span><span class=\"badge-label\">DIGITAL ONBOARDING · RBI COMPLIANT KYC</span></div>");
        body.append("<h2>Open Your Bank Account</h2><p class=\"auth-subhead\">Complete verified digital onboarding in 6 quick steps. Instant account activation upon KYC validation.</p>");
        if (message != null && !message.isBlank()) {
            body.append("<div class=\"alert error\" role=\"alert\" style=\"margin-bottom:16px\">").append(esc(message)).append("</div>");
        }
        body.append("<div id=\"wizardClientError\" class=\"alert error\" role=\"alert\" style=\"display:none;margin-bottom:16px\"></div>");

        // Step Indicator (1 to 6)
        body.append("<div class=\"reg-stepper\" id=\"regStepper\">")
                .append("<div class=\"step-node active\" id=\"node-1\"><div class=\"step-num\">1</div><span class=\"step-label\">Personal</span></div><div class=\"step-line\" id=\"line-1\"></div>")
                .append("<div class=\"step-node\" id=\"node-2\"><div class=\"step-num\">2</div><span class=\"step-label\">Mobile</span></div><div class=\"step-line\" id=\"line-2\"></div>")
                .append("<div class=\"step-node\" id=\"node-3\"><div class=\"step-num\">3</div><span class=\"step-label\">KYC</span></div><div class=\"step-line\" id=\"line-3\"></div>")
                .append("<div class=\"step-node\" id=\"node-4\"><div class=\"step-num\">4</div><span class=\"step-label\">Account</span></div><div class=\"step-line\" id=\"line-4\"></div>")
                .append("<div class=\"step-node\" id=\"node-5\"><div class=\"step-num\">5</div><span class=\"step-label\">Security</span></div><div class=\"step-line\" id=\"line-5\"></div>")
                .append("<div class=\"step-node\" id=\"node-6\"><div class=\"step-num\">6</div><span class=\"step-label\">Review</span></div>")
                .append("</div>");

        body.append("<form method=\"post\" action=/register id=\"regWizardForm\" class=\"auth-login-form\" autocomplete=\"off\" novalidate onsubmit=\"return submitRegWizard();\">").append(csrf(session));
        body.append("<input type=\"hidden\" name=\"mobileVerified\" id=\"mobileVerifiedHidden\" value=\"").append(prevMobVerified).append("\">");
        body.append("<input type=\"hidden\" name=\"accountType\" id=\"accountTypeHidden\" value=\"").append(prevAcctType).append("\">");
        body.append("<input type=\"hidden\" name=\"kycOption\" id=\"kycOptionHidden\" value=\"").append(prevKycOpt).append("\">");

        // STEP 1: Personal Info
        body.append("<div class=\"wizard-step-panel active\" data-step=\"1\">")
                .append("<div class=\"panel-title-row\"><h3>Step 1: Personal Information</h3><p>Enter your full legal identity details as appearing on official government documents.</p></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-fullname\">Full Legal Name *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg><input id=\"reg-fullname\" name=\"fullName\" type=\"text\" required minlength=\"2\" maxlength=\"80\" placeholder=\"e.g. Ramesh Chandra Sharma\" value=\"").append(esc(val(previous, "fullName", ""))).append("\"></div></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-dob\">Date of Birth *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect x=\"3\" y=\"4\" width=\"18\" height=\"18\" rx=\"2\" ry=\"2\"/><line x1=\"16\" y1=\"2\" x2=\"16\" y2=\"6\"/><line x1=\"8\" y1=\"2\" x2=\"8\" y2=\"6\"/><line x1=\"3\" y1=\"10\" x2=\"21\" y2=\"10\"/></svg><input id=\"reg-dob\" name=\"dob\" type=\"date\" required max=\"").append(maxAdultDob).append("\" value=\"").append(esc(val(previous, "dob", "1996-05-15"))).append("\"></div><small class=\"muted\">Applicant must be at least 18 years old (on or before ").append(maxAdultDob).append(").</small></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-email\">Email Address *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M4 4h16c1.1 0 2 .9 2 2v12c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2V6c0-1.1.9-2 2-2z\"/><polyline points=\"22,6 12,13 2,6\"/></svg><input id=\"reg-email\" name=\"email\" type=\"email\" required maxlength=\"120\" placeholder=\"name@example.com\" value=\"").append(esc(val(previous, "email", ""))).append("\"></div></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-address\">Permanent Residential Address *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z\"/><circle cx=\"12\" cy=\"10\" r=\"3\"/></svg><input id=\"reg-address\" name=\"address\" type=\"text\" required minlength=\"5\" maxlength=\"250\" placeholder=\"Flat / House No, Street, City, State, PIN\" value=\"").append(esc(val(previous, "address", ""))).append("\"></div></div>")
                .append("<div class=\"wizard-nav-btns\"><span class=\"muted\" style=\"font-size:0.8rem\">* All fields required</span><button type=\"button\" class=\"button auth-royal-btn\" onclick=\"wizardGo(2)\"><span>Next: Mobile Verification</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        // STEP 2: Mobile Verification
        body.append("<div class=\"wizard-step-panel\" data-step=\"2\">")
                .append("<div class=\"panel-title-row\"><h3>Step 2: Mobile Number &amp; OTP Verification</h3><p>RBI digital banking framework requires 2-factor verification of your mobile number.</p></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-mobile\">Indian Mobile Number (+91) *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"14\" height=\"20\" x=\"5\" y=\"2\" rx=\"2\" ry=\"2\"/><line x1=\"12\" y1=\"18\" x2=\"12.01\" y2=\"18\"/></svg><input id=\"reg-mobile\" name=\"mobile\" type=\"tel\" required maxlength=\"14\" placeholder=\"9876543210\" value=\"").append(esc(val(previous, "mobile", "9876543210"))).append("\"></div><small class=\"muted\">10 digits starting with 6, 7, 8, or 9.</small></div>")
                .append("<div class=\"demo-otp-box\">")
                .append("<div class=\"demo-otp-header\"><span class=\"demo-badge\">DEVELOPMENT / DEMO MODE</span><span class=\"demo-live-dot\"></span></div>")
                .append("<p class=\"demo-otp-text\">Simulated SMS Gateway: Your verification OTP is <strong class=\"demo-otp-code\">482915</strong></p>")
                .append("<button type=\"button\" class=\"button secondary\" id=\"btnFillDemoOtp\" style=\"font-size:0.8rem;padding:6px 12px;margin-top:4px\" onclick=\"fillDemoOtp()\">Auto-fill Demo OTP (482915)</button>")
                .append("</div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-otp\">Enter 6-Digit OTP</label><div class=\"input-container\" style=\"display:flex;gap:8px\"><input id=\"reg-otp\" name=\"otp\" type=\"text\" maxlength=\"6\" placeholder=\"482915\" value=\"").append(esc(val(previous, "otp", ""))).append("\" style=\"letter-spacing:0.2em;font-weight:700\"><button type=\"button\" class=\"button\" id=\"btnVerifyOtp\" onclick=\"verifyEnteredOtp()\" style=\"white-space:nowrap\">Verify OTP</button></div><div id=\"otpFeedback\" style=\"margin-top:6px\"></div></div>")
                .append("<div class=\"wizard-nav-btns\"><button type=\"button\" class=\"button secondary\" onclick=\"wizardGo(1)\">← Back</button><button type=\"button\" class=\"button auth-royal-btn\" id=\"step2NextBtn\" onclick=\"wizardGo(3)\"><span>Next: KYC Information</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        // STEP 3: KYC Information
        boolean prevIsF60 = "FORM_60".equals(prevKycOpt);
        body.append("<div class=\"wizard-step-panel\" data-step=\"3\">")
                .append("<div class=\"panel-title-row\"><h3>Step 3: Identity &amp; KYC Information</h3><p>Choose your identification method under RBI Know-Your-Customer master directions.</p></div>")
                .append("<div class=\"choice-cards-row\">")
                .append("<div class=\"choice-card").append(!prevIsF60 ? " selected" : "").append("\" id=\"card-pan\" onclick=\"selectKycMode('PAN')\"><span class=\"choice-card-tag\">RECOMMENDED</span><strong>PAN Card</strong><p>10-character Permanent Account Number. Instant simulated verification.</p></div>")
                .append("<div class=\"choice-card").append(prevIsF60 ? " selected" : "").append("\" id=\"card-form60\" onclick=\"selectKycMode('FORM_60')\"><span class=\"choice-card-tag\" style=\"background:#FFF7ED;color:#C2410C\">DECLARATION</span><strong>Form 60</strong><p>For individuals without a PAN whose income is below the taxable threshold.</p></div>")
                .append("</div>")
                // PAN Sub-panel
                .append("<div id=\"panSection\"").append(prevIsF60 ? " style=\"display:none\"" : "").append(">")
                .append("<div class=\"field-wrap\"><label for=\"reg-pan\">PAN Number (Permanent Account Number) *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg><input id=\"reg-pan\" name=\"panNumber\" type=\"text\" maxlength=\"10\" value=\"").append(esc(val(previous, "panNumber", ""))).append("\" style=\"text-transform:uppercase;font-weight:700;letter-spacing:0.1em\" placeholder=\"ABCDE1234F\" oninput=\"onPanInput(this)\"></div><div id=\"panValidationFeedback\" style=\"font-size:0.8rem;margin-top:4px;color:#64748B\">Format: 5 uppercase letters, 4 digits, 1 letter (e.g. ABCDE1234F).</div></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-panname\">Full Name as per PAN Card</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg><input id=\"reg-panname\" name=\"panName\" type=\"text\" maxlength=\"80\" value=\"").append(esc(val(previous, "panName", ""))).append("\" placeholder=\"Matches your PAN record\"></div></div>")
                .append("</div>")
                // Form 60 Sub-panel
                .append("<div id=\"form60Section\"").append(prevIsF60 ? "" : " style=\"display:none\"").append(">")
                .append("<div class=\"field-wrap\"><label style=\"display:flex;align-items:flex-start;gap:8px;font-size:0.84rem;cursor:pointer\"><input type=\"checkbox\" id=\"reg-hasform60\" name=\"hasForm60\" value=\"true\"").append(prevIsF60 ? " checked" : "").append(" style=\"margin-top:3px\"> <span>I hereby declare that my taxable income is below the statutory taxable limit and I do not possess a PAN card.</span></label></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-fathername\">Father / Guardian Legal Name</label><div class=\"input-container\"><input id=\"reg-fathername\" name=\"fatherName\" type=\"text\" maxlength=\"80\" value=\"").append(esc(val(previous, "fatherName", ""))).append("\" placeholder=\"Father or guardian full name\"></div></div>")
                .append("</div>")
                // CKYC Optional
                .append("<div class=\"field-wrap\" style=\"margin-top:14px\"><label for=\"reg-ckyc\">Central KYC Registry (CKYC) ID <span class=\"muted\">(Optional)</span></label><div class=\"input-container\"><input id=\"reg-ckyc\" name=\"ckycId\" type=\"text\" maxlength=\"14\" value=\"").append(esc(val(previous, "ckycId", ""))).append("\" placeholder=\"14-digit CKYC Identifier\"></div></div>")
                // Aadhaar e-KYC Optional
                .append("<div class=\"field-wrap\" style=\"background:#F8FAFC;border:1px solid #E2E8F0;border-radius:12px;padding:12px;margin-top:10px\">")
                .append("<label style=\"display:flex;align-items:flex-start;gap:8px;font-size:0.82rem;cursor:pointer;font-weight:600;color:#0B1E3F\"><input type=\"checkbox\" id=\"reg-aadhaarconsent\" name=\"aadhaarConsent\" value=\"true\"").append(previous != null && ("true".equalsIgnoreCase(previous.get("aadhaarConsent")) || previous.containsKey("aadhaarConsent")) ? " checked" : "").append(" style=\"margin-top:3px\"> <span>Authorize simulated Aadhaar e-KYC verification</span></label>")
                .append("<div id=\"aadhaarInputWrap\" style=\"margin-top:8px\"><label for=\"reg-aadhaar\" style=\"font-size:0.78rem\">Aadhaar Number (12 digits)</label><input id=\"reg-aadhaar\" name=\"aadhaarNumber\" type=\"text\" maxlength=\"12\" placeholder=\"•••• •••• ••••\" style=\"letter-spacing:0.1em\"><small class=\"muted\" style=\"display:block;margin-top:4px\">Privacy Guarantee: In compliance with UIDAI norms, full 12 digits are never persisted. Only the last 4 digits are retained.</small></div>")
                .append("</div>")
                .append("<div class=\"wizard-nav-btns\"><button type=\"button\" class=\"button secondary\" onclick=\"wizardGo(2)\">← Back</button><button type=\"button\" class=\"button auth-royal-btn\" onclick=\"wizardGo(4)\"><span>Next: Account Selection</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        // STEP 4: Account Selection
        boolean prevIsCur = "CURRENT".equals(prevAcctType);
        body.append("<div class=\"wizard-step-panel\" data-step=\"4\">")
                .append("<div class=\"panel-title-row\"><h3>Step 4: Select Primary Bank Account</h3><p>Every customer is permitted up to <strong>TWO bank accounts</strong> (1 Savings + 1 Current). Choose your primary account below:</p></div>")
                .append("<div class=\"choice-cards-row\">")
                .append("<div class=\"choice-card").append(!prevIsCur ? " selected" : "").append("\" id=\"card-savings\" onclick=\"selectAccountType('SAVINGS')\"><span class=\"choice-card-tag\">3.50% P.A. INTEREST</span><strong>Savings Account</strong><p>Minimum balance ₹500.00. Ideal for personal savings, salary, and daily digital transactions.</p></div>")
                .append("<div class=\"choice-card").append(prevIsCur ? " selected" : "").append("\" id=\"card-current\" onclick=\"selectAccountType('CURRENT')\"><span class=\"choice-card-tag\" style=\"background:#F3E8FF;color:#6B21A8\">ZERO MINIMUM</span><strong>Current Account</strong><p>No minimum balance requirement. Designed for commercial activity and high volume transactions.</p></div>")
                .append("</div>")
                .append("<div class=\"two-account-reminder-box\"><svg viewBox=\"0 0 24 24\" width=\"14\" height=\"14\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" style=\"vertical-align:middle;margin-right:4px\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"12\"/><line x1=\"12\" y1=\"8\" x2=\"12.01\" y2=\"8\"/></svg><strong>Two-Account Policy:</strong> You may open your second complementary account at any time from your customer dashboard once registered.</div>")
                .append("<div class=\"field-wrap\" style=\"margin-top:16px\"><label for=\"reg-opening\">Initial Opening Deposit (₹) *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><line x1=\"12\" y1=\"1\" x2=\"12\" y2=\"23\"/><path d=\"M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6\"/></svg><input id=\"reg-opening\" name=\"openingBalance\" type=\"number\" step=\"0.01\" min=\"0\" required value=\"").append(esc(val(previous, "openingBalance", defaultOpening))).append("\"></div><small id=\"openingHint\" class=\"muted\">Minimum opening deposit for Savings is ₹500.00.</small></div>")
                .append("<div class=\"wizard-nav-btns\"><button type=\"button\" class=\"button secondary\" onclick=\"wizardGo(3)\">← Back</button><button type=\"button\" class=\"button auth-royal-btn\" onclick=\"wizardGo(5)\"><span>Next: Login Credentials</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        // STEP 5: Login Credentials & Security
        body.append("<div class=\"wizard-step-panel\" data-step=\"5\">")
                .append("<div class=\"panel-title-row\"><h3>Step 5: Credentials &amp; Transaction PIN</h3><p>Establish independent security credentials for portal login and transaction authorization.</p></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-user\">Username *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg><input id=\"reg-user\" name=\"username\" type=\"text\" autocomplete=\"username\" required minlength=\"3\" maxlength=\"64\" value=\"").append(esc(val(previous, "username", ""))).append("\" placeholder=\"e.g. inderpreet.singh\" oninput=\"onUsernameInput(this)\"></div><div id=\"usernameFeedback\" style=\"font-size:0.8rem;margin-top:4px;color:#64748B\">3–64 characters: letters, digits, dots (.), dashes (-), or underscores (_). No spaces.</div></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-pass\">Password *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg><input id=\"reg-pass\" name=\"password\" type=\"password\" autocomplete=\"new-password\" required minlength=\"12\" maxlength=\"128\" placeholder=\"At least 12 characters\"><button type=\"button\" class=\"pwd-toggle\" data-toggle-password aria-label=\"Show password\"><svg class=\"eye-icon\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg></button></div><small class=\"muted\">At least 12 characters recommended.</small></div>")
                .append("<div class=\"field-wrap\"><label for=\"reg-passconf\">Confirm Password *</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg><input id=\"reg-passconf\" name=\"confirmPassword\" type=\"password\" autocomplete=\"new-password\" required minlength=\"12\" maxlength=\"128\" placeholder=\"Re-enter password\"></div></div>")
                .append("<div class=\"field-wrap\" style=\"background:#F8FAFC;border:1px solid #E2E8F0;border-radius:12px;padding:12px;margin-top:12px\">")
                .append("<label for=\"reg-pin\" style=\"font-weight:700;color:#0B1E3F\">Transaction PIN (4 to 6 Digits) <span class=\"muted\">(Recommended)</span></label>")
                .append("<div class=\"input-container\" style=\"margin-top:6px\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/></svg><input id=\"reg-pin\" name=\"pin\" type=\"password\" maxlength=\"6\" placeholder=\"4-6 numeric digits\" autocomplete=\"off\"></div>")
                .append("<label for=\"reg-pinconf\" style=\"font-size:0.78rem;margin-top:8px\">Confirm Transaction PIN</label>")
                .append("<div class=\"input-container\"><input id=\"reg-pinconf\" name=\"confirmPin\" type=\"password\" maxlength=\"6\" placeholder=\"Re-enter PIN\" autocomplete=\"off\"></div>")
                .append("<small class=\"muted\" style=\"display:block;margin-top:6px\">Security Separation: Your Password signs you into online banking; your Transaction PIN authorizes money transfers and payments.</small>")
                .append("</div>")
                .append("<div class=\"wizard-nav-btns\"><button type=\"button\" class=\"button secondary\" onclick=\"wizardGo(4)\">← Back</button><button type=\"button\" class=\"button auth-royal-btn\" onclick=\"wizardGo(6)\"><span>Next: Review Application</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        // STEP 6: Review & Final Submit
        body.append("<div class=\"wizard-step-panel\" data-step=\"6\">")
                .append("<div class=\"panel-title-row\"><h3>Step 6: Review &amp; Open Account</h3><p>Verify your details below before final submission to AVENOR BANK.</p></div>")
                .append("<div class=\"review-table-card\">")
                .append("<div class=\"review-row\"><span class=\"r-label\">Full Legal Name:</span><span class=\"r-val\" id=\"revName\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Date of Birth:</span><span class=\"r-val\" id=\"revDob\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Verified Mobile:</span><span class=\"r-val\" id=\"revMobile\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Email:</span><span class=\"r-val\" id=\"revEmail\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Residential Address:</span><span class=\"r-val\" id=\"revAddress\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">KYC Identification:</span><span class=\"r-val\" id=\"revKyc\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Selected Account:</span><span class=\"r-val\" id=\"revAccount\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Opening Deposit:</span><span class=\"r-val\" id=\"revDeposit\">-</span></div>")
                .append("<div class=\"review-row\"><span class=\"r-label\">Username:</span><span class=\"r-val\" id=\"revUser\">-</span></div>")
                .append("</div>")
                .append("<div class=\"field-wrap\"><label style=\"display:flex;align-items:flex-start;gap:8px;font-size:0.84rem;cursor:pointer\"><input type=\"checkbox\" id=\"reg-terms\" style=\"margin-top:3px\"> <span>I hereby declare that all information furnished is true, complete and accurate. I agree to comply with the Banking Terms, RBI KYC directions, and customer policies of AVENOR BANK.</span></label></div>")
                .append("<div class=\"wizard-nav-btns\"><button type=\"button\" class=\"button secondary\" onclick=\"wizardGo(5)\">← Back</button><button type=\"submit\" class=\"button auth-royal-btn\" id=\"finalSubmitBtn\"><span>Open Verified Bank Account</span> <span class=\"btn-arrow\">→</span></button></div>")
                .append("</div>");

        body.append("</form>");
        body.append("<div class=\"auth-extra-links\"><p class=\"new-account-p\">Already have an account? <a href=\"/login\" class=\"reg-link\">Return to sign in</a></p></div>");
        body.append("</div></div></main></div>");

        // Client-side JavaScript controller for the 6-step registration flow
        body.append("<script>\n")
                .append("var currentStep = 1;\n")
                .append("var isMobileVerified = ").append(prevMobVerified).append(";\n")
                .append("function clearWizardError() {\n")
                .append("  var box = document.getElementById('wizardClientError');\n")
                .append("  if (box) { box.style.display = 'none'; box.innerText = ''; }\n")
                .append("}\n")
                .append("function showWizardError(step, fieldId, msg) {\n")
                .append("  if (step !== currentStep) {\n")
                .append("    switchToStep(step);\n")
                .append("  }\n")
                .append("  var box = document.getElementById('wizardClientError');\n")
                .append("  if (box) {\n")
                .append("    box.innerText = msg;\n")
                .append("    box.style.display = 'block';\n")
                .append("    box.scrollIntoView({ behavior: 'smooth', block: 'nearest' });\n")
                .append("  }\n")
                .append("  if (fieldId) {\n")
                .append("    var el = document.getElementById(fieldId);\n")
                .append("    if (el) { el.focus(); }\n")
                .append("  }\n")
                .append("}\n")
                .append("function onUsernameInput(input) {\n")
                .append("  var val = input.value.trim();\n")
                .append("  var fb = document.getElementById('usernameFeedback');\n")
                .append("  if (!fb) return;\n")
                .append("  var re = /^[a-zA-Z0-9._-]{3,64}$/;\n")
                .append("  if (!val) {\n")
                .append("    fb.innerHTML = '3–64 characters: letters, digits, dots (.), dashes (-), or underscores (_). No spaces.';\n")
                .append("    fb.style.color = '#64748B';\n")
                .append("  } else if (!re.test(val)) {\n")
                .append("    var suggestion = val.toLowerCase().replace(/[^a-z0-9._-]+/g, '.').replace(/^\\.+|\\.+$/g, '');\n")
                .append("    fb.innerHTML = '<span style=\"color:#DC2626;font-weight:600\">No spaces or special symbols allowed.' + (suggestion.length >= 3 ? ' Try: <code>' + suggestion + '</code>' : '') + '</span>';\n")
                .append("  } else {\n")
                .append("    fb.innerHTML = '<span style=\"color:#059669;font-weight:600\">✓ Valid username format</span>';\n")
                .append("  }\n")
                .append("}\n")
                .append("function fillDemoOtp() {\n")
                .append("  document.getElementById('reg-otp').value = '482915';\n")
                .append("  verifyEnteredOtp();\n")
                .append("}\n")
                .append("function verifyEnteredOtp() {\n")
                .append("  var entered = document.getElementById('reg-otp').value.trim();\n")
                .append("  var fb = document.getElementById('otpFeedback');\n")
                .append("  if (entered === '482915') {\n")
                .append("    isMobileVerified = true;\n")
                .append("    document.getElementById('mobileVerifiedHidden').value = 'true';\n")
                .append("    fb.innerHTML = '<span class=\"verified-pill\">✓ Mobile Number Verified (+91)</span>';\n")
                .append("    document.getElementById('btnVerifyOtp').innerText = 'Verified ✓';\n")
                .append("    document.getElementById('btnVerifyOtp').disabled = true;\n")
                .append("    clearWizardError();\n")
                .append("  } else {\n")
                .append("    fb.innerHTML = '<span style=\"color:#DC2626;font-size:0.8rem;font-weight:600\">Invalid OTP. For demo mode, enter 482915.</span>';\n")
                .append("  }\n")
                .append("}\n")
                .append("function onPanInput(input) {\n")
                .append("  input.value = input.value.toUpperCase();\n")
                .append("  var fb = document.getElementById('panValidationFeedback');\n")
                .append("  var panRegex = /^[A-Z]{5}[0-9]{4}[A-Z]$/;\n")
                .append("  if (panRegex.test(input.value)) {\n")
                .append("    fb.innerHTML = '<span style=\"color:#059669;font-weight:600\">✓ Valid PAN format (Simulated Demo Verified)</span>';\n")
                .append("  } else {\n")
                .append("    fb.innerHTML = '<span style=\"color:#64748B\">Format: 5 letters, 4 digits, 1 letter (e.g. ABCDE1234F)</span>';\n")
                .append("  }\n")
                .append("}\n")
                .append("function selectKycMode(mode) {\n")
                .append("  document.getElementById('kycOptionHidden').value = mode;\n")
                .append("  var cardPan = document.getElementById('card-pan');\n")
                .append("  var cardF60 = document.getElementById('card-form60');\n")
                .append("  var secPan = document.getElementById('panSection');\n")
                .append("  var secF60 = document.getElementById('form60Section');\n")
                .append("  if (mode === 'PAN') {\n")
                .append("    cardPan.classList.add('selected');\n")
                .append("    cardF60.classList.remove('selected');\n")
                .append("    secPan.style.display = 'block';\n")
                .append("    secF60.style.display = 'none';\n")
                .append("  } else {\n")
                .append("    cardF60.classList.add('selected');\n")
                .append("    cardPan.classList.remove('selected');\n")
                .append("    secF60.style.display = 'block';\n")
                .append("    secPan.style.display = 'none';\n")
                .append("  }\n")
                .append("}\n")
                .append("function selectAccountType(type) {\n")
                .append("  document.getElementById('accountTypeHidden').value = type;\n")
                .append("  var cardSav = document.getElementById('card-savings');\n")
                .append("  var cardCur = document.getElementById('card-current');\n")
                .append("  var openInp = document.getElementById('reg-opening');\n")
                .append("  var hint = document.getElementById('openingHint');\n")
                .append("  if (type === 'SAVINGS') {\n")
                .append("    cardSav.classList.add('selected');\n")
                .append("    cardCur.classList.remove('selected');\n")
                .append("    if (parseFloat(openInp.value || '0') < 500) openInp.value = '500.00';\n")
                .append("    hint.innerText = 'Minimum opening deposit for Savings is ₹500.00.';\n")
                .append("  } else {\n")
                .append("    cardCur.classList.add('selected');\n")
                .append("    cardSav.classList.remove('selected');\n")
                .append("    if (parseFloat(openInp.value || '0') === 500) openInp.value = '0.00';\n")
                .append("    hint.innerText = 'Current Accounts feature zero minimum opening balance.';\n")
                .append("  }\n")
                .append("}\n")
                .append("function switchToStep(step) {\n")
                .append("  currentStep = step;\n")
                .append("  var panels = document.querySelectorAll('.wizard-step-panel');\n")
                .append("  panels.forEach(function(p) { p.classList.remove('active'); });\n")
                .append("  var target = document.querySelector('.wizard-step-panel[data-step=\"' + step + '\"]');\n")
                .append("  if (target) target.classList.add('active');\n")
                .append("  for (var i = 1; i <= 6; i++) {\n")
                .append("    var node = document.getElementById('node-' + i);\n")
                .append("    var line = document.getElementById('line-' + i);\n")
                .append("    if (!node) continue;\n")
                .append("    if (i < step) {\n")
                .append("      node.className = 'step-node completed';\n")
                .append("      if (line) line.className = 'step-line completed';\n")
                .append("    } else if (i === step) {\n")
                .append("      node.className = 'step-node active';\n")
                .append("      if (line) line.className = 'step-line';\n")
                .append("    } else {\n")
                .append("      node.className = 'step-node';\n")
                .append("      if (line) line.className = 'step-line';\n")
                .append("    }\n")
                .append("  }\n")
                .append("  if (step === 6) populateReview();\n")
                .append("}\n")
                .append("function wizardGo(step) {\n")
                .append("  clearWizardError();\n")
                .append("  if (step > currentStep) {\n")
                .append("    if (!validateStep(currentStep)) return;\n")
                .append("  }\n")
                .append("  switchToStep(step);\n")
                .append("  window.scrollTo({top: 0, behavior: 'smooth'});\n")
                .append("}\n")
                .append("function validateStep(s) {\n")
                .append("  if (s === 1) {\n")
                .append("    var name = document.getElementById('reg-fullname').value.trim();\n")
                .append("    var dobEl = document.getElementById('reg-dob');\n")
                .append("    var dob = dobEl.value.trim();\n")
                .append("    var maxDob = dobEl.getAttribute('max');\n")
                .append("    var email = document.getElementById('reg-email').value.trim();\n")
                .append("    var addr = document.getElementById('reg-address').value.trim();\n")
                .append("    if (name.length < 2) { showWizardError(1, 'reg-fullname', 'Please enter your full legal name (at least 2 characters).'); return false; }\n")
                .append("    if (!dob) { showWizardError(1, 'reg-dob', 'Please provide your date of birth.'); return false; }\n")
                .append("    if (maxDob && dob > maxDob) { showWizardError(1, 'reg-dob', 'Applicant must be at least 18 years old (Date of Birth must be on or before ' + maxDob + ').'); return false; }\n")
                .append("    if (!/^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$/.test(email)) { showWizardError(1, 'reg-email', 'Please enter a valid email address.'); return false; }\n")
                .append("    if (addr.length < 5) { showWizardError(1, 'reg-address', 'Please enter your complete residential address (at least 5 characters).'); return false; }\n")
                .append("    return true;\n")
                .append("  }\n")
                .append("  if (s === 2) {\n")
                .append("    var mob = document.getElementById('reg-mobile').value.trim();\n")
                .append("    var fullMobRegex = /^(\\+?91[\\-\\s]?)?[6-9][0-9]{9}$/;\n")
                .append("    if (!fullMobRegex.test(mob)) {\n")
                .append("      showWizardError(2, 'reg-mobile', 'Please enter a valid 10-digit Indian mobile number starting with 6–9 (e.g. 9876543210).');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (!isMobileVerified && document.getElementById('reg-otp').value.trim() !== '482915') {\n")
                .append("      showWizardError(2, 'reg-otp', 'Please verify your mobile number using Demo OTP 482915.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    isMobileVerified = true;\n")
                .append("    document.getElementById('mobileVerifiedHidden').value = 'true';\n")
                .append("    return true;\n")
                .append("  }\n")
                .append("  if (s === 3) {\n")
                .append("    var mode = document.getElementById('kycOptionHidden').value;\n")
                .append("    if (mode === 'PAN') {\n")
                .append("      var pan = document.getElementById('reg-pan').value.trim().toUpperCase();\n")
                .append("      var panRegex = /^[A-Z]{5}[0-9]{4}[A-Z]$/;\n")
                .append("      if (!panRegex.test(pan)) {\n")
                .append("        showWizardError(3, 'reg-pan', 'Please enter a valid 10-character PAN in format ABCDE1234F (or select Form 60).');\n")
                .append("        return false;\n")
                .append("      }\n")
                .append("    } else {\n")
                .append("      var f60Check = document.getElementById('reg-hasform60');\n")
                .append("      if (!f60Check.checked) {\n")
                .append("        showWizardError(3, 'reg-hasform60', 'Please confirm the Form 60 taxable income declaration checkbox.');\n")
                .append("        return false;\n")
                .append("      }\n")
                .append("    }\n")
                .append("    var ckyc = document.getElementById('reg-ckyc').value.trim();\n")
                .append("    if (ckyc.length > 0 && !/^[0-9]{14}$/.test(ckyc)) {\n")
                .append("      showWizardError(3, 'reg-ckyc', 'CKYC ID must be exactly 14 numeric digits (or leave it blank).');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    var aadhaarConsent = document.getElementById('reg-aadhaarconsent').checked;\n")
                .append("    var aadhaarNum = document.getElementById('reg-aadhaar').value.replace(/[^0-9]/g, '');\n")
                .append("    if (aadhaarConsent && aadhaarNum.length > 0 && aadhaarNum.length !== 12 && aadhaarNum.length !== 4) {\n")
                .append("      showWizardError(3, 'reg-aadhaar', 'Please enter a valid 12-digit Aadhaar number for simulated e-KYC (or leave blank).');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    return true;\n")
                .append("  }\n")
                .append("  if (s === 4) {\n")
                .append("    var type = document.getElementById('accountTypeHidden').value;\n")
                .append("    var rawOpen = document.getElementById('reg-opening').value.trim();\n")
                .append("    var opening = Number(rawOpen);\n")
                .append("    if (!rawOpen || !isFinite(opening)) {\n")
                .append("      showWizardError(4, 'reg-opening', 'Please enter a valid opening deposit amount.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (type === 'SAVINGS' && opening < 500) {\n")
                .append("      showWizardError(4, 'reg-opening', 'Savings accounts require an opening deposit of at least ₹500.00.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (opening < 0) {\n")
                .append("      showWizardError(4, 'reg-opening', 'Opening deposit cannot be negative.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    return true;\n")
                .append("  }\n")
                .append("  if (s === 5) {\n")
                .append("    var u = document.getElementById('reg-user').value.trim();\n")
                .append("    var p = document.getElementById('reg-pass').value;\n")
                .append("    var pc = document.getElementById('reg-passconf').value;\n")
                .append("    var pin = document.getElementById('reg-pin').value.trim();\n")
                .append("    var pinc = document.getElementById('reg-pinconf').value.trim();\n")
                .append("    if (!/^[a-zA-Z0-9._-]{3,64}$/.test(u)) {\n")
                .append("      showWizardError(5, 'reg-user', 'Username must be 3–64 characters using only letters, digits, dots (.), dashes (-), or underscores (_) — spaces are not allowed.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (p.length < 12 || p.length > 128) {\n")
                .append("      showWizardError(5, 'reg-pass', 'Password must be 12 to 128 characters long.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (p !== pc) {\n")
                .append("      showWizardError(5, 'reg-passconf', 'Password and confirmation password do not match.');\n")
                .append("      return false;\n")
                .append("    }\n")
                .append("    if (pin.length > 0 || pinc.length > 0) {\n")
                .append("      if (!/^[0-9]{4,6}$/.test(pin)) {\n")
                .append("        showWizardError(5, 'reg-pin', 'Transaction PIN must be 4 to 6 numeric digits.');\n")
                .append("        return false;\n")
                .append("      }\n")
                .append("      if (pin !== pinc) {\n")
                .append("        showWizardError(5, 'reg-pinconf', 'Transaction PIN and confirmation PIN do not match.');\n")
                .append("        return false;\n")
                .append("      }\n")
                .append("    }\n")
                .append("    return true;\n")
                .append("  }\n")
                .append("  return true;\n")
                .append("}\n")
                .append("function submitRegWizard() {\n")
                .append("  clearWizardError();\n")
                .append("  for (var s = 1; s <= 5; s++) {\n")
                .append("    if (!validateStep(s)) return false;\n")
                .append("  }\n")
                .append("  var terms = document.getElementById('reg-terms');\n")
                .append("  if (!terms || !terms.checked) {\n")
                .append("    showWizardError(6, 'reg-terms', 'Please check the declaration box to agree to the Banking Terms and RBI KYC directions.');\n")
                .append("    return false;\n")
                .append("  }\n")
                .append("  var btn = document.getElementById('finalSubmitBtn');\n")
                .append("  if (btn) {\n")
                .append("    btn.disabled = true;\n")
                .append("    btn.innerHTML = '<span>Opening Verified Bank Account…</span>';\n")
                .append("  }\n")
                .append("  return true;\n")
                .append("}\n")
                .append("function populateReview() {\n")
                .append("  document.getElementById('revName').innerText = document.getElementById('reg-fullname').value.trim();\n")
                .append("  document.getElementById('revDob').innerText = document.getElementById('reg-dob').value;\n")
                .append("  var mobText = document.getElementById('reg-mobile').value.trim();\n")
                .append("  document.getElementById('revMobile').innerText = (mobText.indexOf('+91') === 0 ? mobText : '+91 ' + mobText) + ' (Verified ✓)';\n")
                .append("  document.getElementById('revEmail').innerText = document.getElementById('reg-email').value.trim();\n")
                .append("  document.getElementById('revAddress').innerText = document.getElementById('reg-address').value.trim();\n")
                .append("  var mode = document.getElementById('kycOptionHidden').value;\n")
                .append("  if (mode === 'PAN') {\n")
                .append("    var pan = document.getElementById('reg-pan').value.trim().toUpperCase();\n")
                .append("    var masked = pan.length >= 4 ? '••••••' + pan.slice(-4) : pan;\n")
                .append("    document.getElementById('revKyc').innerText = 'PAN: ' + masked + ' (Simulated Demo Verified)';\n")
                .append("  } else {\n")
                .append("    document.getElementById('revKyc').innerText = 'Form 60 Declaration';\n")
                .append("  }\n")
                .append("  var type = document.getElementById('accountTypeHidden').value;\n")
                .append("  document.getElementById('revAccount').innerText = type + ' Account';\n")
                .append("  document.getElementById('revDeposit').innerText = '₹' + parseFloat(document.getElementById('reg-opening').value || '0').toFixed(2);\n")
                .append("  document.getElementById('revUser').innerText = document.getElementById('reg-user').value.trim();\n")
                .append("}\n")
                .append("</script>\n");

        return page("Customer Registration", body.toString());
    }

    private String registrationSuccessPage(RegistrationResult result, Session session) {
        StringBuilder body = new StringBuilder("<div class=\"auth-viewport\">")
                .append(PublicPages.authTopbar(null, session.principal != null));
        body.append("<main class=\"auth-centered-stage\"><div class=\"auth-card-white reg-wizard-card success-card-stage\">");
        body.append("<div class=\"auth-card-inner\">");
        body.append("<div class=\"success-icon-badge\"><svg viewBox=\"0 0 24 24\" width=\"36\" height=\"36\" fill=\"none\" stroke=\"#00B4D8\" stroke-width=\"2.5\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M22 11.08V12a10 10 0 1 1-5.93-9.14\"/><polyline points=\"22 4 12 14.01 9 11.01\"/></svg></div>");
        body.append("<div class=\"auth-badge\" style=\"margin-top:10px\"><span class=\"badge-dot\"></span><span class=\"badge-label\">ONBOARDING COMPLETE · ACCOUNT ACTIVE</span></div>");
        body.append("<h2 style=\"text-align:center;margin-top:6px\">Welcome to AVENOR BANK</h2>");
        body.append("<p class=\"auth-subhead\" style=\"text-align:center;margin-bottom:20px\">Your customer profile has been registered and your primary bank account is activated.</p>");

        body.append("<div class=\"success-id-hero\">");
        body.append("<div class=\"id-hero-tag\">PERMANENT CUSTOMER IDENTIFIER</div>");
        body.append("<div class=\"id-hero-value\">").append(esc(result.customerId())).append("</div>");
        body.append("<p class=\"id-hero-hint\">Please record your Customer ID. You will use it for communications, branch services, and multi-account administration.</p>");
        body.append("</div>");

        body.append("<div class=\"success-details-grid\">");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">Account Number</span><strong>").append(result.accountNumber()).append("</strong></div>");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">Account Type</span><strong>").append(result.accountType()).append("</strong></div>");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">Opening Balance</span><strong style=\"color:#059669\">").append(WebUi.money(result.balance())).append("</strong></div>");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">KYC Status</span><strong style=\"color:#0284C7\">").append(esc(result.panStatus())).append("</strong></div>");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">Identification</span><span>").append(result.maskedPan() != null ? esc(result.maskedPan()) : "Form 60 Declared").append("</span></div>");
        body.append("<div class=\"success-detail-item\"><span class=\"label\">Verified Mobile</span><span>").append(esc(result.maskedMobile())).append(" ✓</span></div>");
        if (result.maskedAadhaar() != null) {
            body.append("<div class=\"success-detail-item\" style=\"grid-column:1/-1\"><span class=\"label\">Aadhaar e-KYC (Demo Mode)</span><span>••••-••••-").append(esc(result.maskedAadhaar())).append(" (Simulated Verified)</span></div>");
        }
        body.append("</div>");

        body.append("<div class=\"two-account-reminder-box\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" style=\"vertical-align:middle;margin-right:4px\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"12\"/><line x1=\"12\" y1=\"8\" x2=\"12.01\" y2=\"8\"/></svg><strong>Two-Account Limit Rule:</strong> You currently hold <strong>1 of 2</strong> maximum allowed accounts. You may open your second complementary ")
                .append(result.accountType() == AccountType.SAVINGS ? "Current Account (Zero Min)" : "Savings Account (Min ₹500)")
                .append(" directly from your dashboard at any time.</div>");

        body.append("<div style=\"margin-top:24px;text-align:center\"><a href=\"/login\" class=\"button auth-royal-btn\" style=\"display:inline-flex;align-items:center;justify-content:center;text-decoration:none\"><span>Proceed to Sign In</span> <span class=\"btn-arrow\">→</span></a></div>");
        body.append("</div></div></main></div>");
        return page("Registration Successful", body.toString());
    }

    private String resetPasswordPage(Session session, String message) {
        StringBuilder body = new StringBuilder("<div class=\"auth-viewport\">")
                .append(PublicPages.authTopbar(null, session.principal != null));
        body.append("<main class=\"auth-centered-stage\"><div class=\"auth-card-white form-card-wide\">");
        body.append("<div class=\"auth-card-inner\"><div class=\"auth-badge\"><span class=\"badge-dot\"></span><span class=\"badge-label\">ACCOUNT RECOVERY</span></div>");
        body.append("<h2>Reset Password</h2><p class=\"auth-subhead\">Enter your username and the unexpired, single-use reset code provided by an administrator.</p>");
        notice(body, message);
        body.append("<form method=\"post\" action=\"/reset-password\" class=\"auth-login-form\" data-once>").append(csrf(session));
        body.append("<div class=\"field-wrap\"><label for=\"rst-user\">Username</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg><input id=\"rst-user\" name=\"username\" type=\"text\" autocomplete=\"username\" required maxlength=\"64\" placeholder=\"Your registered username\"></div></div>");
        body.append("<div class=\"field-wrap\"><label for=\"rst-tok\">One-time Reset Code</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"12 6 12 12 14 14\"/></svg><input id=\"rst-tok\" name=\"token\" type=\"text\" required maxlength=\"128\" autocomplete=\"one-time-code\" placeholder=\"15-minute reset code\"></div></div>");
        body.append("<div class=\"field-wrap\"><label for=\"rst-pass\">New Password</label><div class=\"input-container\"><svg class=\"input-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg><input id=\"rst-pass\" name=\"newPassword\" type=\"password\" autocomplete=\"new-password\" required minlength=\"12\" maxlength=\"128\" placeholder=\"At least 12 characters\"><button type=\"button\" class=\"pwd-toggle\" data-toggle-password aria-label=\"Show password\"><svg class=\"eye-icon\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg></button></div></div>");
        body.append("<button class=\"button auth-royal-btn\"><span>Reset Password</span> <span class=\"btn-arrow\">→</span></button>");
        body.append("</form>");
        body.append("<div class=\"auth-extra-links\"><p class=\"new-account-p\"><a href=\"/login\" class=\"reg-link\">← Back to sign in</a></p></div>");
        body.append("</div></div></main></div>");
        return page("Reset Password", body.toString());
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

    private String holderDisplayName(UserPrincipal viewer, String ownerUsername) {
        if (viewer != null && ownerUsername != null && ownerUsername.equals(viewer.username())) {
            String dn = context.auth().displayName(viewer);
            if (dn != null && !dn.isBlank()) return dn;
        }
        return ownerUsername == null ? "" : ownerUsername;
    }

    private String statusBadgeClass(AccountStatus status) {
        return status == AccountStatus.ACTIVE ? "success"
                : status == AccountStatus.FROZEN ? "amber" : "failed";
    }

    private String accountDetailsPage(Session session, Map<String, String> query) {
        UserPrincipal user = principal(session);
        long number = parseLong(required(query, "number"));
        BankAccount account = context.banking().getAccount(number, user);
        TransactionPage activity = context.banking().statementPage(number, null, null, null, 0, 10, user);
        String holderDisplay = holderDisplayName(user, account.ownerUsername());
        boolean sameOwner = account.ownerUsername().equals(user.username());
        String holderWithHandle = !holderDisplay.equals(account.ownerUsername())
                ? holderDisplay + " (" + account.ownerUsername() + ")"
                : account.ownerUsername();
        String customerId = (sameOwner && user.customerId() != null && !user.customerId().isBlank())
                ? user.customerId() : null;
        String statusBadge = statusBadgeClass(account.status());
        String typeSubtitle = account.type() == AccountType.SAVINGS
                ? "Interest-bearing · Min ₹500.00"
                : "Operational · Zero minimum";

        StringBuilder body = new StringBuilder();
        body.append("<section class=\"panel account-detail-header-panel\">")
                .append("<div class=\"account-detail-header-row\">")
                .append("<div class=\"account-detail-header-main\">")
                .append("<p class=\"eyebrow\">ACCOUNT OVERVIEW</p>")
                .append("<div class=\"account-detail-title-row\">")
                .append("<h2>").append(account.type()).append(" Account</h2>")
                .append("<span class=\"acct-no-badge\">").append(account.accountNumber()).append("</span>")
                .append("<span class=\"badge ").append(statusBadge).append(" account-status-pill\">").append(account.status()).append("</span>")
                .append("</div>")
                .append("<p class=\"account-detail-holder\">Account Holder: <strong>").append(esc(holderDisplay)).append("</strong>");
        if (!holderDisplay.equals(account.ownerUsername())) {
            body.append(" <span class=\"muted\">(@").append(esc(account.ownerUsername())).append(")</span>");
        }
        body.append("</p></div>")
                .append("<div class=\"account-detail-header-actions\">")
                .append("<a class=\"button secondary\" href=\"/accounts\">← Back to My Accounts</a>")
                .append("</div></div></section>");

        body.append("<section class=\"kpi-grid four-col account-summary-kpis\">")
                .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">AVAILABLE BALANCE</span></div>")
                .append("<strong class=\"credit\">").append(WebUi.money(account.balance())).append("</strong>")
                .append("<span class=\"kpi-sub\">Min. balance: ").append(WebUi.money(account.minimumBalance())).append("</span></div>")
                .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">ACCOUNT NUMBER</span></div>")
                .append("<strong class=\"acct-no-badge acct-no-badge-card\">").append(account.accountNumber()).append("</strong>")
                .append("<span class=\"kpi-sub\">12-digit AVENOR account</span></div>")
                .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">ACCOUNT TYPE</span></div>")
                .append("<strong>").append(account.type()).append("</strong>")
                .append("<span class=\"kpi-sub\">").append(typeSubtitle).append("</span></div>")
                .append("<div class=\"stat\"><div class=\"stat-top\"><span class=\"muted\">ACCOUNT STATUS</span></div>")
                .append("<div class=\"kpi-status-value\"><span class=\"badge ").append(statusBadge).append(" account-status-pill\">").append(account.status()).append("</span></div>")
                .append("<span class=\"kpi-sub\">Opened ").append(esc(WebUi.fmtTime(account.createdAt()))).append("</span></div>")
                .append("</section>");

        body.append("<section class=\"panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">ACCOUNT SPECIFICATIONS</p><h2>Account Information</h2></div></div>")
                .append("<dl class=\"detail-grid\">")
                .append("<div class=\"detail-item\"><dt>Account Number</dt><dd><span class=\"acct-no-badge acct-no-badge-table\">").append(account.accountNumber()).append("</span></dd></div>")
                .append(detail("Account Holder", holderWithHandle))
                .append(detail("Username", account.ownerUsername()))
                .append(detail("Account Type", account.type().toString()))
                .append("<div class=\"detail-item\"><dt>Account Status</dt><dd><span class=\"badge ").append(statusBadge).append("\">").append(account.status()).append("</span></dd></div>")
                .append("<div class=\"detail-item\"><dt>Current balance</dt><dd class=\"credit\">").append(WebUi.money(account.balance())).append("</dd></div>")
                .append("<div class=\"detail-item\"><dt>Minimum balance</dt><dd>").append(WebUi.money(account.minimumBalance())).append("</dd></div>")
                .append(detail("Account Opening Date", WebUi.fmtTime(account.createdAt())));
        if (customerId != null) {
            body.append("<div class=\"detail-item\"><dt>Customer ID</dt><dd class=\"mono\">").append(esc(customerId)).append("</dd></div>");
        }
        body.append("</dl></section>");

        body.append("<section class=\"panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">ACCOUNT SERVICES</p><h2>Account Actions</h2></div></div>")
                .append("<div class=\"detail-actions\">")
                .append("<a class=\"button\" href=\"/statement?account=").append(account.accountNumber()).append("\">View Full Statement</a>")
                .append("<a class=\"button secondary download-link\" href=\"/statement.pdf?account=").append(account.accountNumber()).append("\">Download PDF</a>");
        if (account.status() == AccountStatus.ACTIVE) {
            body.append("<a class=\"button secondary\" href=\"/deposit?account=").append(account.accountNumber()).append("\">Deposit</a>")
                    .append("<a class=\"button secondary\" href=\"/withdraw?account=").append(account.accountNumber()).append("\">Withdraw</a>")
                    .append("<a class=\"button secondary\" href=\"/send-money\">Send Money</a>");
        }
        body.append("</div></section>")
                .append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">RECENT ACTIVITY</p><h2>Latest transactions</h2></div><a class=\"text-link\" href=\"/statement?account=")
                .append(account.accountNumber()).append("\">All account activity →</a></div>")
                .append(transactionTable(activity.transactions())).append(paginationControls(activity,
                        page -> "/statement?account=" + account.accountNumber() + "&page=" + page)).append("</section>");
        return wrapWebPage(session, "Account details", "/accounts", body.toString());
    }

    private String transactionTable(List<TransactionRecord> transactions) {
        StringBuilder out = new StringBuilder("<div class=\"table-wrap\"><table><thead><tr><th>Transaction</th><th>Type</th><th>Status</th><th>From</th><th>To</th><th>Amount</th><th>When</th><th>Notes</th></tr></thead><tbody>");
        for (TransactionRecord tx : transactions) {
            String amountClass = switch (tx.type()) {
                case DEPOSIT, OPEN_ACCOUNT -> "money credit";
                case WITHDRAW -> "money debit";
                default -> "money";
            };
            out.append("<tr><td class=\"mono\"><a href=\"/receipt.pdf?id=").append(encode(tx.id())).append("\">")
                    .append(esc(tx.id().substring(0, Math.min(8, tx.id().length())))).append("… · PDF</a></td><td>")
                    .append(tx.type()).append("</td><td><span class=\"badge ").append(tx.status().name().toLowerCase()).append("\">")
                    .append(tx.status()).append("</span></td><td>").append(tx.sourceAccount() == null ? "—" : tx.sourceAccount())
                    .append("</td><td>").append(tx.destinationAccount() == null ? "—" : tx.destinationAccount())
                    .append("</td><td class=\"").append(amountClass).append("\">").append(WebUi.money(tx.amount()))
                    .append("</td><td>").append(esc(WebUi.fmtTime(tx.createdAt()))).append("</td><td>")
                    .append(esc(tx.failureReason() != null ? tx.failureReason() : tx.details() == null ? "" : tx.details())).append("</td></tr>");
        }
        if (transactions.isEmpty()) out.append("<tr><td colspan=\"8\" class=\"empty\">No transactions match those filters.</td></tr>");
        return out.append("</tbody></table></div>").toString();
    }

    private StringBuilder header(UserPrincipal user, String title, String back) {
        return new StringBuilder("<header class=\"page-head\"><div><p class=\"eyebrow\">AVENOR BANK</p><h1>").append(esc(title)).append("</h1><p>Signed in as <strong>").append(esc(user.username())).append("</strong></p></div><a class=\"button secondary\" href=\"").append(back).append("\">Back</a></header>");
    }

    private String page(String title, String body) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
                "<title>" + esc(title) + " · AVENOR BANK</title>" +
                "<link rel=\"icon\" type=\"image/png\" href=\"/assets/avenor-symbol.png\">" +
                "<link rel=\"stylesheet\" href=\"/assets/app.css?v=" + ASSET_VERSION + "\"><script defer src=\"/assets/app.js?v=" + ASSET_VERSION + "\"></script></head><body>" +
                body +
                "<dialog id=\"confirm-dialog\" class=\"confirm-dialog\" aria-labelledby=\"confirm-title\" aria-describedby=\"confirm-message\"><p class=\"eyebrow\">CONFIRM ACTION</p><h2 id=\"confirm-title\">Review transaction</h2><p id=\"confirm-message\"></p><div class=\"dialog-actions\"><button type=\"button\" class=\"button secondary\" data-confirm-cancel>Cancel</button><button type=\"button\" class=\"button\" data-confirm-accept>Confirm</button></div></dialog>" +
                "</body></html>";
    }

    private String errorPage(String message, String back) {
        return page("Request error", "<main class=\"auth-viewport\"><div class=\"auth-centered-stage\"><section class=\"auth-card-white form-card-wide\"><div class=\"auth-card-inner\"><p class=\"eyebrow\">AVENOR BANK · SYSTEM NOTICE</p><h2>Please check and try again</h2><div class=\"alert error\">" + esc(message == null ? "The request could not be completed." : message) + "</div><p style=\"margin-top:20px\"><a class=\"button auth-royal-btn\" href=\"" + back + "\"><span>Return to Banking</span> <span class=\"btn-arrow\">→</span></a></p></div></section></div></main>");
    }

    private void serveAsset(HttpExchange exchange, String path) throws IOException {
        if (!path.startsWith("/assets/") || path.contains("..")) {
            sendHtml(exchange, 404, errorPage("Asset not found.", "/"));
            return;
        }
        String fileName = path.substring("/assets/".length());
        int q = fileName.indexOf('?');
        if (q >= 0) fileName = fileName.substring(0, q);
        String resource = "/web/" + fileName;
        String contentType = switch (fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT)) {
            case "css" -> "text/css; charset=utf-8";
            case "js" -> "text/javascript; charset=utf-8";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "svg" -> "image/svg+xml";
            case "webp" -> "image/webp";
            case "ico" -> "image/x-icon";
            default -> "application/octet-stream";
        };
        try (var input = WebBankingApp.class.getResourceAsStream(resource)) {
            if (input == null) { sendHtml(exchange, 404, errorPage("Asset not found: " + fileName, "/")); return; }
            byte[] bytes = input.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType);
            securityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-store, must-revalidate");
            exchange.getResponseHeaders().set("Pragma", "no-cache");
            exchange.getResponseHeaders().set("Expires", "0");
            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(bytes.length));
                exchange.sendResponseHeaders(200, -1);
                return;
            }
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
        exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com data:; script-src 'self' 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'");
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
    private LocalDate optionalDate(String value) { return value == null || value.isBlank() ? null : parseDate(value); }
    private Integer optionalInteger(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Integer.valueOf(value.trim()); }
        catch (NumberFormatException e) { throw new ValidationException("Enter a valid maximum payment count."); }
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
        context.stopBackgroundJobs();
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


    private String wrapWebPage(Session session, String title, String activePath, String contentHtml) {
        UserPrincipal user = session.principal;
        if (user == null) return page(title, contentHtml);
        String displayName = context.auth().displayName(user);
        int unread = context.notifications().unreadCount(user);
        return WebUi.page(title, activePath, user, displayName, unread, session.csrf, null, null, contentHtml);
    }

    private void sendAppPage(HttpExchange exchange, Session session, String title, String activePath,
                             Map<String, String> query, java.util.function.Function<UserPrincipal, String> renderer) throws IOException {
        UserPrincipal user = session.principal;
        if (user == null) { redirect(exchange, "/login"); return; }
        String message = query.get("notice");
        if (message == null) message = session.takeFlashNotice();
        String displayName = context.auth().displayName(user);
        int unread = context.notifications().unreadCount(user);
        sendHtml(exchange, 200, WebUi.page(title, activePath, user, displayName, unread, session.csrf, message, query.get("error"), renderer.apply(user)));
    }

    private void sendAdminPage(HttpExchange exchange, Session session, String title, String activePath,
                               Map<String, String> query, java.util.function.Function<UserPrincipal, String> renderer) throws IOException {
        UserPrincipal user = principal(session);
        if (user.role() != Role.ADMIN) throw new com.example.bank.exception.AuthorizationException("This page requires administrator access.");
        sendAppPage(exchange, session, title, activePath, query, renderer);
    }

    private void verifyRecipientJson(HttpExchange exchange, Session session, Map<String, String> query) throws IOException {
        UserPrincipal user = principal(session);
        long acct = Long.parseLong(required(query, "account"));
        var info = context.beneficiaries().verifyRecipient(acct, user);
        String json = "{\"accountNumber\":" + info.accountNumber() + ",\"displayName\":\"" + jsonEsc(info.displayName())
                + "\",\"accountType\":\"" + jsonEsc(info.accountType()) + "\",\"status\":\"" + jsonEsc(info.status()) + "\"}";
        sendJson(exchange, 200, json);
    }

    private String jsonEsc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void closeAccount(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.banking().closeAccount(number(form, "account"), principal(session));
        redirect(exchange, "/accounts?notice=" + encode("Account closed."));
    }

    private void setPin(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.pins().setPin(principal(session), chars(form.get("pin")), chars(form.get("confirmPin")));
        redirect(exchange, "/safety-centre?notice=" + encode("Transaction PIN configured."));
    }

    private void changePin(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.pins().changePin(principal(session), chars(form.get("currentPin")), chars(form.get("newPin")), chars(form.get("confirmPin")));
        redirect(exchange, "/safety-centre?notice=" + encode("Transaction PIN updated."));
    }

    private void resetPin(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.pins().resetPinWithPassword(principal(session), context.auth(), chars(form.get("accountPassword")),
                chars(form.get("newPin")), chars(form.get("confirmPin")));
        redirect(exchange, "/safety-centre?notice=" + encode("Transaction PIN reset."));
    }

    private void addBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().add(number(form, "account"), required(form, "nickname"), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Beneficiary saved."));
    }

    private void editBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().updateNickname(number(form, "id"), required(form, "nickname"), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Beneficiary nickname updated."));
    }

    private void deleteBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().delete(number(form, "id"), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Beneficiary removed."));
    }

    private void favoriteBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().setFavorite(number(form, "id"), "true".equals(form.get("favorite")), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Favorite status updated."));
    }

    private void activateBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().setActive(number(form, "id"), "true".equals(form.get("active")), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Beneficiary status updated."));
    }

    private void limitBeneficiary(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.beneficiaries().setDailyLimit(number(form, "id"), decimal(form, "limit"), principal(session));
        redirect(exchange, "/beneficiaries?notice=" + encode("Beneficiary daily limit updated."));
    }

    private void createScheduledTransfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.paymentSchedules().create(number(form, "account"), number(form, "beneficiaryId"), decimal(form, "amount"),
                form.get("remarks"), required(form, "frequency"), parseDate(form.get("startDate")), optionalDate(form.get("endDate")),
                optionalInteger(form.get("maxCount")), chars(form.get("pin")), principal(session));
        redirect(exchange, "/scheduled-transfers?notice=" + encode("Transfer schedule saved."));
    }

    private void editScheduledTransfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.paymentSchedules().edit(required(form, "id"), decimal(form, "amount"), form.get("remarks"), parseDate(form.get("startDate")),
                optionalDate(form.get("endDate")), optionalInteger(form.get("maxCount")), chars(form.get("pin")), principal(session));
        redirect(exchange, "/scheduled-transfers?notice=" + encode("Scheduled transfer updated."));
    }

    private void cancelScheduledTransfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.paymentSchedules().cancel(required(form, "id"), principal(session));
        redirect(exchange, "/scheduled-transfers?notice=" + encode("Scheduled transfer cancelled."));
    }

    private void pauseScheduledTransfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.paymentSchedules().pause(required(form, "id"), principal(session));
        redirect(exchange, "/scheduled-transfers?notice=" + encode("Recurring transfer paused."));
    }

    private void resumeScheduledTransfer(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.paymentSchedules().resume(required(form, "id"), principal(session));
        redirect(exchange, "/scheduled-transfers?notice=" + encode("Recurring transfer resumed."));
    }

    private void markNotificationRead(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.notifications().markRead(required(form, "id"), principal(session));
        redirect(exchange, "/notifications");
    }

    private void markAllNotificationsRead(HttpExchange exchange, Session session) throws IOException {
        context.notifications().markAllRead(principal(session));
        redirect(exchange, "/notifications?notice=" + encode("All notifications marked as read."));
    }

    private void submitSupport(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.taxReports().createTicket(form.get("category"), required(form, "subject"), required(form, "description"), principal(session));
        redirect(exchange, "/support?notice=" + encode("Support ticket submitted."));
    }

    private void openFd(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.deposits().openFd(number(form, "account"), decimal(form, "principal"), Integer.parseInt(required(form, "tenure")),
                chars(form.get("pin")), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/fd-rd?notice=" + encode("Fixed Deposit booked."));
    }

    private void closeFd(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.deposits().prematureCloseFd(required(form, "fdId"), principal(session));
        redirect(exchange, "/fd-rd?notice=" + encode("Fixed Deposit closed and payout credited."));
    }

    private void openRd(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.deposits().openRd(number(form, "account"), decimal(form, "installment"), Integer.parseInt(required(form, "tenure")),
                chars(form.get("pin")), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/fd-rd?notice=" + encode("Recurring Deposit started."));
    }

    private void payRd(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.deposits().payRdInstallment(required(form, "rdId"), principal(session));
        redirect(exchange, "/fd-rd?notice=" + encode("RD installment paid."));
    }

    private void closeRd(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.deposits().closeRd(required(form, "rdId"), principal(session));
        redirect(exchange, "/fd-rd?notice=" + encode("Recurring Deposit closed."));
    }

    private void applyCreditCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.creditCards().apply(required(form, "tier"), decimal(form, "limit"), principal(session));
        redirect(exchange, "/credit-cards?notice=" + encode("Credit card application submitted."));
    }

    private void spendCreditCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.creditCards().spend(required(form, "cardId"), required(form, "merchant"), "RETAIL", decimal(form, "amount"), principal(session));
        redirect(exchange, "/credit-cards?notice=" + encode("Card purchase recorded."));
    }

    private void payCreditCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.creditCards().payBill(required(form, "cardId"), number(form, "account"), decimal(form, "amount"),
                chars(form.get("pin")), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/credit-cards?notice=" + encode("Credit card bill paid."));
    }

    private void controlsCreditCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.creditCards().updateControls(required(form, "cardId"), decimal(form, "spendingLimit"),
                "true".equals(form.get("block")), principal(session));
        redirect(exchange, "/credit-cards?notice=" + encode("Card controls updated."));
    }

    private void applyLoan(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.loans().apply(number(form, "account"), required(form, "loanType"), decimal(form, "principal"),
                Integer.parseInt(required(form, "tenure")), principal(session));
        redirect(exchange, "/loans?notice=" + encode("Loan application submitted for admin review."));
    }

    private void payLoan(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.loans().payInstallment(required(form, "loanId"), decimal(form, "amount"),
                chars(form.get("pin")), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/loans?notice=" + encode("Loan payment recorded."));
    }

    private void applyInsurance(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.insurance().purchasePolicy(number(form, "account"), required(form, "type"), required(form, "planName"),
                decimal(form, "coverage"), Integer.parseInt(required(form, "age")), chars(form.get("pin")), principal(session));
        redirect(exchange, "/insurance?notice=" + encode("Simulated insurance policy recorded."));
    }

    private void payBill(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.billPay().payBill(number(form, "account"), required(form, "providerId"), required(form, "consumerId"),
                decimal(form, "amount"), chars(form.get("pin")), "true".equals(form.get("saveBiller")),
                form.get("nickname"), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/bill-pay?notice=" + encode("Bill payment completed."));
    }

    private void issueDebitCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.debitForex().issueOrGetCard(number(form, "account"), principal(session));
        redirect(exchange, "/cards-forex?notice=" + encode("Debit card ready."));
    }

    private void controlsDebitCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.debitForex().updateCardControls(required(form, "cardId"), required(form, "status"),
                decimal(form, "dailyLimit"), "true".equals(form.get("online")), "true".equals(form.get("international")), principal(session));
        redirect(exchange, "/cards-forex?notice=" + encode("Debit card controls updated."));
    }

    private void convertForex(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.debitForex().executeForex(number(form, "account"), required(form, "currency"),
                decimal(form, "foreignAmount"), required(form, "direction"), chars(form.get("pin")), principal(session));
        redirect(exchange, "/cards-forex?notice=" + encode("Forex simulation completed."));
    }

    private void createUpi(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.upi().createProfile(required(form, "handle"), number(form, "account"), principal(session));
        redirect(exchange, "/upi?notice=" + encode("Simulated UPI ID created."));
    }

    private void sendUpi(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.upi().sendMoney(required(form, "payerUpi"), required(form, "payeeUpi"), decimal(form, "amount"),
                form.get("note"), chars(form.get("pin")), principal(session), form.get("idempotencyKey"));
        redirect(exchange, "/upi?notice=" + encode("UPI payment sent."));
    }

    private void requestUpi(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.upi().requestMoney(required(form, "myUpi"), required(form, "fromUpi"), decimal(form, "amount"),
                "Collect request", principal(session));
        redirect(exchange, "/upi?notice=" + encode("UPI collect request sent."));
    }

    private void respondUpi(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.upi().respondCollectRequest(required(form, "upiTxId"), "true".equals(form.get("approve")),
                chars(form.get("pin")), principal(session));
        redirect(exchange, "/upi?notice=" + encode("UPI collect request updated."));
    }

    private void buyMutualFund(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.mutualFunds().buyUnits(number(form, "account"), required(form, "fundCode"), decimal(form, "amount"),
                chars(form.get("pin")), principal(session));
        redirect(exchange, "/mutual-funds?notice=" + encode("Mutual fund units purchased."));
    }

    private void redeemMutualFund(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.mutualFunds().redeemUnits(number(form, "account"), required(form, "fundCode"), decimal(form, "units"),
                chars(form.get("pin")), principal(session));
        redirect(exchange, "/mutual-funds?notice=" + encode("Mutual fund units redeemed."));
    }

    private void startSip(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.mutualFunds().startSip(number(form, "account"), required(form, "fundCode"), decimal(form, "amount"),
                Integer.parseInt(required(form, "duration")), chars(form.get("pin")), principal(session));
        redirect(exchange, "/mutual-funds?notice=" + encode("Monthly SIP started."));
    }

    private void reviewLoan(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.loans().review(required(form, "loanId"), "true".equals(form.get("approve")), null, principal(session));
        redirect(exchange, "/admin/approvals?notice=" + encode("Loan application reviewed."));
    }

    private void reviewCard(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.creditCards().reviewApplication(required(form, "cardId"), "true".equals(form.get("approve")), principal(session));
        redirect(exchange, "/admin/approvals?notice=" + encode("Credit card application reviewed."));
    }

    private void reviewInsurance(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.insurance().reviewPolicy(required(form, "policyId"), required(form, "status"), principal(session));
        redirect(exchange, "/admin/approvals?notice=" + encode("Insurance policy updated."));
    }

    private void updateSystemSetting(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.taxReports().updateSetting(required(form, "key"), required(form, "value"), principal(session));
        redirect(exchange, "/admin/audit?notice=" + encode("System setting saved."));
    }

    private void updateForexRate(HttpExchange exchange, Session session, Map<String, String> form) throws IOException {
        context.debitForex().updateRate(required(form, "currency"), decimal(form, "rate"), principal(session));
        redirect(exchange, "/admin/audit?notice=" + encode("Forex rate updated."));
    }
}
