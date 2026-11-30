package com.example.bank.ui.desktop;

import com.example.bank.BankingContext;
import com.example.bank.db.Database;
import com.example.bank.model.AccountType;
import com.example.bank.service.UserPrincipal;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.stage.Window;
import javafx.stage.Stage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.time.Duration;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in interaction test of JavaFX login, transactions, statement export, and profile screens. */
@Tag("desktop-ui")
class BankingDesktopUiIT {
    @TempDir Path tempDir;

    @Test
    void customerCanRegisterSignInAndUpdateProfileFromJavaFx() throws Exception {
        try (Database database = new Database("jdbc:h2:mem:desktop_ui_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "")) {
            database.initialize();
            AuthService auth = new AuthService(database);
            BankingContext context = new BankingContext(database, auth, new BankingService(database));
            initializeToolkit();

            BankingDesktopApp app = new BankingDesktopApp();
            Path excelFile = tempDir.resolve("desktop-statement.xlsx");
            app.setExcelFileChooserForTesting(filename -> {
                assertEquals("bank-statement.xlsx", filename);
                return excelFile.toFile();
            });
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            runFx(() -> {
                app.setContextForTesting(context);
                Stage stage = new Stage();
                app.start(stage);
                stageRef.set(stage);
                return null;
            });

            try {
                String username = "desktop" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
                String password = "DesktopPass!2026";
                runFx(() -> {
                    input(stageRef.get(), "#login-username").setText(username);
                    input(stageRef.get(), "#login-password").setText(password);
                    button(stageRef.get(), "#register-button").fire();
                    return null;
                });
                await(Duration.ofSeconds(10), () -> runFx(() -> label(stageRef.get(), "#login-message").getText())
                        .contains("Registration complete"));

                runFx(() -> {
                    input(stageRef.get(), "#login-password").setText(password);
                    button(stageRef.get(), "#login-button").fire();
                    return null;
                });
                await(Duration.ofSeconds(15), () -> runFx(() -> stageRef.get().getScene().lookup("#dashboard-tabs") != null));
                UserPrincipal principal = auth.login(username, password.toCharArray());
                runFx(() -> {
                    TabPane tabs = (TabPane) stageRef.get().getScene().lookup("#dashboard-tabs");
                    var accounts = tabs.getTabs().stream().filter(tab -> "Accounts".equals(tab.getText())).findFirst().orElseThrow();
                    tabs.getSelectionModel().select(accounts);
                    textFieldWithPrompt(stageRef.get(), "Opening balance").setText("500.00");
                    textFieldWithPrompt(stageRef.get(), "4-6 digit Transaction PIN").setText("4242");
                    textFieldWithPrompt(stageRef.get(), "Confirm Transaction PIN").setText("4242");
                    buttonWithText(stageRef.get(), "Open account").fire();
                    return null;
                });
                await(Duration.ofSeconds(10), () -> context.banking().accounts(principal).size() == 1);
                var account = context.banking().accounts(principal).get(0);
                assertTrue(context.pins().hasPin(principal), "Opening a JavaFX account must configure the first transaction PIN.");
                assertEquals(new BigDecimal("500.00"), account.balance());
                runFx(() -> {
                    TabPane tabs = (TabPane) stageRef.get().getScene().lookup("#dashboard-tabs");
                    var transactions = tabs.getTabs().stream().filter(tab -> "Transactions".equals(tab.getText())).findFirst().orElseThrow();
                    tabs.getSelectionModel().select(transactions);
                    input(stageRef.get(), "#operation-deposit-account").setText(Long.toString(account.accountNumber()));
                    input(stageRef.get(), "#operation-deposit-amount").setText("20.00");
                    chooseNextDialog("Confirm deposit", "Cancel");
                    button(stageRef.get(), "#operation-deposit-submit").fire();
                    return null;
                });
                assertEquals(new BigDecimal("500.00"), context.banking().getAccount(account.accountNumber(), principal).balance(),
                        "Cancelling a transaction confirmation must leave the balance unchanged.");
                runFx(() -> {
                    chooseNextDialog("Confirm deposit", "Confirm");
                    button(stageRef.get(), "#operation-deposit-submit").fire();
                    return null;
                });
                await(Duration.ofSeconds(10), () -> new BigDecimal("520.00").equals(
                        context.banking().getAccount(account.accountNumber(), principal).balance()));
                runFx(() -> {
                    TabPane tabs = (TabPane) stageRef.get().getScene().lookup("#dashboard-tabs");
                    var transactions = tabs.getTabs().stream().filter(tab -> "Transactions".equals(tab.getText())).findFirst().orElseThrow();
                    tabs.getSelectionModel().select(transactions);
                    textFieldWithPrompt(stageRef.get(), "Account (optional)").setText(Long.toString(account.accountNumber()));
                    buttonWithText(stageRef.get(), "Export Excel").fire();
                    return null;
                });
                await(Duration.ofSeconds(10), () -> Files.exists(excelFile) && Files.size(excelFile) > 0
                        && !runFx(() -> buttonWithText(stageRef.get(), "Export Excel").isDisabled()));
                try (var workbook = WorkbookFactory.create(excelFile.toFile())) {
                    var sheet = workbook.getSheet("Transactions");
                    assertNotNull(sheet);
                    assertTrue(sheet.getLastRowNum() >= 2, "Workbook should include opening and deposit transactions.");
                    assertTrue(java.util.stream.IntStream.rangeClosed(1, sheet.getLastRowNum())
                            .anyMatch(row -> "DEPOSIT".equals(sheet.getRow(row).getCell(1).getStringCellValue())
                                    && "20.00".equals(sheet.getRow(row).getCell(5).getStringCellValue())));
                }
                runFx(() -> {
                    TabPane tabs = (TabPane) stageRef.get().getScene().lookup("#dashboard-tabs");
                    var profile = tabs.getTabs().stream().filter(tab -> "Profile".equals(tab.getText())).findFirst().orElseThrow();
                    tabs.getSelectionModel().select(profile);
                    return null;
                });
                await(Duration.ofSeconds(10), () -> runFx(() -> {
                    TextField name = input(stageRef.get(), "#profile-display-name");
                    return username.equals(name.getText());
                }));
                runFx(() -> {
                    input(stageRef.get(), "#profile-display-name").setText("Desktop Customer");
                    button(stageRef.get(), "#profile-save-button").fire();
                    return null;
                });
                await(Duration.ofSeconds(10), () -> runFx(() -> label(stageRef.get(), "#profile-message").getText())
                        .contains("Profile updated"));
                assertEquals("Desktop Customer", auth.displayName(auth.login(username, password.toCharArray())));

                // Test JavaFX Balance Visibility Eye Toggle
                runFx(() -> {
                    button(stageRef.get(), "#eye-toggle").fire();
                    return null;
                });
                assertEquals("Show balances", runFx(() -> button(stageRef.get(), "#eye-toggle").getText()));
            } finally {
                runFx(() -> {
                    stageRef.get().close();
                    app.stop();
                    Platform.exit();
                    return null;
                });
            }
        }
    }

    private void chooseNextDialog(String title, String buttonText) {
        Platform.runLater(() -> {
            Window window = Window.getWindows().stream().filter(Window::isShowing)
                    .filter(candidate -> candidate instanceof Stage stage && title.equals(stage.getTitle()))
                    .findFirst().orElseThrow(() -> new AssertionError("Expected dialog not found: " + title));
            Button choice = window.getScene().getRoot().lookupAll(".button").stream()
                    .filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(button -> buttonText.equals(button.getText())).findFirst()
                    .orElseThrow(() -> new AssertionError("Dialog button not found: " + buttonText));
            choice.fire();
        });
    }

    private void initializeToolkit() throws Exception {
        CountDownLatch initialized = new CountDownLatch(1);
        try { Platform.startup(initialized::countDown); }
        catch (IllegalStateException alreadyStarted) { Platform.runLater(initialized::countDown); }
        assertTrue(initialized.await(10, TimeUnit.SECONDS), "JavaFX toolkit did not start.");
        runFx(() -> { Platform.setImplicitExit(false); return null; });
    }

    private <T> T runFx(Callable<T> operation) throws Exception {
        if (Platform.isFxApplicationThread()) return operation.call();
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        Platform.runLater(() -> {
            try { result.set(operation.call()); }
            catch (Throwable error) { failure.set(error); }
            finally { completed.countDown(); }
        });
        assertTrue(completed.await(10, TimeUnit.SECONDS), "Timed out waiting for the JavaFX application thread.");
        if (failure.get() != null) throw new AssertionError("JavaFX interaction failed.", failure.get());
        return result.get();
    }

    private void await(Duration timeout, CheckedCondition condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.isTrue()) return;
            Thread.sleep(50);
        }
        fail("Timed out waiting for the JavaFX screen to update.");
    }

    private TextField input(Stage stage, String selector) { return (TextField) stage.getScene().lookup(selector); }
    private Button button(Stage stage, String selector) { return (Button) stage.getScene().lookup(selector); }
    private Button buttonWithText(Stage stage, String value) {
        return stage.getScene().getRoot().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(candidate -> value.equals(candidate.getText())).findFirst().orElseThrow();
    }
    private TextField textFieldWithPrompt(Stage stage, String prompt) {
        return stage.getScene().getRoot().lookupAll(".text-field").stream().filter(TextField.class::isInstance)
                .map(TextField.class::cast).filter(candidate -> prompt.equals(candidate.getPromptText())).findFirst().orElseThrow();
    }
    private Label label(Stage stage, String selector) { return (Label) stage.getScene().lookup(selector); }

    @FunctionalInterface private interface CheckedCondition { boolean isTrue() throws Exception; }
}
