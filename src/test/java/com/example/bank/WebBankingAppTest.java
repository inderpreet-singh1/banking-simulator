package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.dao.AccountDao;
import com.example.bank.model.AccountType;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionType;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.FraudDetectionService;
import com.example.bank.service.UserPrincipal;
import java.time.Duration;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class WebBankingAppTest {
    @Test
    void liveWebServerSupportsRegistrationAndSignedInDashboardOverHttp() throws Exception {
        Database database = new Database("jdbc:h2:mem:http_e2e_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        BankingContext context = new BankingContext(database, auth, new BankingService(database));
        WebBankingApp launched;
        try {
            launched = WebBankingApp.launch(context, "127.0.0.1", 0);
        } catch (IOException e) {
            if (hasCauseMessage(e, "Unable to establish loopback connection")) {
                Assumptions.abort("This test environment does not provide Java loopback networking.");
            }
            throw e;
        }
        try (WebBankingApp web = launched) {
            String base = "http://127.0.0.1:" + web.localPort();
            HttpResult loginPage = http(base, "/login", "GET", null, null);
            String token = inputValue(loginPage.body(), "csrf");
            HttpResult login = http(base, "/login", "POST",
                    fields("csrf", token, "username", "admin", "password", "AdminPass!2026"), loginPage.cookie());
            assertEquals(303, login.status());
            UserPrincipal admin = auth.login("admin", "AdminPass!2026".toCharArray());
            var account = context.banking().createAccount("admin", AccountType.CURRENT, new BigDecimal("100.00"), admin);
            context.banking().deposit(account.accountNumber(), new BigDecimal("10000.00"), admin, UUID.randomUUID().toString());
            HttpResult dashboard = http(base, "/dashboard", "GET", null, login.cookie());
            assertEquals(200, dashboard.status());
            assertTrue(dashboard.body().contains("Executive Banking Overview"));
            assertTrue(dashboard.body().contains("fraud-alert-filters"));
            HttpResult monitor = http(base, "/api/monitor", "GET", null, login.cookie());
            assertEquals(200, monitor.status());
            assertTrue(monitor.body().contains("fraudAnalytics"));
            assertTrue(monitor.body().contains("riskScore"));
        }
    }

    private HttpResult http(String base, String path, String method, String form, String cookie) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
        connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(3_000);
        connection.setReadTimeout(3_000);
        if (cookie != null) connection.setRequestProperty("Cookie", cookie);
        if (form != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(form.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = connection.getResponseCode();
        InputStream response = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String body = response == null ? "" : new String(response.readAllBytes(), StandardCharsets.UTF_8);
        String setCookie = connection.getHeaderField("Set-Cookie");
        connection.disconnect();
        String nextCookie = setCookie == null ? cookie : setCookie.substring(0, setCookie.indexOf(';'));
        return new HttpResult(status, body, nextCookie);
    }

    private record HttpResult(int status, String body, String cookie) { }

    private boolean hasCauseMessage(Throwable error, String message) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().contains(message)) return true;
        }
        return false;
    }

    @Test
    void browserRegistrationFormCreatesCustomerAndReportsDuplicateNames() throws Exception {
        Database database = new Database("jdbc:h2:mem:registration_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        BankingContext context = new BankingContext(database, auth, new BankingService(database));

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange registrationPage = request("GET", "/register", null, null);
            web.handle(registrationPage);
            String page = body(registrationPage);
            assertTrue(page.contains("action=/register"));
            String cookie = cookie(registrationPage);
            String csrf = inputValue(page, "csrf");
            String form = fields("csrf", csrf, "username", "newcustomer", "password", "NewCustomer!2026");

            FakeExchange created = request("POST", "/register", cookie, form);
            web.handle(created);
            assertEquals(200, created.getResponseCode());
            assertTrue(body(created).contains("Registration complete. You can now sign in."));
            UserPrincipal registered = auth.login("newcustomer", "NewCustomer!2026".toCharArray());
            assertEquals("newcustomer", registered.username());
            assertEquals(Role.CUSTOMER, registered.role());

            FakeExchange duplicate = request("POST", "/register", cookie, form);
            web.handle(duplicate);
            assertEquals(400, duplicate.getResponseCode());
            assertTrue(body(duplicate).contains("That username is already registered."));
        }
    }

    @Test
    void changingPasswordRevokesOtherBrowserSessions() throws Exception {
        Database database = new Database("jdbc:h2:mem:session_revoke_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.register("sessionuser", "SessionUser!2026".toCharArray());
        BankingContext context = new BankingContext(database, auth, new BankingService(database));

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange firstLoginPage = request("GET", "/", null, null);
            web.handle(firstLoginPage);
            FakeExchange firstLogin = request("POST", "/login", cookie(firstLoginPage),
                    fields("csrf", inputValue(body(firstLoginPage), "csrf"), "username", "sessionuser", "password", "SessionUser!2026"));
            web.handle(firstLogin);

            FakeExchange secondLoginPage = request("GET", "/", null, null);
            web.handle(secondLoginPage);
            FakeExchange secondLogin = request("POST", "/login", cookie(secondLoginPage),
                    fields("csrf", inputValue(body(secondLoginPage), "csrf"), "username", "sessionuser", "password", "SessionUser!2026"));
            web.handle(secondLogin);

            String activeCookie = cookie(firstLogin);
            FakeExchange dashboard = request("GET", "/dashboard", activeCookie, null);
            web.handle(dashboard);
            FakeExchange changePassword = request("POST", "/password", activeCookie,
                    fields("csrf", inputValue(body(dashboard), "csrf"), "currentPassword", "SessionUser!2026",
                            "newPassword", "SessionUserChanged!2026"));
            web.handle(changePassword);
            assertEquals(303, changePassword.getResponseCode());

            FakeExchange revokedDashboard = request("GET", "/dashboard", cookie(secondLogin), null);
            web.handle(revokedDashboard);
            assertTrue(body(revokedDashboard).contains("Welcome back"));
            assertEquals("sessionuser", auth.login("sessionuser", "SessionUserChanged!2026".toCharArray()).username());
        }
    }

    @Test
    void idleBrowserSessionExpiresAndIsRemovedFromTheSessionMap() throws Exception {
        Database database = new Database("jdbc:h2:mem:session_expiry_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.register("expiryuser", "ExpiryUser!2026".toCharArray());
        BankingContext context = new BankingContext(database, auth, new BankingService(database));

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange loginPage = request("GET", "/", null, null);
            web.handle(loginPage);
            FakeExchange login = request("POST", "/login", cookie(loginPage),
                    fields("csrf", inputValue(body(loginPage), "csrf"), "username", "expiryuser", "password", "ExpiryUser!2026"));
            web.handle(login);
            String activeCookie = cookie(login);
            String sessionId = activeCookie.substring("BANKSESSION=".length());

            java.lang.reflect.Field sessionsField = WebBankingApp.class.getDeclaredField("sessions");
            sessionsField.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String, Object> sessions = (Map<String, Object>) sessionsField.get(web);
            Object savedSession = sessions.get(sessionId);
            assertNotNull(savedSession);
            java.lang.reflect.Field lastAccess = savedSession.getClass().getDeclaredField("lastAccess");
            lastAccess.setAccessible(true);
            lastAccess.setLong(savedSession, System.currentTimeMillis() - Duration.ofMinutes(31).toMillis());

            FakeExchange expired = request("GET", "/dashboard", activeCookie, null);
            web.handle(expired);
            assertFalse(body(expired).contains("Your banking"), "An expired session must not continue to show the signed-in dashboard.");
            assertTrue(body(expired).contains("Welcome back"));
            assertFalse(sessions.containsKey(sessionId));
            assertNotNull(cookie(expired), "Expired sessions should receive a fresh anonymous session cookie.");
        }
    }

    @Test
    void browserProvidesMonitoringAnalyticsPdfAndExactlyOnceMoneyActions() throws Exception {
        Database database = new Database("jdbc:h2:mem:web_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.register("customer", "CustomerPass!2026".toCharArray());
        auth.seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        UserPrincipal customer = auth.login("customer", "CustomerPass!2026".toCharArray());
        FraudDetectionService fraud = new FraudDetectionService(database, new BigDecimal("1.00"), 100,
                Duration.ofMinutes(1), 20, Duration.ofMinutes(15), 20, Duration.ofMinutes(10));
        BankingService banking = new BankingService(database, new AccountDao(), fraud);
        var pins = new com.example.bank.service.PinService(database, null);
        var account = banking.createAccountWithPin("customer", AccountType.CURRENT, new BigDecimal("10.00"),
                "2468".toCharArray(), "2468".toCharArray(), pins, customer);
        BankingContext context = new BankingContext(database, auth, banking);

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange initial = request("GET", "/", null, null);
            web.handle(initial);
            String customerCookie = cookie(initial);
            String customerCsrf = inputValue(body(initial), "csrf");

            FakeExchange login = request("POST", "/login", customerCookie,
                    fields("csrf", customerCsrf, "username", "customer", "password", "CustomerPass!2026"));
            web.handle(login);
            customerCookie = cookie(login);

            FakeExchange dashboardResponse = request("GET", "/dashboard", customerCookie, null);
            web.handle(dashboardResponse);
            String dashboard = body(dashboardResponse);
            assertTrue(dashboard.contains("activity-chart"));
            assertTrue(dashboard.contains("href=\"/deposit\""));
            FakeExchange depositPage = request("GET", "/deposit", customerCookie, null);
            web.handle(depositPage);
            assertTrue(body(depositPage).contains("data-confirm-deposit"));
            FakeExchange withdrawPage = request("GET", "/withdraw", customerCookie, null);
            web.handle(withdrawPage);
            assertTrue(body(withdrawPage).contains("data-confirm-withdraw"));
            FakeExchange sendMoneyPage = request("GET", "/send-money", customerCookie, null);
            web.handle(sendMoneyPage);
            String sendMoneyHtml = body(sendMoneyPage);
            assertTrue(sendMoneyHtml.contains("data-confirm-transfer"));
            assertTrue(sendMoneyHtml.contains("send-hero-banner"));
            assertTrue(sendMoneyHtml.contains("send-stepper"));
            assertTrue(sendMoneyHtml.contains("send-recent-panel"));
            assertTrue(sendMoneyHtml.contains("send-quick-grid"));
            assertTrue(sendMoneyHtml.contains("verify-recipient-btn"));
            assertTrue(sendMoneyHtml.contains("beneficiary-picker"));
            assertTrue(dashboard.contains("confirm-dialog"));
            FakeExchange accountDetails = request("GET", "/account?number=" + account.accountNumber(), customerCookie, null);
            web.handle(accountDetails);
            assertEquals(200, accountDetails.getResponseCode());
            assertTrue(body(accountDetails).contains("Current balance"));
            assertTrue(body(accountDetails).contains("Latest transactions"));
            FakeExchange profile = request("GET", "/profile", customerCookie, null);
            web.handle(profile);
            assertEquals(200, profile.getResponseCode());
            String profileHtml = body(profile);
            assertTrue(profileHtml.contains("profile-workspace"));
            assertTrue(profileHtml.contains("Personal Information &amp; Preferences"));
            assertTrue(profileHtml.contains("KYC &amp; Portfolio Summary"));
            assertTrue(profileHtml.contains("Account Alerts &amp; Preferences"));
            assertTrue(profileHtml.contains("name=\"displayName\""));
            assertTrue(profileHtml.contains("Manage Password &amp; PIN"));
            assertTrue(profileHtml.contains("View Accounts"));
            FakeExchange saveProfile = request("POST", "/profile", customerCookie,
                    fields("csrf", inputValue(profileHtml, "csrf"), "displayName", "Jamie Example",
                            "email", "jamie@avenor.test", "mobile", "9876501234", "address", "Chandigarh",
                            "notifyTx", "true"));
            web.handle(saveProfile);
            assertEquals(303, saveProfile.getResponseCode());
            FakeExchange updatedProfile = request("GET", "/profile", customerCookie, null);
            web.handle(updatedProfile);
            String updatedHtml = body(updatedProfile);
            assertTrue(updatedHtml.contains("Jamie Example"));
            assertTrue(updatedHtml.contains("jamie@avenor.test"));
            assertTrue(updatedHtml.contains("9876501234"));
            assertTrue(updatedHtml.contains("Chandigarh"));
            assertTrue(updatedHtml.contains("JE"));
            assertEquals("Jamie Example", auth.displayName(customer));
            auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
            FakeExchange otherLoginPage = request("GET", "/", null, null);
            web.handle(otherLoginPage);
            FakeExchange otherLogin = request("POST", "/login", cookie(otherLoginPage),
                    fields("csrf", inputValue(body(otherLoginPage), "csrf"), "username", "othercustomer", "password", "OtherCustomer!2026"));
            web.handle(otherLogin);
            FakeExchange unauthorizedAccount = request("GET", "/account?number=" + account.accountNumber(), cookie(otherLogin), null);
            web.handle(unauthorizedAccount);
            assertTrue(body(unauthorizedAccount).contains("Account " + account.accountNumber() + " not found."));
            String depositForm = group(body(depositPage), "<form[^>]*action=\"/deposit\"[^>]*data-confirm-deposit[^>]*>(.*?)</form>");
            String csrf = inputValue(depositForm, "csrf");
            String idempotencyKey = inputValue(depositForm, "idempotencyKey");
            String deposit = fields("csrf", csrf, "idempotencyKey", idempotencyKey,
                    "account", Long.toString(account.accountNumber()), "amount", "1.25");

            FakeExchange firstDeposit = request("POST", "/deposit", customerCookie, deposit);
            web.handle(firstDeposit);
            assertEquals(303, firstDeposit.getResponseCode());
            FakeExchange duplicateDeposit = request("POST", "/deposit", customerCookie, deposit);
            web.handle(duplicateDeposit);
            assertEquals(303, duplicateDeposit.getResponseCode());
            assertEquals(new BigDecimal("11.25"), banking.getAccount(account.accountNumber(), customer).balance());
            assertEquals(1, banking.statement(account.accountNumber(), null, null, null, customer).stream()
                    .filter(transaction -> transaction.type() == TransactionType.DEPOSIT).count());

            FakeExchange statementPage = request("GET", "/statement?account=" + account.accountNumber() + "&page=0", customerCookie, null);
            web.handle(statementPage);
            assertTrue(body(statementPage).contains("Showing 1–2 of 2 transactions"));
            assertTrue(body(statementPage).contains("Transaction pages"));
            assertTrue(body(statementPage).contains("Export CSV"));
            assertTrue(body(statementPage).contains("Export Excel"));

            FakeExchange analytics = request("GET", "/api/analytics?days=30", customerCookie, null);
            web.handle(analytics);
            assertTrue(body(analytics).contains("dailyTransactions"));
            assertTrue(body(analytics).contains("\"accounts\""));
            var deposited = banking.statement(account.accountNumber(), null, null, null, customer).stream()
                    .filter(transaction -> transaction.type() == TransactionType.DEPOSIT).findFirst().orElseThrow();

            FakeExchange csv = request("GET", "/statement.csv?account=" + account.accountNumber(), customerCookie, null);
            web.handle(csv);
            assertEquals("text/csv; charset=utf-8", csv.getResponseHeaders().getFirst("Content-Type"));
            assertTrue(new String(csv.bytes(), StandardCharsets.UTF_8).contains(deposited.id()));

            FakeExchange excel = request("GET", "/statement.xlsx?account=" + account.accountNumber(), customerCookie, null);
            web.handle(excel);
            assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    excel.getResponseHeaders().getFirst("Content-Type"));
            try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(excel.bytes()))) {
                assertEquals(deposited.id(), workbook.getSheet("Transactions").getRow(1).getCell(0).getStringCellValue());
            }

            FakeExchange receipt = request("GET", "/receipt.pdf?id=" + deposited.id(), customerCookie, null);
            web.handle(receipt);
            assertEquals("application/pdf", receipt.getResponseHeaders().getFirst("Content-Type"));
            assertTrue(new String(receipt.bytes(), 0, 4, StandardCharsets.US_ASCII).startsWith("%PDF"));

            FakeExchange statement = request("GET", "/statement.pdf?account=" + account.accountNumber(), customerCookie, null);
            web.handle(statement);
            assertEquals("application/pdf", statement.getResponseHeaders().getFirst("Content-Type"));

            FakeExchange adminInitial = request("GET", "/", null, null);
            web.handle(adminInitial);
            FakeExchange adminLogin = request("POST", "/login", cookie(adminInitial),
                    fields("csrf", inputValue(body(adminInitial), "csrf"), "username", "admin", "password", "AdminPass!2026"));
            web.handle(adminLogin);
            FakeExchange adminDashboard = request("GET", "/dashboard", cookie(adminLogin), null);
            web.handle(adminDashboard);
            assertTrue(body(adminDashboard).contains("data-csrf="));
            assertTrue(body(adminDashboard).contains("data-confirm-reversal"));
            assertTrue(body(adminDashboard).contains("id=\"confirm-dialog\""));
            assertTrue(body(adminDashboard).contains("performance-execution"));
            assertTrue(body(adminDashboard).contains("FRAUD RULES"));
            assertTrue(body(adminDashboard).contains("fraud-alert-filters"));
            assertTrue(body(adminDashboard).contains("name=\"weight\""));
            assertTrue(body(adminDashboard).contains("password-reset/issue"));
            String adminCsrf = inputValue(body(adminDashboard), "csrf");
            FakeExchange reconciliation = request("GET", "/reconciliation", cookie(adminLogin), null);
            web.handle(reconciliation);
            assertEquals(200, reconciliation.getResponseCode());
            assertTrue(body(reconciliation).contains("Ledger and account balances reconcile."));
            String currentMonth = java.time.YearMonth.now().toString();
            FakeExchange monthlyReport = request("GET", "/reports?month=" + currentMonth, cookie(adminLogin), null);
            web.handle(monthlyReport);
            assertTrue(body(monthlyReport).contains("Activity for " + currentMonth));
            assertTrue(body(monthlyReport).contains("Export period CSV"));
            assertTrue(body(monthlyReport).contains("Export period Excel"));
            FakeExchange issueReset = request("POST", "/password-reset/issue", cookie(adminLogin),
                    fields("csrf", adminCsrf, "username", "customer"));
            web.handle(issueReset);
            assertEquals(303, issueReset.getResponseCode());
            FakeExchange resetNotice = request("GET", "/dashboard", cookie(adminLogin), null);
            web.handle(resetNotice);
            Matcher resetTokenMatcher = Pattern.compile("expires in 15 minutes\\): ([A-Za-z0-9_-]+)\\.").matcher(body(resetNotice));
            assertTrue(resetTokenMatcher.find(), "Admin dashboard should show the one-time reset code exactly once");
            FakeExchange resetPage = request("GET", "/reset-password", cookie(adminLogin), null);
            web.handle(resetPage);
            FakeExchange completeReset = request("POST", "/reset-password", cookie(adminLogin),
                    fields("csrf", inputValue(body(resetPage), "csrf"), "username", "customer",
                            "token", resetTokenMatcher.group(1), "newPassword", "CustomerChanged!2026"));
            web.handle(completeReset);
            assertEquals(200, completeReset.getResponseCode());
            assertTrue(body(completeReset).contains("Password reset. Sign in with your new password."));
            assertEquals("customer", auth.login("customer", "CustomerChanged!2026".toCharArray()).username());
            FakeExchange revokedCustomerSession = request("GET", "/dashboard", customerCookie, null);
            web.handle(revokedCustomerSession);
            assertTrue(body(revokedCustomerSession).contains("Welcome back"));
            FakeExchange monitoring = request("GET", "/api/monitor", cookie(adminLogin), null);
            web.handle(monitoring);
            assertTrue(body(monitoring).contains("statusCounts"));
            assertTrue(body(monitoring).contains("\"performance\""));
            assertTrue(body(monitoring).contains("maximumConcurrent"));
            assertTrue(body(monitoring).contains("activeOperations"));
            assertTrue(body(monitoring).contains("\"reviewStatus\":\"NEW\""));
            assertTrue(body(monitoring).contains("\"riskScore\":"));
            assertTrue(body(monitoring).contains("\"fraudAnalytics\""));
            FakeExchange filteredMonitoring = request("GET", "/api/monitor?fraudRule=LARGE_AMOUNT&fraudStatus=NEW", cookie(adminLogin), null);
            web.handle(filteredMonitoring);
            assertTrue(body(filteredMonitoring).contains("\"rule\":\"LARGE_AMOUNT\""));
            FakeExchange fraudCsv = request("GET", "/fraud-report.csv?rule=LARGE_AMOUNT&status=NEW", cookie(adminLogin), null);
            web.handle(fraudCsv);
            assertEquals(200, fraudCsv.getResponseCode());
            assertTrue(new String(fraudCsv.bytes(), StandardCharsets.UTF_8).contains("risk_score"));
            assertTrue(new String(fraudCsv.bytes(), StandardCharsets.UTF_8).contains("LARGE_AMOUNT"));
            FakeExchange fraudExcel = request("GET", "/fraud-report.xlsx?rule=LARGE_AMOUNT&status=NEW", cookie(adminLogin), null);
            web.handle(fraudExcel);
            assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    fraudExcel.getResponseHeaders().getFirst("Content-Type"));
            try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(fraudExcel.bytes()))) {
                assertEquals("LARGE_AMOUNT", workbook.getSheet("Fraud Alerts").getRow(1).getCell(4).getStringCellValue());
            }
            Matcher alertIdMatcher = Pattern.compile("\"fraudAlerts\":\\[\\{\"id\":\"([^\"]+)\"").matcher(body(monitoring));
            assertTrue(alertIdMatcher.find(), "Expected large-deposit fraud alert");
            FakeExchange review = request("POST", "/fraud-alert", cookie(adminLogin),
                    fields("csrf", adminCsrf, "alertId", alertIdMatcher.group(1), "status", "REVIEWED", "notes", "Confirmed during UI smoke test."));
            web.handle(review);
            assertEquals(303, review.getResponseCode());
            FakeExchange reviewedMonitoring = request("GET", "/api/monitor", cookie(adminLogin), null);
            web.handle(reviewedMonitoring);
            assertTrue(body(reviewedMonitoring).contains("\"reviewStatus\":\"REVIEWED\""));
            assertTrue(body(reviewedMonitoring).contains("\"reviewedBy\":\"admin\""));
            FakeExchange ruleUpdate = request("POST", "/fraud-rule", cookie(adminLogin),
                    fields("csrf", adminCsrf, "ruleCode", "LARGE_AMOUNT", "enabled", "true", "weight", "45"));
            web.handle(ruleUpdate);
            assertEquals(303, ruleUpdate.getResponseCode());
            assertEquals(45, banking.fraudRules(auth.login("admin", "AdminPass!2026".toCharArray())).stream()
                    .filter(rule -> rule.ruleCode().equals("LARGE_AMOUNT")).findFirst().orElseThrow().weight());
            FakeExchange reversal = request("POST", "/reverse", cookie(adminLogin),
                    fields("csrf", adminCsrf, "transactionId", deposited.id()));
            web.handle(reversal);
            assertEquals(303, reversal.getResponseCode());
            assertEquals(new BigDecimal("10.00"), banking.getAccount(account.accountNumber(), customer).balance());
            assertTrue(banking.reconcile(auth.login("admin", "AdminPass!2026".toCharArray())).isBalanced());
        }
    }

    @Test
    void topLeftNavigationDropdownsAndDestinationPagesWorkUnauthenticatedAndAuthenticated() throws Exception {
        Database database = new Database("jdbc:h2:mem:public_nav_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.register("navuser", "NavUserPass!2026".toCharArray());
        BankingContext context = new BankingContext(database, auth, new BankingService(database));

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange loginPage = request("GET", "/login", null, null);
            web.handle(loginPage);
            assertEquals(200, loginPage.getResponseCode());
            String loginHtml = body(loginPage);
            assertTrue(loginHtml.contains("href=\"/personal\""));
            assertTrue(loginHtml.contains("href=\"/business\""));
            assertTrue(loginHtml.contains("href=\"/wealth\""));
            assertTrue(loginHtml.contains("href=\"/about\""));
            assertTrue(loginHtml.contains("id=\"nav-menu-personal\""));
            assertTrue(loginHtml.contains("id=\"nav-menu-business\""));
            assertTrue(loginHtml.contains("id=\"nav-menu-wealth\""));
            assertTrue(loginHtml.contains("href=\"/about\""));
            assertTrue(loginHtml.contains("id=\"auth-mobile-drawer\""));
            assertFalse(loginHtml.contains("href=\"#\""));

            String[] publicRoutes = {"/personal", "/business", "/wealth", "/about", "/about-us"};
            for (String route : publicRoutes) {
                FakeExchange res = request("GET", route, cookie(loginPage), null);
                web.handle(res);
                assertEquals(200, res.getResponseCode(), "Expected 200 for " + route);
                assertFalse(body(res).contains("href=\"#\""), "Dead anchor found on " + route);
            }

            FakeExchange personal = request("GET", "/personal", cookie(loginPage), null);
            web.handle(personal);
            String personalHtml = body(personal);
            for (String section : new String[]{"id=\"savings\"", "id=\"current\"", "id=\"deposits\"", "id=\"loans\"", "id=\"cards\"", "id=\"payments\""}) {
                assertTrue(personalHtml.contains(section), "Missing Personal section " + section);
            }

            FakeExchange business = request("GET", "/business", cookie(loginPage), null);
            web.handle(business);
            String businessHtml = body(business);
            for (String section : new String[]{"id=\"accounts\"", "id=\"corporate\"", "id=\"loans\"", "id=\"payments\"", "id=\"collections\"", "id=\"merchant\""}) {
                assertTrue(businessHtml.contains(section), "Missing Business section " + section);
            }

            FakeExchange wealth = request("GET", "/wealth", cookie(loginPage), null);
            web.handle(wealth);
            String wealthHtml = body(wealth);
            for (String section : new String[]{"id=\"fixed-deposits\"", "id=\"mutual-funds\"", "id=\"investments\"", "id=\"portfolio\"", "id=\"planning\""}) {
                assertTrue(wealthHtml.contains(section), "Missing Wealth section " + section);
            }

            FakeExchange about = request("GET", "/about", cookie(loginPage), null);
            web.handle(about);
            String aboutHtml = body(about);
            assertTrue(aboutHtml.contains("Our Mission"));
            assertTrue(aboutHtml.contains("Our Vision"));
            assertTrue(aboutHtml.contains("Security Commitments"));
            assertTrue(aboutHtml.contains("Contact AVENOR BANK"));

            // Authenticated user sees live app links inside topbar dropdowns
            FakeExchange login = request("POST", "/login", cookie(loginPage),
                    fields("csrf", inputValue(loginHtml, "csrf"), "username", "navuser", "password", "NavUserPass!2026"));
            web.handle(login);
            assertEquals(303, login.getResponseCode());
            FakeExchange authPersonal = request("GET", "/personal", cookie(login), null);
            web.handle(authPersonal);
            assertEquals(200, authPersonal.getResponseCode());
            assertTrue(body(authPersonal).contains("href=\"/open-account?type=SAVINGS\""));
            assertTrue(body(authPersonal).contains("href=\"/fd-rd\""));
            assertTrue(body(authPersonal).contains("href=\"/mutual-funds\""));
            assertTrue(body(authPersonal).contains("href=\"/my-money\""));
        }
    }

    @Test
    void accountCreationDisplaysUnique12DigitNumberAndConsistentDetailsAcrossPages() throws Exception {
        Database database = new Database("jdbc:h2:mem:acct_upgrade_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        auth.register("alice", "AlicePass!2026".toCharArray());
        auth.register("bob", "BobPass!2026".toCharArray());
        BankingContext context = new BankingContext(database, auth, new BankingService(database));

        try (WebBankingApp web = WebBankingApp.forTesting(context)) {
            FakeExchange lp = request("GET", "/login", null, null);
            web.handle(lp);
            FakeExchange login = request("POST", "/login", cookie(lp),
                    fields("csrf", inputValue(body(lp), "csrf"), "username", "alice", "password", "AlicePass!2026"));
            web.handle(login);
            String aliceCookie = cookie(login);

            // Invalid savings opening (< 500) must fail without setting PIN prematurely
            FakeExchange openPage = request("GET", "/open-account", aliceCookie, null);
            web.handle(openPage);
            String openHtml = body(openPage);
            String openCsrf = inputValue(openHtml, "csrf");
            String badKey = inputValue(openHtml, "idempotencyKey");
            FakeExchange invalidOpen = request("POST", "/accounts", aliceCookie,
                    fields("csrf", openCsrf, "idempotencyKey", badKey, "type", "SAVINGS", "opening", "100.00", "pin", "2468", "confirmPin", "2468"));
            web.handle(invalidOpen);
            assertEquals(303, invalidOpen.getResponseCode());
            assertTrue(invalidOpen.getResponseHeaders().getFirst("Location").contains("error="));
            UserPrincipal alice = auth.login("alice", "AlicePass!2026".toCharArray());
            assertFalse(context.pins().hasPin(alice), "Failed account opening must not prematurely save PIN");
            assertTrue(context.banking().accounts(alice).isEmpty());

            // Valid Savings opening -> redirects to /open-account?created=<12-digit-number>
            FakeExchange openPage2 = request("GET", "/open-account", aliceCookie, null);
            web.handle(openPage2);
            String openForm2 = body(openPage2);
            String idemp1 = inputValue(openForm2, "idempotencyKey");
            FakeExchange validSavings = request("POST", "/accounts", aliceCookie,
                    fields("csrf", inputValue(openForm2, "csrf"), "idempotencyKey", idemp1, "type", "SAVINGS", "opening", "1500.00", "pin", "2468", "confirmPin", "2468"));
            web.handle(validSavings);
            assertEquals(303, validSavings.getResponseCode());
            String loc1 = validSavings.getResponseHeaders().getFirst("Location");
            assertNotNull(loc1);
            assertTrue(loc1.startsWith("/open-account?created="), "Expected confirmation redirect, got " + loc1);

            // Replaying same idempotencyKey must NOT create a duplicate account
            FakeExchange replaySavings = request("POST", "/accounts", aliceCookie,
                    fields("csrf", inputValue(openForm2, "csrf"), "idempotencyKey", idemp1, "type", "SAVINGS", "opening", "1500.00"));
            web.handle(replaySavings);
            assertEquals(1, context.banking().accounts(alice).size());

            long savingsNo = context.banking().accounts(alice).get(0).accountNumber();
            assertTrue(savingsNo >= 100_000_000_000L && savingsNo <= 999_999_999_999L, "Expected 12-digit account number");

            FakeExchange createdConfirm = request("GET", loc1, aliceCookie, null);
            web.handle(createdConfirm);
            assertEquals(200, createdConfirm.getResponseCode());
            String confirmHtml = body(createdConfirm);
            assertTrue(confirmHtml.contains(Long.toString(savingsNo)));
            assertTrue(confirmHtml.contains("account-created-card"));
            assertTrue(confirmHtml.contains("open-created-grid"));
            assertTrue(confirmHtml.contains("href=\"/accounts\""));
            assertTrue(confirmHtml.contains("href=\"/account?number=" + savingsNo + "\""));

            // Open second (Current) account
            FakeExchange openPage3 = request("GET", "/open-account", aliceCookie, null);
            web.handle(openPage3);
            String openPage3Html = body(openPage3);
            assertTrue(openPage3Html.contains("eligible to open your one Current Account"));
            assertTrue(openPage3Html.contains("open-intro-panel"));
            assertTrue(openPage3Html.contains("open-stepper"));
            assertTrue(openPage3Html.contains("open-account-layout"));
            assertTrue(openPage3Html.contains("open-benefits-panel"));
            assertTrue(openPage3Html.contains("open-policy-list"));
            assertTrue(openPage3Html.contains("open-acct-submit-btn"));
            assertTrue(openPage3Html.contains("open-acct-reset-btn"));
            FakeExchange validCurrent = request("POST", "/accounts", aliceCookie,
                    fields("csrf", inputValue(openPage3Html, "csrf"), "idempotencyKey", inputValue(openPage3Html, "idempotencyKey"), "type", "CURRENT", "opening", "250.00"));
            web.handle(validCurrent);
            assertEquals(303, validCurrent.getResponseCode());
            assertEquals(2, context.banking().accounts(alice).size());
            long currentNo = context.banking().accounts(alice).stream().filter(a -> a.type() == AccountType.CURRENT).findFirst().orElseThrow().accountNumber();
            assertNotEquals(savingsNo, currentNo);
            assertTrue(currentNo >= 100_000_000_000L && currentNo <= 999_999_999_999L);

            // Re-visit My Accounts, Account Details, and Statements: numbers stay identical & Hide Balances markers present
            FakeExchange accountsView = request("GET", "/accounts", aliceCookie, null);
            web.handle(accountsView);
            String accountsHtml = body(accountsView);
            assertTrue(accountsHtml.contains(Long.toString(savingsNo)));
            assertTrue(accountsHtml.contains(Long.toString(currentNo)));
            assertTrue(accountsHtml.contains("sensitive-amt"));
            assertTrue(accountsHtml.contains("href=\"/account?number=" + savingsNo + "\""));
            assertTrue(accountsHtml.contains("href=\"/statement?account=" + savingsNo + "\""));

            FakeExchange detailView = request("GET", "/account?number=" + savingsNo, aliceCookie, null);
            web.handle(detailView);
            assertEquals(200, detailView.getResponseCode());
            assertTrue(body(detailView).contains("sensitive-amt"));
            assertTrue(body(detailView).contains(Long.toString(savingsNo)));

            FakeExchange statementView = request("GET", "/statement?account=" + savingsNo, aliceCookie, null);
            web.handle(statementView);
            assertEquals(200, statementView.getResponseCode());
            assertTrue(body(statementView).contains(Long.toString(savingsNo)));
            assertTrue(body(statementView).contains("sensitive-amt"));

            // Transfer from Savings to Current updates both balances and keeps ledger balanced
            FakeExchange sendPage = request("GET", "/send-money", aliceCookie, null);
            web.handle(sendPage);
            String transferForm = group(body(sendPage), "<form[^>]*action=\"/transfer\"[^>]*>(.*?)</form>");
            FakeExchange transferPost = request("POST", "/transfer", aliceCookie,
                    fields("csrf", inputValue(transferForm, "csrf"), "idempotencyKey", inputValue(transferForm, "idempotencyKey"),
                            "source", Long.toString(savingsNo), "destination", Long.toString(currentNo), "amount", "500.00", "pin", "2468"));
            web.handle(transferPost);
            assertEquals(303, transferPost.getResponseCode());
            assertEquals(new BigDecimal("1000.00"), context.banking().getAccount(savingsNo, alice).balance());
            assertEquals(new BigDecimal("750.00"), context.banking().getAccount(currentNo, alice).balance());

            // Customer Dashboard reflects live balances, 12-digit account numbers, portfolio links, and recent activity
            FakeExchange aliceDash = request("GET", "/dashboard", aliceCookie, null);
            web.handle(aliceDash);
            assertEquals(200, aliceDash.getResponseCode());
            String dashHtml = body(aliceDash);
            assertTrue(dashHtml.contains(Long.toString(savingsNo)));
            assertTrue(dashHtml.contains(Long.toString(currentNo)));
            assertTrue(dashHtml.contains("1750.00"));
            assertTrue(dashHtml.contains("1000.00"));
            assertTrue(dashHtml.contains("750.00"));
            assertTrue(dashHtml.contains("2 / 2"));
            assertTrue(dashHtml.contains(savingsNo + " → " + currentNo));
            assertTrue(dashHtml.contains("quick-tile-icon"));
            assertTrue(dashHtml.contains("acct-no-badge"));
            assertTrue(dashHtml.contains("portfolio-split-grid"));
            assertTrue(dashHtml.contains("kpi-status-tag"));

            // Redesigned My Accounts cards & Quick Actions, Account Details page, and Statements ledger
            FakeExchange aliceAccountsPage = request("GET", "/accounts", aliceCookie, null);
            web.handle(aliceAccountsPage);
            assertEquals(200, aliceAccountsPage.getResponseCode());
            String upgradedAccountsHtml = body(aliceAccountsPage);
            assertTrue(upgradedAccountsHtml.contains("accounts-summary-row"));
            assertTrue(upgradedAccountsHtml.contains("accounts-workspace-grid"));
            assertTrue(upgradedAccountsHtml.contains("accounts-qa-grid"));
            assertTrue(upgradedAccountsHtml.contains("qa-btn-statement"));
            assertTrue(upgradedAccountsHtml.contains("qa-btn-pdf"));
            assertTrue(upgradedAccountsHtml.contains("qa-btn-deposit"));
            assertTrue(upgradedAccountsHtml.contains("qa-btn-withdraw"));
            assertTrue(upgradedAccountsHtml.contains(Long.toString(savingsNo)));

            FakeExchange aliceAccountDetail = request("GET", "/account?number=" + savingsNo, aliceCookie, null);
            web.handle(aliceAccountDetail);
            assertEquals(200, aliceAccountDetail.getResponseCode());
            String detailHtml = body(aliceAccountDetail);
            assertTrue(detailHtml.contains("account-detail-header-panel"));
            assertTrue(detailHtml.contains("Account Information"));
            assertTrue(detailHtml.contains("Account Actions"));
            assertTrue(detailHtml.contains("Current balance"));
            assertTrue(detailHtml.contains("Latest transactions"));

            FakeExchange aliceStatement = request("GET", "/statement?account=" + savingsNo, aliceCookie, null);
            web.handle(aliceStatement);
            assertEquals(200, aliceStatement.getResponseCode());
            String stmtHtml = body(aliceStatement);
            assertTrue(stmtHtml.contains("statement-summary-grid"));
            assertTrue(stmtHtml.contains("OPENING BALANCE"));
            assertTrue(stmtHtml.contains("CLOSING BALANCE"));
            assertTrue(stmtHtml.contains("statement-ledger-table"));
            assertTrue(stmtHtml.contains("Closing Balance"));
            assertTrue(stmtHtml.contains("1000.00"));

            // Bob cannot view Alice's account or deposit into it
            FakeExchange bobLp = request("GET", "/login", null, null);
            web.handle(bobLp);
            FakeExchange bobLogin = request("POST", "/login", cookie(bobLp),
                    fields("csrf", inputValue(body(bobLp), "csrf"), "username", "bob", "password", "BobPass!2026"));
            web.handle(bobLogin);
            FakeExchange bobUnauthorized = request("GET", "/account?number=" + savingsNo, cookie(bobLogin), null);
            web.handle(bobUnauthorized);
            assertTrue(body(bobUnauthorized).contains("not found"));
        }
    }

    private FakeExchange request(String method, String uri, String cookie, String form) {
        FakeExchange exchange = new FakeExchange(method, URI.create(uri), form == null ? "" : form);
        if (cookie != null) exchange.getRequestHeaders().set("Cookie", cookie);
        if (form != null) exchange.getRequestHeaders().set("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        return exchange;
    }

    private String cookie(FakeExchange exchange) {
        String value = exchange.getResponseHeaders().getFirst("Set-Cookie");
        assertNotNull(value, "Expected session cookie");
        return value.substring(0, value.indexOf(';'));
    }

    private String body(FakeExchange exchange) { return new String(exchange.bytes(), StandardCharsets.UTF_8); }

    private String inputValue(String html, String name) {
        Matcher matcher = Pattern.compile("name=\\\"" + Pattern.quote(name) + "\\\" value=\\\"([^\\\"]*)\\\"").matcher(html);
        assertTrue(matcher.find(), "Missing hidden form value " + name);
        return matcher.group(1);
    }

    private String group(String html, String expression) {
        Matcher matcher = Pattern.compile(expression, Pattern.DOTALL).matcher(html);
        assertTrue(matcher.find(), "Could not find expected dashboard form");
        return matcher.group(1);
    }

    private String fields(String... values) {
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < values.length; i += 2) {
            if (!encoded.isEmpty()) encoded.append('&');
            encoded.append(URLEncoder.encode(values[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(values[i + 1], StandardCharsets.UTF_8));
        }
        return encoded.toString();
    }

    private static final class FakeExchange extends HttpExchange {
        private final Headers requestHeaders = new Headers();
        private final Headers responseHeaders = new Headers();
        private final URI uri;
        private final String method;
        private final Map<String, Object> attributes = new HashMap<>();
        private InputStream requestBody;
        private ByteArrayOutputStream responseBody = new ByteArrayOutputStream();
        private int status = -1;

        private FakeExchange(String method, URI uri, String body) {
            this.method = method;
            this.uri = uri;
            this.requestBody = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }

        byte[] bytes() { return responseBody.toByteArray(); }
        @Override public Headers getRequestHeaders() { return requestHeaders; }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return uri; }
        @Override public String getRequestMethod() { return method; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return requestBody; }
        @Override public OutputStream getResponseBody() { return responseBody; }
        @Override public void sendResponseHeaders(int responseCode, long responseLength) { status = responseCode; }
        @Override public InetSocketAddress getRemoteAddress() { return new InetSocketAddress("127.0.0.1", 1); }
        @Override public int getResponseCode() { return status; }
        @Override public InetSocketAddress getLocalAddress() { return new InetSocketAddress("127.0.0.1", 0); }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return attributes.get(name); }
        @Override public void setAttribute(String name, Object value) { attributes.put(name, value); }
        @Override public void setStreams(InputStream input, OutputStream output) {
            if (input != null) requestBody = input;
            if (output != null && output instanceof ByteArrayOutputStream bytes) responseBody = bytes;
        }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}
