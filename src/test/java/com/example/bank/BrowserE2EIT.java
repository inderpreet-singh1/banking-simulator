package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionType;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.UserPrincipal;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Optional real-browser flow: run with {@code mvnw -Pbrowser-e2e verify}. */
@Tag("browser-e2e")
class BrowserE2EIT {
    @Test
    void browserCanRegisterOpenAccountConfirmDepositAndEditProfile() throws Exception {
        try (Database database = new Database("jdbc:h2:mem:browser_e2e_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "")) {
            database.initialize();
            AuthService auth = new AuthService(database);
            BankingService banking = new BankingService(database);
            WebBankingApp web;
            try {
                web = WebBankingApp.launch(new BankingContext(database, auth, banking), "127.0.0.1", 0);
            } catch (IOException e) {
                if (hasCauseMessage(e, "Unable to establish loopback connection"))
                    Assumptions.abort("This environment cannot initialize the JVM loopback selector required by the web server.");
                throw e;
            }

            try (web) {
                ChromeOptions options = new ChromeOptions();
                options.addArguments("--headless=new", "--disable-gpu", "--disable-dev-shm-usage", "--no-sandbox", "--window-size=1440,1100");
                String browserBinary = System.getenv("BANK_E2E_CHROME_BINARY");
                if (browserBinary != null && !browserBinary.isBlank()) options.setBinary(browserBinary);
                WebDriver driver = new ChromeDriver(options);
                try {
                    WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(20));
                    String origin = "http://127.0.0.1:" + web.localPort();
                    String username = "e2e" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                    String password = "BrowserPass!2026";

                    driver.get(origin + "/register");
                    driver.findElement(By.name("username")).sendKeys(username);
                    driver.findElement(By.name("password")).sendKeys(password);
                    driver.findElement(By.cssSelector("form[action='/register'] button")).click();
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.tagName("body"), "Registration complete"));

                    driver.get(origin + "/login");
                    driver.findElement(By.name("username")).sendKeys(username);
                    driver.findElement(By.name("password")).sendKeys(password);
                    driver.findElement(By.cssSelector("form[action='/login'] button")).click();
                    wait.until(ExpectedConditions.visibilityOfElementLocated(By.id("accounts")));
                    UserPrincipal principal = auth.login(username, password.toCharArray());

                    driver.get(origin + "/open-account");
                    WebElement accountForm = wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("form[action='/accounts']")));
                    new Select(accountForm.findElement(By.name("type"))).selectByValue("CURRENT");
                    WebElement openingBalance = accountForm.findElement(By.name("opening"));
                    openingBalance.clear();
                    openingBalance.sendKeys("100.00");
                    accountForm.findElement(By.name("pin")).sendKeys("4321");
                    accountForm.findElement(By.name("confirmPin")).sendKeys("4321");
                    accountForm.findElement(By.cssSelector("button")).click();
                    WebElement accountLink = wait.until(ExpectedConditions.visibilityOfElementLocated(
                            By.cssSelector("a[href^='/account?number=']")));
                    long accountNumber = Long.parseLong(URI.create(accountLink.getAttribute("href")).getQuery().substring("number=".length()));
                    assertEquals(new java.math.BigDecimal("100.00"), banking.getAccount(accountNumber, principal).balance(),
                            "Opening a current account must persist the entered opening balance.");

