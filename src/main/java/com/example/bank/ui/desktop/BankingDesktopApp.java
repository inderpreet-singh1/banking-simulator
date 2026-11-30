package com.example.bank.ui.desktop;

import com.example.bank.BankingContext;
import com.example.bank.exception.BankException;
import com.example.bank.model.*;
import com.example.bank.service.ActiveOperation;
import com.example.bank.service.AnalyticsSnapshot;
import com.example.bank.service.MonitoringSnapshot;
import com.example.bank.service.PdfDocumentService;
import com.example.bank.service.CsvDocumentService;
import com.example.bank.service.XlsxDocumentService;
import com.example.bank.service.UserPrincipal;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.prefs.Preferences;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

/** JavaFX desktop interface backed by the existing authentication and banking services. */
public final class BankingDesktopApp extends Application {
    private final ExecutorService workers = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "bank-desktop-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final PdfDocumentService pdfs = new PdfDocumentService();
    private final CsvDocumentService csvs = new CsvDocumentService();
    private final XlsxDocumentService excels = new XlsxDocumentService();
    private final AtomicBoolean monitorRequestRunning = new AtomicBoolean();
    private final Preferences preferences = Preferences.userNodeForPackage(BankingDesktopApp.class);
    private boolean darkTheme;
    private boolean hideBalances;
    private Stage stage;
    private BankingContext context;
    private UserPrincipal principal;
    private Function<String, java.io.File> excelFileChooserForTesting;
    private Label dashboardMessage;
    private TableView<BankAccount> accountsTable;
    private TableView<TransactionRecord> transactionsTable;
    private TableView<AccountMetric> accountMetricsTable;
    private TableView<ActiveOperation> activeOperationsTable;
    private TableView<TransactionRecord> recentTransactionsTable;
    private TableView<FraudAlert> fraudAlertsTable;
    private TableView<FraudRuleConfig> fraudRulesTable;
    private ComboBox<String> fraudRuleSelector;
    private CheckBox fraudRuleEnabled;
    private TextField fraudRuleWeight;
    private ComboBox<String> fraudAlertRuleFilter;
    private ComboBox<String> fraudAlertStatusFilter;
    private TextField fraudAlertSearch;
    private DatePicker fraudAlertFrom;
    private DatePicker fraudAlertThrough;
    private Label analyticsSummary;
    private Label monitorSummary;
    private Label monitorPerformance;
    private Label monitorSuccess;
    private Label monitorFailed;
    private Label monitorThreads;
    private Label fraudAnalyticsSummary;
    private LineChart<String, Number> amountChart;
    private BarChart<String, Number> countChart;
    private LineChart<Number, Number> monitorLatencyChart;
    private LineChart<Number, Number> monitorThroughputChart;
    private final XYChart.Series<Number, Number> executionSeries = new XYChart.Series<>();
    private final XYChart.Series<Number, Number> databaseSeries = new XYChart.Series<>();
    private final XYChart.Series<Number, Number> throughputSeries = new XYChart.Series<>();
    private int performanceSampleIndex;
    private Timeline monitorTimeline;

    public static void main(String[] args) { launch(args); }

    @Override public void start(Stage primaryStage) {
        stage = primaryStage;
        darkTheme = preferences.getBoolean("dark-theme", false);
        try {
            if (context == null) context = BankingContext.open();
            context.startBackgroundJobs();
            stage.setTitle("AVENOR BANK — Banking Beyond Boundaries");
            stage.setMinWidth(900);
            stage.setMinHeight(620);
            showLogin();
        } catch (RuntimeException e) {
            showFatal("Could not start the banking application: " + message(e));
        }
    }

    @Override public void stop() {
        if (monitorTimeline != null) monitorTimeline.stop();
        workers.shutdownNow();
        if (context != null) { context.stopBackgroundJobs(); context.database().close(); }
    }

    void setContextForTesting(BankingContext context) { this.context = java.util.Objects.requireNonNull(context); }
    void setExcelFileChooserForTesting(Function<String, java.io.File> chooser) {
        this.excelFileChooserForTesting = java.util.Objects.requireNonNull(chooser);
    }

    private void showLogin() {
        Label message = new Label("Secure account access powered by the banking service.");
        message.setId("login-message");
        message.setWrapText(true);
        TextField username = new TextField();
        username.setId("login-username");
        username.setPromptText("Username");
        PasswordField password = new PasswordField();
        password.setId("login-password");
        password.setPromptText("Password");
        Button login = primaryButton("Sign in");
        login.setId("login-button");
        Button register = secondaryButton("Register customer");
        register.setId("register-button");
        Button resetPassword = secondaryButton("Reset password");
        login.setDefaultButton(true);
        login.setOnAction(event -> {
            String name = username.getText();
            char[] secret = password.getText().toCharArray();
            runAsync(() -> context.auth().login(name, secret), signedIn -> {
            principal = signedIn;
            showDashboard();
            }, message, login);
        });
        password.setOnAction(event -> login.fire());
        register.setOnAction(event -> {
            String name = username.getText();
            char[] secret = password.getText().toCharArray();
            runAsync(() -> {
                context.auth().register(name, secret);
                return "Registration complete. You can now sign in.";
            }, result -> { password.clear(); message.setText(result); }, message, register);
        });
        resetPassword.setOnAction(event -> {
            Dialog<ButtonType> dialog = new Dialog<>();
            dialog.setTitle("Reset password");
            dialog.setHeaderText("Use an administrator-issued one-time code");
            ButtonType reset = new ButtonType("Reset password", ButtonBar.ButtonData.OK_DONE);
            dialog.getDialogPane().getButtonTypes().addAll(reset, ButtonType.CANCEL);
            TextField resetUsername = new TextField(username.getText()); resetUsername.setPromptText("Username");
            TextField token = new TextField(); token.setPromptText("One-time reset code");
            PasswordField newPassword = new PasswordField(); newPassword.setPromptText("New password (12+ characters)");
            VBox fields = new VBox(10, label("Username"), resetUsername, label("Reset code"), token,
                    label("New password"), newPassword);
            dialog.getDialogPane().setContent(fields);
            dialog.showAndWait().filter(reset::equals).ifPresent(ignored -> {
                String name = resetUsername.getText();
                String code = token.getText();
                char[] secret = newPassword.getText().toCharArray();
                runAsync(() -> {
                    context.auth().resetPassword(name, code, secret);
                    return "Password reset. Sign in with your new password.";
                }, message::setText, message, resetPassword);
            });
        });

        VBox form = new VBox(14, label("Username"), username, label("Password"), password,
                login, register, resetPassword, message);
        form.setMaxWidth(390);
        form.setPadding(new Insets(34));
        form.getStyleClass().add("card");
        VBox branding = new VBox(12,
                styledLabel("AVENOR BANK", "eyebrow"),
                styledLabel("Banking Beyond\nBoundaries.", "hero-title"),
                styledLabel("Sign in to access your accounts, make instant transfers, and review your financial portfolio.", "hero-copy"));
        branding.setPadding(new Insets(50));
        branding.getStyleClass().add("hero");
        HBox content = new HBox(34, branding, form);
        content.setAlignment(Pos.CENTER);
        content.setPadding(new Insets(30));
        StackPane root = new StackPane(content);
        root.getStyleClass().add("page");
        stage.setScene(scene(root));
        stage.show();
    }

