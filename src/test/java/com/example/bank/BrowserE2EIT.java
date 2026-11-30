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
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.io.IOException;
import java.net.URI;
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

                    WebElement accountForm = driver.findElement(By.cssSelector("form[action='/accounts']"));
                    new Select(accountForm.findElement(By.name("type"))).selectByValue("CURRENT");
                    WebElement openingBalance = accountForm.findElement(By.name("opening"));
                    openingBalance.clear();
                    openingBalance.sendKeys("100.00");
                    accountForm.findElement(By.cssSelector("button")).click();
                    WebElement accountLink = wait.until(ExpectedConditions.visibilityOfElementLocated(
                            By.cssSelector("#accounts a[href^='/account?number=']")));
                    long accountNumber = Long.parseLong(URI.create(accountLink.getAttribute("href")).getQuery().substring("number=".length()));
                    assertEquals(new java.math.BigDecimal("100.00"), banking.getAccount(accountNumber, principal).balance(),
                            "Opening a current account must persist the entered opening balance.");

                    WebElement depositForm = driver.findElement(By.cssSelector("form[action='/deposit']"));
                    depositForm.findElement(By.name("account")).sendKeys(Long.toString(accountNumber));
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
                    wait.until(ExpectedConditions.textToBePresentInElementLocated(By.id("accounts"), "120.00"));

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
}