                    // Test balance visibility eye toggle on dashboard
                    driver.get(origin + "/dashboard");
                    wait.until(ExpectedConditions.visibilityOfElementLocated(By.id("accounts")));
                    captureScreenshot(driver, "dashboard");
                    WebElement eyeBtn = wait.until(ExpectedConditions.elementToBeClickable(By.id("balance-eye-toggle")));
                    eyeBtn.click();
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.id("accounts"), "******"));
                    eyeBtn.click();
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.id("accounts"), "100.00"));

                    driver.get(origin + "/deposit");
                    WebElement depositForm = wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("form[action='/deposit']")));
                    new Select(depositForm.findElement(By.name("account"))).selectByValue(Long.toString(accountNumber));
                    depositForm.findElement(By.name("amount")).sendKeys("20.00");
                    depositForm.findElement(By.cssSelector("button")).click();
                    wait.until(d -> Boolean.TRUE.equals(((JavascriptExecutor) d).executeScript(
                            "return document.querySelector('#confirm-dialog').open")));
                    assertTrue(driver.findElement(By.id("confirm-message")).getText().contains("20.00"));
                    driver.findElement(By.cssSelector("#confirm-dialog [data-confirm-cancel]")).click();
                    wait.until(d -> Boolean.FALSE.equals(((JavascriptExecutor) d).executeScript(
                            "return document.querySelector('#confirm-dialog').open")));
                    assertEquals(new java.math.BigDecimal("100.00"), banking.getAccount(accountNumber, principal).balance(),
                            "Cancelling the confirmation must not change the account balance.");
                    assertTrue(banking.statement(accountNumber, null, null, null, principal).stream()
                                    .noneMatch(transaction -> transaction.type() == TransactionType.DEPOSIT),
                            "Cancelling the confirmation must not record a deposit.");

                    driver.findElement(By.cssSelector("form[action='/deposit'] button")).click();
                    wait.until(d -> Boolean.TRUE.equals(((JavascriptExecutor) d).executeScript(
                            "return document.querySelector('#confirm-dialog').open")));
                    driver.findElement(By.cssSelector("#confirm-dialog [data-confirm-accept]")).click();
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.tagName("body"), "120.00"));

                    // Verify key service routes & responsive mobile bottom nav (390x844)
                    for (String route : new String[]{"/services", "/fd-rd", "/my-money", "/credit-cards", "/loans", "/insurance", "/safety-centre", "/bill-pay", "/cards-forex", "/upi", "/mutual-funds", "/tax-reports", "/transactions", "/send-money", "/beneficiaries", "/scheduled-transfers", "/notifications"}) {
                        driver.get(origin + route);
                        assertFalse(driver.getTitle().isBlank(), "Page should render cleanly for " + route);
                        if ("/transactions".equals(route)) {
                            wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("form[action='/transactions']")));
                            captureScreenshot(driver, "transactions");
                        } else if ("/send-money".equals(route)) {
                            wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("form[action='/transfer']")));
                            captureScreenshot(driver, "send-money");
                        } else if ("/scheduled-transfers".equals(route)) {
                            wait.until(ExpectedConditions.textToBePresentInElementLocated(By.tagName("body"), "Scheduled & recurring transfers"));
                            captureScreenshot(driver, "scheduled-transfers");
                        }
                    }
                    driver.manage().window().setSize(new org.openqa.selenium.Dimension(390, 844));
                    driver.get(origin + "/dashboard");
                    assertTrue(driver.findElement(By.cssSelector(".bottom-nav")).isDisplayed(), "Mobile bottom nav must be visible at 390px width.");
                    driver.manage().window().setSize(new org.openqa.selenium.Dimension(1366, 900));

                    driver.get(origin + "/profile");
                    WebElement profileForm = driver.findElement(By.cssSelector("form[action='/profile']"));
                    WebElement displayName = profileForm.findElement(By.name("displayName"));
                    displayName.clear();
                    displayName.sendKeys("Browser Customer");
                    profileForm.findElement(By.cssSelector("button")).click();
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.tagName("body"), "Browser Customer"));
                    assertEquals("Browser Customer", auth.displayName(principal));
                    assertEquals("120.00", banking.getAccount(accountNumber, principal).balance().toPlainString());
                    assertEquals(Role.CUSTOMER, principal.role());
                } finally {
                    driver.quit();
                }
            }
        }
    }

    private boolean hasCauseMessage(Throwable error, String expected) {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            if (cause.getMessage() != null && cause.getMessage().contains(expected)) return true;
        return false;
    }

    private void captureScreenshot(WebDriver driver, String page) throws IOException {
        Path directory = Path.of("target", "screenshots");
        Files.createDirectories(directory);
        Files.copy(((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE).toPath(),
                directory.resolve("web-" + page + ".png"), StandardCopyOption.REPLACE_EXISTING);
    }
}