    private void showDashboard() {
        BorderPane root = new BorderPane();
        root.getStyleClass().add("page");
        HBox header = new HBox(16);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(18, 26, 18, 26));
        header.getStyleClass().add("topbar");
        VBox brand = new VBox(3, styledLabel("AVENOR BANK", "eyebrow"), styledLabel("Account Workspace", "title"));
        HBox.setHgrow(brand, Priority.ALWAYS);
        Label who = new Label(principal.username() + "  ·  " + principal.role());
        Button changePassword = secondaryButton("Change password");
        Button eyeToggle = secondaryButton("Hide balances");
        eyeToggle.setId("eye-toggle");
        Button themeToggle = secondaryButton(darkTheme ? "Light mode" : "Dark mode");
        Button logout = secondaryButton("Sign out");
        eyeToggle.setOnAction(event -> {
            hideBalances = !hideBalances;
            eyeToggle.setText(hideBalances ? "Show balances" : "Hide balances");
            if (accountsTable != null) accountsTable.refresh();
        });
        changePassword.setOnAction(event -> passwordDialog());
        themeToggle.setOnAction(event -> {
            darkTheme = !darkTheme;
            preferences.putBoolean("dark-theme", darkTheme);
            root.getStyleClass().remove("dark-theme");
            if (darkTheme) root.getStyleClass().add("dark-theme");
            themeToggle.setText(darkTheme ? "Light mode" : "Dark mode");
        });
        logout.setOnAction(event -> { if (monitorTimeline != null) monitorTimeline.stop(); principal = null; showLogin(); });
        header.getChildren().addAll(brand, who, eyeToggle, themeToggle, changePassword, logout);

