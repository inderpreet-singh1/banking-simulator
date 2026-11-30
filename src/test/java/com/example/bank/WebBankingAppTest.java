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
            assertTrue(body(sendMoneyPage).contains("data-confirm-transfer"));
            assertTrue(dashboard.contains("confirm-dialog"));
            FakeExchange accountDetails = request("GET", "/account?number=" + account.accountNumber(), customerCookie, null);
            web.handle(accountDetails);
            assertEquals(200, accountDetails.getResponseCode());
            assertTrue(body(accountDetails).contains("Current balance"));
            assertTrue(body(accountDetails).contains("Latest transactions"));
            FakeExchange profile = request("GET", "/profile", customerCookie, null);
            web.handle(profile);
            assertEquals(200, profile.getResponseCode());
            assertTrue(body(profile).contains("Personal Information &amp; Preferences"));
            assertTrue(body(profile).contains("name=\"displayName\""));
            assertTrue(body(profile).contains("Manage Password &amp; PIN"));
            FakeExchange saveProfile = request("POST", "/profile", customerCookie,
                    fields("csrf", inputValue(body(profile), "csrf"), "displayName", "Jamie Example"));
            web.handle(saveProfile);
            assertEquals(303, saveProfile.getResponseCode());
            FakeExchange updatedProfile = request("GET", "/profile", customerCookie, null);
            web.handle(updatedProfile);
            assertTrue(body(updatedProfile).contains("Jamie Example"));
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
