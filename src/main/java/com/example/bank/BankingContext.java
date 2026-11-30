package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.model.Role;
import com.example.bank.service.*;

/** Shared application services used by the console, web, and desktop interfaces. */
public final class BankingContext {
    private final Database database;
    private final AuthService auth;
    private final BankingService banking;
    private final NotificationService notifications;
    private final PinService pins;
    private final BeneficiaryService beneficiaries;
    private final PaymentScheduleService paymentSchedules;
    private final DepositSchemeService deposits;
    private final CreditCardService creditCards;
    private final LoanService loans;
    private final InsuranceService insurance;
    private final BillPayService billPay;
    private final DebitForexService debitForex;
    private final UpiService upi;
    private final MutualFundService mutualFunds;
    private final TaxReportService taxReports;
    private final com.example.bank.dao.CustomerKycDao kyc;

    public BankingContext(Database database, AuthService auth, BankingService banking) {
        this.database = java.util.Objects.requireNonNull(database);
        this.auth = java.util.Objects.requireNonNull(auth);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.kyc = new com.example.bank.dao.CustomerKycDao();
        this.notifications = new NotificationService(database);
        this.pins = new PinService(database, notifications);
        this.beneficiaries = new BeneficiaryService(database);
        this.paymentSchedules = new PaymentScheduleService(database, banking, pins, notifications);
        this.deposits = new DepositSchemeService(database, banking, pins, notifications);
        this.creditCards = new CreditCardService(database, banking, pins, notifications);
        this.loans = new LoanService(database, banking, pins, notifications);
        this.insurance = new InsuranceService(database, banking, pins, notifications);
        this.billPay = new BillPayService(database, banking, pins, notifications);
        this.debitForex = new DebitForexService(database, banking, pins, notifications);
        this.upi = new UpiService(database, banking, pins, notifications);
        this.mutualFunds = new MutualFundService(database, banking, pins, notifications);
        this.taxReports = new TaxReportService(database, banking, deposits, loans);
    }

    public Database database() { return database; }
    public AuthService auth() { return auth; }
    public BankingService banking() { return banking; }
    public NotificationService notifications() { return notifications; }
    public PinService pins() { return pins; }
    public BeneficiaryService beneficiaries() { return beneficiaries; }
    public PaymentScheduleService paymentSchedules() { return paymentSchedules; }
    public DepositSchemeService deposits() { return deposits; }
    public CreditCardService creditCards() { return creditCards; }
    public LoanService loans() { return loans; }
    public InsuranceService insurance() { return insurance; }
    public BillPayService billPay() { return billPay; }
    public DebitForexService debitForex() { return debitForex; }
    public UpiService upi() { return upi; }
    public MutualFundService mutualFunds() { return mutualFunds; }
    public TaxReportService taxReports() { return taxReports; }
    public com.example.bank.dao.CustomerKycDao kyc() { return kyc; }

    public void startBackgroundJobs() { paymentSchedules.start(); }
    public void stopBackgroundJobs() { paymentSchedules.close(); }

    public static BankingContext open() {
        Database database = Database.configured();
        database.initialize();
        AuthService auth = new AuthService(database);

        String adminPassword = System.getenv("BANK_ADMIN_PASSWORD");
        String requireAdminPassword = System.getenv("BANK_REQUIRE_ADMIN_PASSWORD");
        if (requireAdminPassword != null && !requireAdminPassword.equalsIgnoreCase("true") && !requireAdminPassword.equalsIgnoreCase("false"))
            throw new IllegalArgumentException("BANK_REQUIRE_ADMIN_PASSWORD must be true or false.");
        if ("true".equalsIgnoreCase(requireAdminPassword) && (adminPassword == null || adminPassword.isBlank()))
            throw new IllegalStateException("BANK_ADMIN_PASSWORD must be set when BANK_REQUIRE_ADMIN_PASSWORD=true.");
        if (adminPassword == null) {
            adminPassword = "Admin!2026!x";
            auth.seedIfMissing("admin", adminPassword.toCharArray(), Role.ADMIN);
            if (auth.passwordMatches("admin", adminPassword.toCharArray()))
                System.err.println("WARNING: The published demo admin password is active; change it before exposing this application.");
        } else {
            auth.seedOrUpdate("admin", adminPassword.toCharArray(), Role.ADMIN);
        }

        String demoPassword = System.getenv("BANK_DEMO_PASSWORD");
        if (demoPassword == null) auth.seedIfMissing("demo", "Customer!2026".toCharArray(), Role.CUSTOMER);
        else auth.seedOrUpdate("demo", demoPassword.toCharArray(), Role.CUSTOMER);

        return new BankingContext(database, auth, new BankingService(database));
    }
}