        dashboardMessage = new Label("Transactions are processed by the same JDBC-backed services used by the console app.");
        dashboardMessage.getStyleClass().add("message");
        accountsTable = accountTable();
        TabPane tabs = new TabPane();
        tabs.setId("dashboard-tabs");
        tabs.getTabs().add(tab("Analytics", analyticsTab()));
        tabs.getTabs().add(tab("Accounts", accountsTab()));
        tabs.getTabs().add(tab("Profile", profileTab()));
        tabs.getTabs().add(tab("Transactions", operationsTab()));
        tabs.getTabs().add(tab("Statements", statementTab()));
        tabs.getTabs().add(tab("Services & PIN", servicesAndPinTab()));
        if (principal.role() == Role.ADMIN) {
            tabs.getTabs().add(tab("Administration", adminTab()));
            tabs.getTabs().add(tab("Live monitor", monitorTab()));
        }
        VBox center = new VBox(12, dashboardMessage, tabs);
        center.setPadding(new Insets(18, 24, 24, 24));
        VBox.setVgrow(tabs, Priority.ALWAYS);
        root.setTop(header);
        root.setCenter(center);
        stage.setScene(scene(root));
        refreshAccounts();
        refreshAnalytics(30);
        if (principal.role() == Role.ADMIN) {
            refreshMonitor();
            monitorTimeline = new Timeline(new KeyFrame(Duration.seconds(2), event -> refreshMonitor()));
            monitorTimeline.setCycleCount(Animation.INDEFINITE);
            monitorTimeline.play();
        }
    }

    private VBox analyticsTab() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20));
        analyticsSummary = styledLabel("Loading transaction analytics…", "muted");
        ComboBox<Integer> days = new ComboBox<>(FXCollections.observableArrayList(7, 30, 90));
        days.getSelectionModel().select(Integer.valueOf(30));
        Button refresh = secondaryButton("Refresh analytics");
        refresh.setOnAction(event -> refreshAnalytics(days.getValue()));
        amountChart = new LineChart<>(new CategoryAxis(), new NumberAxis());
        amountChart.setTitle("Successful transaction amount by day");
        amountChart.setAnimated(false);
        amountChart.setCreateSymbols(false);
        countChart = new BarChart<>(new CategoryAxis(), new NumberAxis());
        countChart.setTitle("Transaction outcomes by type");
        countChart.setAnimated(false);
        accountMetricsTable = new TableView<>();
        addColumn(accountMetricsTable, "Account type", "type", row -> row.type().name());
        addColumn(accountMetricsTable, "Status", "status", row -> row.status().name());
        addColumn(accountMetricsTable, "Accounts", "count", row -> Long.toString(row.accountCount()));
        addColumn(accountMetricsTable, "Combined balance", "balance", row -> row.totalBalance().toPlainString());
        accountMetricsTable.setPrefHeight(180);
        HBox controls = new HBox(10, new Label("History range"), days, refresh);
        controls.setAlignment(Pos.CENTER_LEFT);
        content.getChildren().addAll(styledLabel("Analytics from recorded transactions", "section-title"), controls,
                analyticsSummary, amountChart, countChart, styledLabel("Account statistics", "section-title"), accountMetricsTable);
        VBox.setVgrow(amountChart, Priority.ALWAYS);
        VBox.setVgrow(countChart, Priority.ALWAYS);
        return content;
    }

    private void refreshAnalytics(int days) {
        runAsync(() -> context.banking().analytics(days, principal), this::showAnalytics, analyticsSummary);
    }

    private void showAnalytics(AnalyticsSnapshot snapshot) {
        analyticsSummary.setText(snapshot.from() + " through " + snapshot.through() + " · successful " +
                snapshot.statusCounts().get(TransactionStatus.SUCCESS) + " · failed " + snapshot.statusCounts().get(TransactionStatus.FAILED));
        Map<LocalDate, Map<TransactionType, BigDecimal>> amounts = new java.util.TreeMap<>();
        Map<TransactionType, Long> successes = new java.util.EnumMap<>(TransactionType.class);
        Map<TransactionType, Long> failures = new java.util.EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) { successes.put(type, 0L); failures.put(type, 0L); }
        for (var metric : snapshot.dailyTransactions()) {
            amounts.computeIfAbsent(metric.date(), ignored -> new java.util.EnumMap<>(TransactionType.class))
                    .put(metric.type(), metric.successfulAmount());
            successes.merge(metric.type(), metric.successfulCount(), Long::sum);
            failures.merge(metric.type(), metric.failedCount(), Long::sum);
        }
        amountChart.getData().clear();
        for (TransactionType type : List.of(TransactionType.DEPOSIT, TransactionType.WITHDRAW, TransactionType.TRANSFER)) {
            XYChart.Series<String, Number> series = new XYChart.Series<>();
            series.setName(type.name());
            for (LocalDate date = snapshot.from(); !date.isAfter(snapshot.through()); date = date.plusDays(1)) {
                BigDecimal value = amounts.getOrDefault(date, Map.of()).getOrDefault(type, BigDecimal.ZERO);
                series.getData().add(new XYChart.Data<>(date.toString().substring(5), value));
            }
            amountChart.getData().add(series);
        }
        countChart.getData().clear();
        XYChart.Series<String, Number> successful = new XYChart.Series<>(); successful.setName("Success");
        XYChart.Series<String, Number> failed = new XYChart.Series<>(); failed.setName("Failed");
        for (TransactionType type : List.of(TransactionType.DEPOSIT, TransactionType.WITHDRAW, TransactionType.TRANSFER)) {
            successful.getData().add(new XYChart.Data<>(type.name(), BigDecimal.valueOf(successes.get(type))));
            failed.getData().add(new XYChart.Data<>(type.name(), BigDecimal.valueOf(failures.get(type))));
        }
        countChart.getData().addAll(successful, failed);
        accountMetricsTable.setItems(FXCollections.observableArrayList(snapshot.accountMetrics()));
    }

    private VBox monitorTab() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20));
        monitorSummary = styledLabel("Waiting for live transaction data…", "muted");
        monitorPerformance = styledLabel("Performance metrics start with this application session.", "muted");
        monitorPerformance.setWrapText(true);
        monitorSuccess = styledLabel("Successful: —", "title");
        monitorFailed = styledLabel("Failed: —", "title");
        monitorThreads = styledLabel("Active threads: —", "title");
        activeOperationsTable = new TableView<>();
        addColumn(activeOperationsTable, "Operation", "type", row -> row.type().name());
        addColumn(activeOperationsTable, "Status", "status", ActiveOperation::status);
        addColumn(activeOperationsTable, "Amount", "amount", row -> row.amount().toPlainString());
        addColumn(activeOperationsTable, "Worker thread", "thread", ActiveOperation::threadName);
        addColumn(activeOperationsTable, "Started", "started", row -> row.startedAt().toString());
        recentTransactionsTable = transactionTable();
        fraudAlertsTable = new TableView<>();
        addColumn(fraudAlertsTable, "Severity", "severity", FraudAlert::severity);
        addColumn(fraudAlertsTable, "Risk / 100", "riskScore", row -> Integer.toString(row.riskScore()));
        addColumn(fraudAlertsTable, "Rule", "rule", FraudAlert::ruleCode);
        addColumn(fraudAlertsTable, "Actor", "actor", FraudAlert::actorUsername);
        addColumn(fraudAlertsTable, "Account", "account", row -> row.accountNumber() == null ? "—" : row.accountNumber().toString());
        addColumn(fraudAlertsTable, "Review", "review", row -> row.reviewStatus().name());
        addColumn(fraudAlertsTable, "Reviewed by", "reviewer", row -> row.reviewedBy() == null ? "—" : row.reviewedBy());
        addColumn(fraudAlertsTable, "Description", "description", FraudAlert::description);
        addColumn(fraudAlertsTable, "Time", "time", row -> row.createdAt().toString());
        fraudAnalyticsSummary = styledLabel("Fraud analytics will update with the live monitor.", "muted");
        fraudAnalyticsSummary.setWrapText(true);
        fraudAlertRuleFilter = new ComboBox<>(FXCollections.observableArrayList(
                "All rules", "LARGE_AMOUNT", "RAPID_ACTIVITY", "REPEATED_FAILURES", "WITHDRAWAL_PATTERN"));
        fraudAlertRuleFilter.getSelectionModel().selectFirst();
        fraudAlertStatusFilter = new ComboBox<>(FXCollections.observableArrayList(
                "All statuses", "NEW", "REVIEWED", "DISMISSED", "ESCALATED"));
        fraudAlertStatusFilter.getSelectionModel().selectFirst();
        fraudAlertSearch = new TextField(); fraudAlertSearch.setPromptText("Actor, account, or transaction ID");
        fraudAlertFrom = new DatePicker(); fraudAlertFrom.setPromptText("From date");
        fraudAlertThrough = new DatePicker(); fraudAlertThrough.setPromptText("Through date");
        Button filterAlerts = secondaryButton("Filter alerts");
        filterAlerts.setOnAction(event -> refreshMonitor());
        Button exportAlerts = secondaryButton("Export filtered CSV");
        exportAlerts.setOnAction(event -> {
            java.io.File target = chooseCsvFile("fraud-alert-report.csv");
            if (target == null) return;
            List<FraudAlert> selectedAlerts = List.copyOf(fraudAlertsTable.getItems());
            runAsync(() -> Files.write(target.toPath(), csvs.fraudAlerts(selectedAlerts)),
                    path -> showMessage("Exported " + selectedAlerts.size() + " filtered fraud alerts to " + path), null, exportAlerts);
        });
        Button exportExcelAlerts = secondaryButton("Export filtered Excel");
        exportExcelAlerts.setOnAction(event -> {
            java.io.File target = chooseExcelFile("fraud-alert-report.xlsx");
            if (target == null) return;
            List<FraudAlert> selectedAlerts = List.copyOf(fraudAlertsTable.getItems());
            runAsync(() -> Files.write(target.toPath(), excels.fraudAlerts(selectedAlerts)),
                    path -> showMessage("Exported " + selectedAlerts.size() + " filtered fraud alerts to " + path), null, exportExcelAlerts);
        });
        HBox alertFilters = new HBox(10, fraudAlertRuleFilter, fraudAlertStatusFilter, fraudAlertSearch,
                fraudAlertFrom, fraudAlertThrough, filterAlerts, exportAlerts, exportExcelAlerts);
        alertFilters.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(fraudAlertSearch, Priority.ALWAYS);
        ComboBox<FraudAlertStatus> reviewStatus = new ComboBox<>(FXCollections.observableArrayList(
                FraudAlertStatus.REVIEWED, FraudAlertStatus.DISMISSED, FraudAlertStatus.ESCALATED));
        reviewStatus.getSelectionModel().select(FraudAlertStatus.REVIEWED);
        TextField reviewNotes = new TextField(); reviewNotes.setPromptText("Optional review note (max 500 characters)");
        Button saveReview = secondaryButton("Save selected alert review");
        saveReview.setOnAction(event -> {
            FraudAlert selected = fraudAlertsTable.getSelectionModel().getSelectedItem();
            if (selected == null) { showMessage("Select a fraud alert first."); return; }
            String id = selected.id();
            FraudAlertStatus next = reviewStatus.getValue();
            String notes = reviewNotes.getText();
            runAsync(() -> context.banking().reviewFraudAlert(id, next, notes, principal),
                    ignored -> { reviewNotes.clear(); showMessage("Fraud alert review saved."); refreshMonitor(); }, null, saveReview);
        });
        HBox reviewControls = new HBox(10, reviewStatus, reviewNotes, saveReview);
        reviewControls.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(reviewNotes, Priority.ALWAYS);
        VBox fraudRuleControls = fraudRuleControls();
        HBox totals = new HBox(28, monitorSuccess, monitorFailed, monitorThreads);
        NumberAxis latencyX = new NumberAxis(); latencyX.setLabel("Recent monitor samples");
        NumberAxis latencyY = new NumberAxis(); latencyY.setLabel("Milliseconds");
        monitorLatencyChart = new LineChart<>(latencyX, latencyY);
        monitorLatencyChart.setTitle("Transaction and database latency");
        monitorLatencyChart.setAnimated(false); monitorLatencyChart.setCreateSymbols(false);
        executionSeries.setName("Average execution"); databaseSeries.setName("Average database");
        monitorLatencyChart.getData().addAll(executionSeries, databaseSeries);
        NumberAxis throughputX = new NumberAxis(); throughputX.setLabel("Recent monitor samples");
        NumberAxis throughputY = new NumberAxis(); throughputY.setLabel("Transactions per second");
        monitorThroughputChart = new LineChart<>(throughputX, throughputY);
        monitorThroughputChart.setTitle("Rolling throughput");
        monitorThroughputChart.setAnimated(false); monitorThroughputChart.setCreateSymbols(false);
        throughputSeries.setName("TPS"); monitorThroughputChart.getData().add(throughputSeries);
        HBox performanceCharts = new HBox(14, monitorLatencyChart, monitorThroughputChart);
        HBox.setHgrow(monitorLatencyChart, Priority.ALWAYS); HBox.setHgrow(monitorThroughputChart, Priority.ALWAYS);
        monitorLatencyChart.setPrefHeight(280); monitorThroughputChart.setPrefHeight(280);
        content.getChildren().addAll(styledLabel("Live transactions and fraud alerts", "section-title"), monitorSummary, monitorPerformance, totals, performanceCharts,
                styledLabel("Currently processing", "title"), activeOperationsTable,
                styledLabel("Recent transactions", "title"), recentTransactionsTable,
                styledLabel("Fraud alerts", "title"), fraudAnalyticsSummary, alertFilters, fraudAlertsTable, reviewControls,
                styledLabel("Fraud scoring rules", "title"), fraudRulesTable, fraudRuleControls);
        VBox.setVgrow(activeOperationsTable, Priority.ALWAYS);
        VBox.setVgrow(recentTransactionsTable, Priority.ALWAYS);
        VBox.setVgrow(fraudAlertsTable, Priority.ALWAYS);
        VBox.setVgrow(fraudRulesTable, Priority.ALWAYS);
        return content;
    }

    private VBox fraudRuleControls() {
        fraudRulesTable = new TableView<>();
        addColumn(fraudRulesTable, "Rule", "rule", FraudRuleConfig::ruleCode);
        addColumn(fraudRulesTable, "Enabled", "enabled", rule -> rule.enabled() ? "Yes" : "No");
        addColumn(fraudRulesTable, "Risk weight", "weight", rule -> Integer.toString(rule.weight()));
        addColumn(fraudRulesTable, "Last changed by", "updatedBy", rule -> rule.updatedBy() == null ? "Default" : rule.updatedBy());
        fraudRuleSelector = new ComboBox<>();
        fraudRuleSelector.setPromptText("Select rule");
        fraudRuleEnabled = new CheckBox("Enabled");
        fraudRuleWeight = new TextField();
        fraudRuleWeight.setPromptText("Risk weight 1–100");
        fraudRuleSelector.valueProperty().addListener((observable, previous, code) -> {
            if (code == null) return;
            fraudRulesTable.getItems().stream().filter(rule -> rule.ruleCode().equals(code)).findFirst().ifPresent(rule -> {
                fraudRuleEnabled.setSelected(rule.enabled());
                fraudRuleWeight.setText(Integer.toString(rule.weight()));
            });
        });
        Button save = secondaryButton("Save fraud rule");
        save.setOnAction(event -> {
            String code = fraudRuleSelector.getValue();
            if (code == null) { showMessage("Select a fraud rule first."); return; }
            final int weight;
            try { weight = Integer.parseInt(fraudRuleWeight.getText().trim()); }
            catch (RuntimeException e) { showMessage("Risk weight must be a whole number from 1 to 100."); return; }
            boolean enabled = fraudRuleEnabled.isSelected();
            runAsync(() -> context.banking().updateFraudRule(code, enabled, weight, principal),
                    ignored -> { showMessage("Fraud rule settings saved."); refreshMonitor(); }, null, save);
        });
        HBox editor = new HBox(10, fraudRuleSelector, fraudRuleEnabled, fraudRuleWeight, save);
        editor.setAlignment(Pos.CENTER_LEFT);
        return new VBox(10, editor);
    }

    private void refreshMonitor() {
        if (principal == null || principal.role() != Role.ADMIN || !monitorRequestRunning.compareAndSet(false, true)) return;
        String rule = fraudAlertRuleFilter == null || "All rules".equals(fraudAlertRuleFilter.getValue()) ? null : fraudAlertRuleFilter.getValue();
        String selectedStatus = fraudAlertStatusFilter == null || "All statuses".equals(fraudAlertStatusFilter.getValue()) ? null : fraudAlertStatusFilter.getValue();
        FraudAlertStatus status = selectedStatus == null ? null : FraudAlertStatus.valueOf(selectedStatus);
        String search = fraudAlertSearch == null ? null : fraudAlertSearch.getText();
        LocalDate from = fraudAlertFrom == null ? null : fraudAlertFrom.getValue();
        LocalDate through = fraudAlertThrough == null ? null : fraudAlertThrough.getValue();
        workers.submit(() -> {
            try {
                MonitoringSnapshot snapshot = context.banking().monitoring(rule, status, search, from, through, principal);
                FraudAnalyticsSnapshot fraudAnalytics = context.banking().fraudAnalytics(principal);
                List<FraudRuleConfig> rules = context.banking().fraudRules(principal);
                Platform.runLater(() -> {
                    var performance = snapshot.performance();
                    monitorSummary.setText("Processing " + snapshot.activeCount() + " operation(s) on " + snapshot.activeThreads().size() + " active thread(s).");
                    monitorPerformance.setText(String.format(java.util.Locale.ROOT,
                            "Since startup: %d completed · avg %.2f ms · max %.2f ms · peak concurrency %d · %.2f TPS · DB avg %.2f ms · local lock contention %d / avg wait %.2f ms · account row-lock avg %.2f ms",
                            performance.completedTransactions(), performance.averageExecutionMillis(), performance.maximumExecutionMillis(),
                            performance.maximumConcurrentTransactions(), performance.transactionsPerSecond(),
                            performance.averageDatabaseMillis(), performance.lockContentions(), performance.averageLockWaitMillis(),
                            performance.averageAccountLockMillis()));
                    appendMetricSample(executionSeries, performance.averageExecutionMillis());
                    appendMetricSample(databaseSeries, performance.averageDatabaseMillis());
                    appendMetricSample(throughputSeries, performance.transactionsPerSecond());
                    monitorSuccess.setText("Successful: " + snapshot.statusCounts().get(TransactionStatus.SUCCESS));
                    monitorFailed.setText("Failed: " + snapshot.statusCounts().get(TransactionStatus.FAILED));
                    monitorThreads.setText("Active threads: " + snapshot.activeThreads().size());
                    fraudAnalyticsSummary.setText("Alerts " + fraudAnalytics.totalAlerts() + " · awaiting review " + fraudAnalytics.openAlerts()
                            + " · high risk " + fraudAnalytics.highRiskAlerts() + " · average risk "
                            + fraudAnalytics.averageRiskScore().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                            + "/100 · by rule " + fraudAnalytics.alertsByRule());
                    activeOperationsTable.setItems(FXCollections.observableArrayList(snapshot.activeOperations()));
                    recentTransactionsTable.setItems(FXCollections.observableArrayList(snapshot.recentTransactions()));
                    String selectedAlertId = fraudAlertsTable.getSelectionModel().getSelectedItem() == null ? null : fraudAlertsTable.getSelectionModel().getSelectedItem().id();
                    fraudAlertsTable.setItems(FXCollections.observableArrayList(snapshot.fraudAlerts()));
                    if (selectedAlertId != null) snapshot.fraudAlerts().stream().filter(alert -> alert.id().equals(selectedAlertId))
                            .findFirst().ifPresent(alert -> fraudAlertsTable.getSelectionModel().select(alert));
                    fraudRulesTable.setItems(FXCollections.observableArrayList(rules));
                    String selectedRule = fraudRuleSelector.getValue();
                    fraudRuleSelector.setItems(FXCollections.observableArrayList(rules.stream().map(FraudRuleConfig::ruleCode).toList()));
                    if (selectedRule != null && fraudRuleSelector.getItems().contains(selectedRule)) fraudRuleSelector.setValue(selectedRule);
                    else if (!fraudRuleSelector.getItems().isEmpty()) fraudRuleSelector.setValue(fraudRuleSelector.getItems().get(0));
                });
            } catch (RuntimeException e) {
                Platform.runLater(() -> { if (monitorSummary != null) monitorSummary.setText(message(e)); });
            } finally { monitorRequestRunning.set(false); }
        });
    }

    private VBox accountsTab() {
        VBox content = new VBox(16);
        content.setPadding(new Insets(20));
        Label title = styledLabel("Your accounts", "section-title");
        accountsTable.setPrefHeight(300);
        Button details = secondaryButton("View selected account details");
        details.setOnAction(event -> {
            BankAccount selected = accountsTable.getSelectionModel().getSelectedItem();
            if (selected == null) { showMessage("Select an account first."); return; }
            runAsync(() -> {
                BankAccount account = context.banking().getAccount(selected.accountNumber(), principal);
                TransactionPage activity = context.banking().statementPage(account.accountNumber(), null, null, null, 0, 10, principal);
                StringBuilder text = new StringBuilder("Account ").append(account.accountNumber()).append("\n")
                        .append("Owner: ").append(account.ownerUsername()).append("\nType: ").append(account.type())
                        .append("\nStatus: ").append(account.status()).append("\nBalance: ").append(account.balance())
                        .append("\nMinimum balance: ").append(account.minimumBalance()).append("\nOpened: ").append(account.createdAt())
                        .append("\n\nLatest transactions:");
                for (TransactionRecord row : activity.transactions()) text.append("\n").append(row.createdAt()).append(" · ")
                        .append(row.type()).append(" · ").append(row.status()).append(" · ").append(row.amount()).append(" · ").append(row.id());
                return text.toString();
            }, summary -> {
                Alert dialog = new Alert(Alert.AlertType.INFORMATION, summary, ButtonType.OK);
                dialog.setTitle("Account details"); dialog.setHeaderText("Account " + selected.accountNumber());
                dialog.getDialogPane().setPrefWidth(640);
                dialog.showAndWait();
            }, null, details);
        });
        content.getChildren().addAll(title, accountsTable, details, new Separator(), openAccountForm());
        VBox.setVgrow(accountsTable, Priority.ALWAYS);
        return content;
    }

    private VBox profileTab() {
        VBox content = new VBox(16);
        content.setPadding(new Insets(20));
        Label identity = styledLabel("Signed in as " + principal.username() + " · " + principal.role(), "section-title");
        Label summary = styledLabel("Loading visible account summary…", "muted");
        TextField displayName = new TextField();
        displayName.setId("profile-display-name");
        displayName.setPromptText("Display name");
        Label profileMessage = styledLabel("Loading profile…", "muted");
        profileMessage.setId("profile-message");
        Button saveProfile = primaryButton("Save profile");
        saveProfile.setId("profile-save-button");
        Button refresh = secondaryButton("Refresh profile");
        Button updatePassword = secondaryButton("Change password");
        runAsync(() -> context.auth().displayName(principal), displayName::setText, profileMessage);
        saveProfile.setOnAction(event -> {
            String requestedName = displayName.getText();
            runAsync(() -> {
                context.auth().updateDisplayName(principal, requestedName);
                return context.auth().displayName(principal);
            }, savedName -> {
                displayName.setText(savedName);
                profileMessage.setText("Profile updated.");
            }, profileMessage, saveProfile);
        });
        refresh.setOnAction(event -> {
            runAsync(() -> {
                List<BankAccount> visible = context.banking().accounts(principal);
                BigDecimal total = visible.stream().map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
                return "Visible accounts: " + visible.size() + " · Combined balance: " + total.toPlainString();
            }, summary::setText, summary, refresh);
            runAsync(() -> context.auth().displayName(principal), displayName::setText, profileMessage);
        });
        updatePassword.setOnAction(event -> passwordDialog());
        content.getChildren().addAll(identity, styledLabel("Profile", "section-title"), displayName, saveProfile, profileMessage, summary,
                styledLabel("Security", "section-title"),
                styledLabel("Passwords are hashed before storage. Changing your password revokes other active browser sessions.", "muted"),
                new HBox(10, refresh, updatePassword));
        refresh.fire();
        return content;
    }

    private void appendMetricSample(XYChart.Series<Number, Number> series, double value) {
        series.getData().add(new XYChart.Data<>(performanceSampleIndex, value));
        if (series.getData().size() > 30) series.getData().remove(0);
        if (series == throughputSeries) performanceSampleIndex++;
    }

    private HBox openAccountForm() {
        TextField owner = new TextField(); owner.setPromptText("Owner username");
        ComboBox<AccountType> type = new ComboBox<>(FXCollections.observableArrayList(AccountType.values()));
        type.getSelectionModel().select(AccountType.SAVINGS);
        TextField opening = new TextField(); opening.setPromptText("Opening balance");
        boolean customer = principal.role() == Role.CUSTOMER;
        boolean hasPin = !customer || context.pins().hasPin(principal);
        PasswordField pin = new PasswordField();
        pin.setPromptText("4-6 digit Transaction PIN");
        PasswordField confirmPin = new PasswordField();
        confirmPin.setPromptText("Confirm Transaction PIN");
        Button create = primaryButton("Open account");
        create.setOnAction(event -> {
            String ownerName = principal.role() == Role.ADMIN ? owner.getText().trim() : principal.username();
            AccountType selectedType = type.getValue();
            String openingAmount = opening.getText();
            char[] enteredPin = pin.getText().toCharArray();
            char[] confirmedPin = confirmPin.getText().toCharArray();
            runAsync(() -> customer
                    ? context.banking().createAccountWithPin(ownerName, selectedType, money(openingAmount), enteredPin,
                            confirmedPin, context.pins(), principal)
                    : context.banking().createAccount(ownerName, selectedType, money(openingAmount), principal), account -> {
            owner.clear(); opening.clear(); pin.clear(); confirmPin.clear();
            showMessage("Account " + account.accountNumber() + " opened successfully.");
            refreshAccounts();
            }, null);
        });
        HBox row = new HBox(10, type, opening);
        if (customer && !hasPin) row.getChildren().addAll(pin, confirmPin);
        if (principal.role() == Role.ADMIN) row.getChildren().add(0, owner);
        row.getChildren().add(create);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(opening, Priority.ALWAYS);
        HBox.setHgrow(owner, Priority.ALWAYS);
        return row;
    }

    private VBox operationsTab() {
        VBox content = new VBox(18);
        content.setPadding(new Insets(20));
        content.getChildren().add(styledLabel("Account operations", "section-title"));
        content.getChildren().add(styledLabel("Limits per movement: " +
                context.banking().transactionLimits().maximumPerTransaction().toPlainString() + " · Daily: " +
                context.banking().transactionLimits().maximumPerDay().toPlainString(), "muted"));
        content.getChildren().add(operationForm("Deposit", false));
        content.getChildren().add(operationForm("Withdraw", false));
        content.getChildren().add(new Separator());
        content.getChildren().add(operationForm("Transfer", true));
        content.getChildren().add(styledLabel("Savings accounts retain their minimum balance; current accounts may reach zero.", "muted"));
        return content;
    }

    private HBox operationForm(String title, boolean transfer) {
        TextField account = new TextField(); account.setPromptText(transfer ? "From account" : "Account number");
        TextField destination = new TextField(); destination.setPromptText("To account");
        TextField amount = new TextField(); amount.setPromptText("Amount");
        String operationId = title.toLowerCase(java.util.Locale.ROOT);
        account.setId("operation-" + operationId + "-account");
        destination.setId("operation-" + operationId + "-destination");
        amount.setId("operation-" + operationId + "-amount");
        Button submit = primaryButton(title);
        submit.setId("operation-" + operationId + "-submit");
        if (title.equals("Deposit")) submit.getStyleClass().add("credit-button");
        if (title.equals("Withdraw")) submit.getStyleClass().add("debit-button");
        submit.setOnAction(event -> {
            long accountNumber;
            Long destinationNumber = null;
            BigDecimal value;
            try {
                accountNumber = number(account.getText());
                if (transfer) destinationNumber = number(destination.getText());
                value = money(amount.getText());
            } catch (RuntimeException error) {
                showMessage(message(error));
                return;
            }
            final long selectedAccountNumber = accountNumber;
            final Long selectedDestinationNumber = destinationNumber;
            final BigDecimal selectedAmount = value;
            String description = transfer
                    ? "Transfer " + selectedAmount.toPlainString() + " from account " + selectedAccountNumber + " to account " + selectedDestinationNumber + "?"
                    : title + " " + selectedAmount.toPlainString() + " " + (title.equals("Deposit") ? "into" : "from") + " account " + selectedAccountNumber + "?";
            Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION, description, ButtonType.CANCEL);
            confirmation.initOwner(stage);
            confirmation.setTitle("Confirm " + title.toLowerCase(java.util.Locale.ROOT));
            confirmation.setHeaderText("Review this transaction");
            ButtonType confirm = new ButtonType("Confirm", ButtonBar.ButtonData.OK_DONE);
            confirmation.getButtonTypes().add(confirm);
            if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != confirm) return;
            char[] transferPin = null;
            if (transfer) {
                Dialog<String> pinDialog = new Dialog<>();
                pinDialog.initOwner(stage);
                pinDialog.setTitle("Transaction PIN");
                pinDialog.setHeaderText("Enter your 4-6 digit Transaction PIN to authorize this transfer");
                ButtonType okBtn = new ButtonType("Authorize", ButtonBar.ButtonData.OK_DONE);
                pinDialog.getDialogPane().getButtonTypes().addAll(okBtn, ButtonType.CANCEL);
                PasswordField pinInput = new PasswordField();
                pinInput.setId("transfer-pin-input");
                pinInput.setPromptText("4-6 digit PIN");
                pinDialog.getDialogPane().setContent(new VBox(8, new Label("Transaction PIN"), pinInput));
                pinDialog.setResultConverter(btn -> okBtn.equals(btn) ? pinInput.getText() : null);
                String entered = pinDialog.showAndWait().orElse(null);
                if (entered == null) return;
                transferPin = entered.toCharArray();
            }
            final char[] finalTransferPin = transferPin;
            String idempotencyKey = UUID.randomUUID().toString();
            runAsync(() -> {
                if (transfer) {
                    return context.banking().transferWithPin(selectedAccountNumber, selectedDestinationNumber,
                            selectedAmount, "JavaFX Transfer", finalTransferPin, context.pins(), principal, idempotencyKey);
                }
                if (title.equals("Deposit")) return context.banking().deposit(selectedAccountNumber, selectedAmount, principal, idempotencyKey);
                return context.banking().withdraw(selectedAccountNumber, selectedAmount, principal, idempotencyKey);
            }, result -> {
            amount.clear();
            showMessage(title + " completed · transaction " + result.id());
            refreshAccounts();
            if (transactionsTable != null) refreshStatement(null, null, null, null);
            }, null, submit);
        });
        HBox row = new HBox(10, new Label(title), account);
        if (transfer) row.getChildren().add(destination);
        row.getChildren().addAll(amount, submit);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(account, Priority.ALWAYS);
        HBox.setHgrow(destination, Priority.ALWAYS);
        HBox.setHgrow(amount, Priority.ALWAYS);
        return row;
    }

    private VBox statementTab() {
        VBox content = new VBox(12);
        content.setPadding(new Insets(20));
        TextField account = new TextField(); account.setPromptText("Account (optional)");
        DatePicker from = new DatePicker(); from.setPromptText("From");
        DatePicker through = new DatePicker(); through.setPromptText("Through");
        ComboBox<TransactionStatus> status = new ComboBox<>(FXCollections.observableArrayList(TransactionStatus.values()));
        status.setPromptText("Any status");
        Button filter = primaryButton("Filter");
        TextField transactionId = new TextField(); transactionId.setPromptText("Search transaction ID");
        Button search = secondaryButton("Search ID");
        Button previousPage = secondaryButton("Previous page");
        Button nextPage = secondaryButton("Next page");
        Label pageSummary = styledLabel("Filter to load transaction history.", "muted");
        int[] currentPage = {0};
        Button saveStatement = secondaryButton("Save statement PDF");
        Button saveCsv = secondaryButton("Export CSV");
        Button saveExcel = secondaryButton("Export Excel");
        Button saveReceipt = secondaryButton("Save selected receipt PDF");
        transactionsTable = transactionTable();
        Runnable[] loadPage = new Runnable[1];
        loadPage[0] = () -> {
            String accountText = account.getText();
            LocalDate fromDate = from.getValue();
            LocalDate throughDate = through.getValue();
            TransactionStatus selectedStatus = status.getValue();
            int requestedPage = currentPage[0];
            runAsync(() -> {
                Long number = accountText.isBlank() ? null : number(accountText);
                return context.banking().statementPage(number, fromDate, throughDate, selectedStatus, requestedPage, 25, principal);
            }, result -> {
                if (result.totalPages() > 0 && requestedPage >= result.totalPages()) {
                    currentPage[0] = (int) Math.min(Integer.MAX_VALUE, result.totalPages() - 1);
                    loadPage[0].run();
                    return;
                }
                showTransactions(result.transactions());
                long first = result.totalRecords() == 0 ? 0 : (long) result.page() * result.pageSize() + 1;
                long last = Math.min(result.totalRecords(), (result.page() + 1L) * result.pageSize());
                pageSummary.setText("Showing " + first + "–" + last + " of " + result.totalRecords() +
                        " · page " + (result.totalPages() == 0 ? 0 : result.page() + 1) + " of " + result.totalPages());
                previousPage.setDisable(result.page() == 0);
                nextPage.setDisable(result.page() + 1L >= result.totalPages());
            }, pageSummary, filter);
        };
        filter.setOnAction(event -> {
            currentPage[0] = 0;
            loadPage[0].run();
        });
        previousPage.setDisable(true);
        nextPage.setDisable(true);
        previousPage.setOnAction(event -> { if (currentPage[0] > 0) { currentPage[0]--; loadPage[0].run(); } });
        nextPage.setOnAction(event -> { currentPage[0]++; loadPage[0].run(); });
        search.setOnAction(event -> {
            String id = transactionId.getText().trim();
            runAsync(() -> List.of(context.banking().findTransaction(id, principal)), rows -> {
                showTransactions(rows);
                pageSummary.setText("Transaction ID search result");
                previousPage.setDisable(true);
                nextPage.setDisable(true);
            }, pageSummary, search);
        });
        saveStatement.setOnAction(event -> {
            String accountText = account.getText();
            LocalDate fromDate = from.getValue();
            LocalDate throughDate = through.getValue();
            TransactionStatus selectedStatus = status.getValue();
            var target = choosePdfFile("bank-statement.pdf");
            if (target == null) return;
            runAsync(() -> {
                Long accountNumber = accountText.isBlank() ? null : number(accountText);
                var snapshot = context.banking().statementSnapshot(accountNumber, fromDate, throughDate, selectedStatus, principal);
                byte[] pdf = pdfs.statement(principal.username(), accountNumber, fromDate, throughDate, selectedStatus, snapshot);
                Files.write(target.toPath(), pdf);
                return target.toPath();
            }, path -> showMessage("PDF statement saved to " + path), null, saveStatement);
        });
        saveCsv.setOnAction(event -> {
            String accountText = account.getText();
            LocalDate fromDate = from.getValue();
            LocalDate throughDate = through.getValue();
            TransactionStatus selectedStatus = status.getValue();
            var target = chooseCsvFile("bank-statement.csv");
            if (target == null) return;
            runAsync(() -> {
                Long accountNumber = accountText.isBlank() ? null : number(accountText);
                List<TransactionRecord> rows = allStatementRows(accountNumber, fromDate, throughDate, selectedStatus);
                Files.write(target.toPath(), csvs.transactions(rows));
                return target.toPath();
            }, path -> showMessage("CSV statement saved to " + path), null, saveCsv);
        });
        saveExcel.setOnAction(event -> {
            String accountText = account.getText();
            LocalDate fromDate = from.getValue();
            LocalDate throughDate = through.getValue();
            TransactionStatus selectedStatus = status.getValue();
            var target = chooseExcelFile("bank-statement.xlsx");
            if (target == null) return;
            runAsync(() -> {
                Long accountNumber = accountText.isBlank() ? null : number(accountText);
                List<TransactionRecord> rows = allStatementRows(accountNumber, fromDate, throughDate, selectedStatus);
                Files.write(target.toPath(), excels.transactions(rows));
                return target.toPath();
            }, path -> showMessage("Excel statement saved to " + path), null, saveExcel);
        });
        saveReceipt.setDisable(true);
        transactionsTable.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> saveReceipt.setDisable(selected == null));
        saveReceipt.setOnAction(event -> {
            TransactionRecord selected = transactionsTable.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            var target = choosePdfFile("transaction-receipt-" + selected.id() + ".pdf");
            if (target == null) return;
            runAsync(() -> {
                TransactionRecord authorized = context.banking().findTransaction(selected.id(), principal);
                Files.write(target.toPath(), pdfs.receipt(authorized));
                return target.toPath();
            }, path -> showMessage("PDF receipt saved to " + path), null, saveReceipt);
        });
        HBox filters = new HBox(10, account, from, through, status, filter);
        filters.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(account, Priority.ALWAYS);
        HBox lookup = new HBox(10, transactionId, search);
        lookup.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(transactionId, Priority.ALWAYS);
        HBox pagination = new HBox(10, previousPage, pageSummary, nextPage);
        pagination.setAlignment(Pos.CENTER_RIGHT);
        content.getChildren().addAll(styledLabel("Transaction history", "section-title"), filters, lookup,
                new HBox(10, saveStatement, saveCsv, saveExcel, saveReceipt), transactionsTable, pagination);
        VBox.setVgrow(transactionsTable, Priority.ALWAYS);
        return content;
    }

    private VBox adminTab() {
        VBox content = new VBox(18);
        content.setPadding(new Insets(20));
        content.getChildren().add(styledLabel("Administrator tools", "section-title"));
        TextField account = new TextField(); account.setPromptText("Account number");
        ComboBox<AccountStatus> status = new ComboBox<>(FXCollections.observableArrayList(AccountStatus.values()));
        status.getSelectionModel().select(AccountStatus.FROZEN);
        Button update = primaryButton("Update account status");
        update.setOnAction(event -> runAsync(() -> context.banking().changeStatus(number(account.getText()), status.getValue(), principal),
                record -> { showMessage("Status changed and audit history recorded."); refreshAccounts(); }, null));
        HBox statusForm = new HBox(10, account, status, update); statusForm.setAlignment(Pos.CENTER_LEFT);
        TextField reversalId = new TextField(); reversalId.setPromptText("Successful transaction ID");
        Button reverse = secondaryButton("Reverse transaction");
        Label reversalMessage = styledLabel("A successful deposit, withdrawal, or transfer can be reversed once.", "muted");
        reverse.setOnAction(event -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Create an auditable reversal for " + reversalId.getText().trim() + "?", ButtonType.OK, ButtonType.CANCEL);
            confirm.setHeaderText("Confirm transaction reversal");
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
            runAsync(() -> context.banking().reverseTransaction(reversalId.getText(), principal),
                    record -> { reversalMessage.setText("Reversal recorded: " + record.id()); refreshAccounts(); },
                    reversalMessage, reverse);
        });
        HBox reversalForm = new HBox(10, reversalId, reverse, reversalMessage);
        reversalForm.setAlignment(Pos.CENTER_LEFT);
        DatePicker reportDate = new DatePicker(LocalDate.now());
        Button report = secondaryButton("Generate daily report");
        Label reportSummary = new Label("Choose a date to see success and failure totals.");
        TextField reportMonth = new TextField(); reportMonth.setPromptText("Month (YYYY-MM)");
        Button monthlyReport = secondaryButton("Generate monthly report");
        Label monthlySummary = styledLabel("Monthly totals are not loaded yet.", "muted");
        Button failed = secondaryButton("Show failed transactions");
        TableView<TransactionRecord> failedTable = transactionTable();
        TextField resetTarget = new TextField(); resetTarget.setPromptText("Customer username");
        Label resetCode = styledLabel("Reset code appears once here and expires after 15 minutes; send it through a verified private channel.", "muted");
        resetCode.setWrapText(true);
        Button issueReset = secondaryButton("Issue password reset code");
        issueReset.setOnAction(event -> {
            String username = resetTarget.getText().trim();
            runAsync(() -> context.auth().issuePasswordReset(username, principal),
                    code -> resetCode.setText("One-time reset code for " + username + ": " + code), resetCode, issueReset);
        });
        Button reconcile = secondaryButton("Reconcile ledger");
        Label reconciliationSummary = styledLabel("Ledger balances have not been checked yet.", "muted");
        TableView<ReconciliationReport.BalanceVariance> varianceTable = new TableView<>();
        addColumn(varianceTable, "Account", "account", row -> Long.toString(row.accountNumber()));
        addColumn(varianceTable, "Current balance", "balance", row -> row.accountBalance().toPlainString());
        addColumn(varianceTable, "Ledger balance", "ledger", row -> row.ledgerBalance().toPlainString());
        addColumn(varianceTable, "Variance", "variance", row -> row.variance().toPlainString());
        reconcile.setOnAction(event -> runAsync(() -> context.banking().reconcile(principal), reconciliation -> {
            reconciliationSummary.setText(reconciliation.isBalanced()
                    ? "Balanced · debits " + reconciliation.totalDebits().toPlainString() + " · credits " + reconciliation.totalCredits().toPlainString()
                    : "Variance found · debits " + reconciliation.totalDebits().toPlainString() + " · credits " + reconciliation.totalCredits().toPlainString());
            varianceTable.setItems(FXCollections.observableArrayList(reconciliation.variances()));
        }, reconciliationSummary, reconcile));
        report.setOnAction(event -> {
            LocalDate selectedDate = reportDate.getValue();
            runAsync(() -> context.banking().transactionCounts(selectedDate, principal),
                    counts -> reportSummary.setText(formatCounts(selectedDate, counts)), null);
        });
        monthlyReport.setOnAction(event -> {
            final YearMonth selectedMonth;
            try { selectedMonth = YearMonth.parse(reportMonth.getText().trim()); }
            catch (RuntimeException e) { showMessage("Enter a month in YYYY-MM format."); return; }
            LocalDate from = selectedMonth.atDay(1);
            LocalDate through = selectedMonth.atEndOfMonth();
            runAsync(() -> context.banking().transactionCounts(from, through, principal),
                    counts -> monthlySummary.setText(selectedMonth + " · " + formatCounts(from, counts)), monthlySummary, monthlyReport);
        });
        failed.setOnAction(event -> {
            LocalDate selectedDate = reportDate.getValue();
            runAsync(() -> context.banking().statement(null, selectedDate, selectedDate, TransactionStatus.FAILED, principal),
                    rows -> failedTable.setItems(FXCollections.observableArrayList(rows)), null);
        });
        content.getChildren().addAll(statusForm, reversalForm, new Separator(), new HBox(10, reportDate, report, reportSummary),
                new HBox(10, reportMonth, monthlyReport, monthlySummary),
                new HBox(10, failed), failedTable, new Separator(),
                styledLabel("Password recovery", "section-title"), new HBox(10, resetTarget, issueReset), resetCode, new Separator(),
                styledLabel("Ledger reconciliation", "section-title"), reconcile, reconciliationSummary, varianceTable);
        VBox.setVgrow(failedTable, Priority.ALWAYS);
        VBox.setVgrow(varianceTable, Priority.ALWAYS);
        return content;
    }

    private TableView<BankAccount> accountTable() {
        TableView<BankAccount> table = new TableView<>();
        addColumn(table, "Account", "accountNumber", row -> Long.toString(row.accountNumber()));
        if (principal.role() == Role.ADMIN) addColumn(table, "Owner", "owner", BankAccount::ownerUsername);
        addColumn(table, "Type", "type", row -> row.type().toString());
        addColumn(table, "Status", "status", row -> row.status().toString());
        addColumn(table, "Balance", "balance", row -> hideBalances ? "******" : row.balance().toPlainString());
        addColumn(table, "Minimum", "minimum", row -> row.minimumBalance().toPlainString());
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        return table;
    }

    private TableView<TransactionRecord> transactionTable() {
        TableView<TransactionRecord> table = new TableView<>();
        addColumn(table, "Transaction ID", "id", TransactionRecord::id);
        addColumn(table, "Type", "type", row -> row.type().toString());
        addColumn(table, "Status", "status", row -> row.status().toString());
        addColumn(table, "From", "source", row -> row.sourceAccount() == null ? "—" : row.sourceAccount().toString());
        addColumn(table, "To", "destination", row -> row.destinationAccount() == null ? "—" : row.destinationAccount().toString());
        addColumn(table, "Amount", "amount", row -> row.amount().toPlainString());
        addColumn(table, "Time", "createdAt", row -> row.createdAt().toString());
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        return table;
    }

    private <T> void addColumn(TableView<T> table, String title, String id, java.util.function.Function<T, String> value) {
        TableColumn<T, String> column = new TableColumn<>(title);
        column.setId(id);
        column.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        if (id.equals("balance") || id.equals("type") || id.equals("review")) {
            column.setCellFactory(ignored -> new TableCell<T, String>() {
                @Override protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : item);
                    getStyleClass().removeAll(List.of("balance-cell", "credit-cell", "debit-cell", "pending-status-cell"));
                    if (empty || item == null) return;
                    if (id.equals("balance")) getStyleClass().add("balance-cell");
                    if (id.equals("type") && item.equals("DEPOSIT")) getStyleClass().add("credit-cell");
                    if (id.equals("type") && item.equals("WITHDRAW")) getStyleClass().add("debit-cell");
                    if (id.equals("review") && item.equals("NEW")) getStyleClass().add("pending-status-cell");
                }
            });
        }
        table.getColumns().add(column);
    }

    private void refreshAccounts() {
        runAsync(() -> context.banking().accounts(principal), rows -> accountsTable.setItems(FXCollections.observableArrayList(rows)), null);
    }

    private void refreshStatement(Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        runAsync(() -> context.banking().statement(account, from, through, status, principal), this::showTransactions, null);
    }

    private void showTransactions(List<TransactionRecord> rows) {
        if (transactionsTable != null) transactionsTable.setItems(FXCollections.observableArrayList(rows));
    }

    private java.io.File choosePdfFile(String filename) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save PDF document");
        chooser.setInitialFileName(filename);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PDF documents", "*.pdf"));
        return chooser.showSaveDialog(stage);
    }

    private java.io.File chooseCsvFile(String filename) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export transaction statement");
        chooser.setInitialFileName(filename);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files", "*.csv"));
        return chooser.showSaveDialog(stage);
    }

    private java.io.File chooseExcelFile(String filename) {
        if (excelFileChooserForTesting != null) return excelFileChooserForTesting.apply(filename);
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export Excel workbook");
        chooser.setInitialFileName(filename);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Excel workbooks", "*.xlsx"));
        return chooser.showSaveDialog(stage);
    }

    private List<TransactionRecord> allStatementRows(Long account, LocalDate from, LocalDate through, TransactionStatus status) {
        List<TransactionRecord> rows = new java.util.ArrayList<>();
        int page = 0;
        while (true) {
            TransactionPage result = context.banking().statementPage(account, from, through, status, page, 100, principal);
            rows.addAll(result.transactions());
            if (page + 1 >= result.totalPages()) return List.copyOf(rows);
            page++;
        }
    }

    private void passwordDialog() {
        Dialog<Map<String, String>> dialog = new Dialog<>();
        dialog.setTitle("Change password");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        PasswordField current = new PasswordField(); current.setPromptText("Current password");
        PasswordField next = new PasswordField(); next.setPromptText("New password (12+ characters)");
        VBox fields = new VBox(12, current, next); fields.setPadding(new Insets(18));
        dialog.getDialogPane().setContent(fields);
        dialog.setResultConverter(button -> button == ButtonType.OK ? Map.of("current", current.getText(), "next", next.getText()) : null);
        dialog.showAndWait().ifPresent(values -> runAsync(() -> {
            context.auth().changePassword(principal, values.get("current").toCharArray(), values.get("next").toCharArray());
            return "Password changed.";
        }, this::showMessage, null));
    }

    private <T> void runAsync(CheckedSupplier<T> task, Consumer<T> success, Label errorTarget) {
        runAsync(task, success, errorTarget, null);
    }

    private <T> void runAsync(CheckedSupplier<T> task, Consumer<T> success, Label errorTarget, Button submittingButton) {
        if (submittingButton != null) submittingButton.setDisable(true);
        workers.submit(() -> {
            try {
                T result = task.get();
                Platform.runLater(() -> { if (success != null) success.accept(result); });
            } catch (RuntimeException e) {
                String error = message(e);
                Platform.runLater(() -> {
                    if (errorTarget != null) errorTarget.setText(error);
                    else showMessage(error);
                });
            } catch (Exception e) {
                Platform.runLater(() -> showMessage("The request could not be completed."));
            } finally {
                if (submittingButton != null) Platform.runLater(() -> submittingButton.setDisable(false));
            }
        });
    }

    private void showMessage(String message) {
        if (dashboardMessage != null) dashboardMessage.setText(message);
    }

    private void showFatal(String message) {
        Label error = new Label(message);
        error.setWrapText(true);
        VBox box = new VBox(12, styledLabel("AVENOR BANK", "title"), error);
        box.setPadding(new Insets(28));
        stage.setScene(scene(box));
        stage.show();
    }

    private Scene scene(Region root) {
        if (darkTheme && !root.getStyleClass().contains("dark-theme")) root.getStyleClass().add("dark-theme");
        Scene scene = new Scene(root, 1120, 760);
        scene.getStylesheets().add(getClass().getResource("/desktop/banking.css").toExternalForm());
        return scene;
    }

    private Tab tab(String title, Region content) {
        Tab tab = new Tab(title, content);
        tab.setClosable(false);
        return tab;
    }

    private Label label(String value) { return new Label(value); }
    private Label styledLabel(String value, String styleClass) { Label label = new Label(value); label.getStyleClass().add(styleClass); return label; }
    private Button primaryButton(String value) { Button button = new Button(value); button.getStyleClass().add("primary-button"); return button; }
    private Button secondaryButton(String value) { Button button = new Button(value); button.getStyleClass().add("secondary-button"); return button; }
    private BigDecimal money(String value) {
        try { return new BigDecimal(value.trim()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Enter a valid amount."); }
    }
    private long number(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Enter a valid account number."); }
    }
    private String message(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && !(current instanceof BankException)) current = current.getCause();
        return current.getMessage() == null ? "The request could not be completed." : current.getMessage();
    }
    private String formatCounts(LocalDate date, Map<TransactionStatus, Long> counts) {
        return date + "  ·  Successful: " + counts.get(TransactionStatus.SUCCESS) + "  ·  Failed: " + counts.get(TransactionStatus.FAILED);
    }

    @FunctionalInterface private interface CheckedSupplier<T> { T get() throws Exception; }

    private VBox servicesAndPinTab() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20));
        Label status = styledLabel("Manage your Transaction PIN, Beneficiaries, Fixed Deposits, and Notifications.", "muted");
        PasswordField pinField = new PasswordField();
        pinField.setPromptText("New 4-6 digit Transaction PIN");
        PasswordField confirmPinField = new PasswordField();
        confirmPinField.setPromptText("Confirm PIN");
        Button setPinBtn = primaryButton("Set Transaction PIN");
        setPinBtn.setOnAction(e -> {
            char[] p1 = pinField.getText().toCharArray();
            char[] p2 = confirmPinField.getText().toCharArray();
            runAsync(() -> {
                context.pins().setPin(principal, p1, p2);
                return "Transaction PIN configured.";
            }, msg -> { pinField.clear(); confirmPinField.clear(); status.setText(msg); }, status, setPinBtn);
        });

        TextField benAcct = new TextField();
        benAcct.setPromptText("Beneficiary Account No");
        TextField benNick = new TextField();
        benNick.setPromptText("Nickname");
        Button addBenBtn = secondaryButton("Add Beneficiary");
        addBenBtn.setOnAction(e -> runAsync(() -> {
            var b = context.beneficiaries().add(Long.parseLong(benAcct.getText().trim()), benNick.getText(), principal);
            return "Saved beneficiary: " + b.nickname() + " (" + b.recipientName() + ")";
        }, msg -> { benAcct.clear(); benNick.clear(); status.setText(msg); }, status, addBenBtn));

        TextField fdAcct = new TextField(); fdAcct.setPromptText("Account No");
        TextField fdAmt = new TextField(); fdAmt.setPromptText("FD Principal (min 1000)");
        PasswordField fdPin = new PasswordField(); fdPin.setPromptText("PIN");
        Button bookFdBtn = secondaryButton("Book 12m FD");
        bookFdBtn.setOnAction(e -> runAsync(() -> {
            var fd = context.deposits().openFd(Long.parseLong(fdAcct.getText().trim()),
                    new BigDecimal(fdAmt.getText().trim()), 12, fdPin.getText().toCharArray(), principal, null);
            return "FD booked: " + fd.id().substring(0, 8) + " (Maturity " + fd.maturityAmount() + ")";
        }, msg -> { fdAmt.clear(); fdPin.clear(); status.setText(msg); refreshAccounts(); }, status, bookFdBtn));

        Button closeAcctBtn = secondaryButton("Close Selected Zero-Balance Account");
        closeAcctBtn.setOnAction(e -> {
            BankAccount sel = accountsTable == null ? null : accountsTable.getSelectionModel().getSelectedItem();
            if (sel == null) { status.setText("Select an account on the Accounts tab first."); return; }
            runAsync(() -> {
                context.banking().closeAccount(sel.accountNumber(), principal);
                return "Account " + sel.accountNumber() + " closed.";
            }, msg -> { status.setText(msg); refreshAccounts(); }, status, closeAcctBtn);
        });

        content.getChildren().addAll(
                styledLabel("Transaction PIN Security", "section-title"),
                new HBox(10, pinField, confirmPinField, setPinBtn),
                styledLabel("Quick Beneficiary", "section-title"),
                new HBox(10, benAcct, benNick, addBenBtn),
                styledLabel("Quick Fixed Deposit (12m)", "section-title"),
                new HBox(10, fdAcct, fdAmt, fdPin, bookFdBtn),
                closeAcctBtn,
                status
        );
        return content;
    }
}
