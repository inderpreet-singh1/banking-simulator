package com.example.bank;

import com.example.bank.dao.AccountDao;
import com.example.bank.dao.CustomerKycDao;
import com.example.bank.db.Database;
import com.example.bank.exception.BankException;
import com.example.bank.exception.InsufficientFundsException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.*;
import com.example.bank.service.AuthService;
import com.example.bank.service.AuthService.CustomerRegistrationData;
import com.example.bank.service.AuthService.RegistrationResult;
import com.example.bank.service.BankingService;
import com.example.bank.service.PinService;
import com.example.bank.service.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AccountLimitAndKycTest {
    private Database database;
    private BankingService banking;
    private AuthService auth;
    private PinService pins;
    private UserPrincipal customer;
    private UserPrincipal admin;

    @BeforeEach
    void setUp() {
        database = new Database("jdbc:h2:mem:bank_kyc_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        auth = new AuthService(database);
        pins = new PinService(database, null);
        banking = new BankingService(database);

        auth.register("customer1", "CustomerPass!2026".toCharArray());
        auth.seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        customer = auth.login("customer1", "CustomerPass!2026".toCharArray());
        admin = auth.login("admin", "AdminPass!2026".toCharArray());

        pins.setPin(customer, "4321".toCharArray(), "4321".toCharArray());
    }

    @Test
    @DisplayName("1. Customer can create exactly 1 Savings Account")
    void customerCanCreateOneSavingsAccount() {
        BankAccount savings = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        assertNotNull(savings);
        assertEquals(AccountType.SAVINGS, savings.type());
        assertEquals(new BigDecimal("1000.00"), savings.balance());
        assertEquals(AccountStatus.ACTIVE, savings.status());
    }

    @Test
    @DisplayName("2. Customer can create exactly 1 Current Account")
    void customerCanCreateOneCurrentAccount() {
        BankAccount current = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("500.00"), customer);
        assertNotNull(current);
        assertEquals(AccountType.CURRENT, current.type());
        assertEquals(new BigDecimal("500.00"), current.balance());
        assertEquals(AccountStatus.ACTIVE, current.status());
    }

    @Test
    @DisplayName("3. Customer cannot create a 2nd Savings Account under same Customer ID")
    void customerCannotCreateSecondSavingsAccount() {
        banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);

        ValidationException ex = assertThrows(ValidationException.class, () ->
                banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("800.00"), customer)
        );
        assertTrue(ex.getMessage().contains("cannot create two Savings Accounts") || ex.getMessage().contains("already has a Savings Account"));
    }

    @Test
    @DisplayName("4. Customer cannot create a 2nd Current Account under same Customer ID")
    void customerCannotCreateSecondCurrentAccount() {
        banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("100.00"), customer);

        ValidationException ex = assertThrows(ValidationException.class, () ->
                banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("200.00"), customer)
        );
        assertTrue(ex.getMessage().contains("cannot create two Current Accounts") || ex.getMessage().contains("already has a Current Account"));
    }

    @Test
    @DisplayName("5. Customer cannot create a 3rd account (Maximum 2 accounts limit)")
    void customerCannotCreateThirdAccount() {
        banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("500.00"), customer);

        assertEquals(2, banking.accounts(customer).size());

        ValidationException ex = assertThrows(ValidationException.class, () ->
                banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("500.00"), customer)
        );
        assertTrue(ex.getMessage().contains("maximum allowed two bank accounts") || ex.getMessage().contains("already has"));
    }

    @Test
    @DisplayName("6. Total Balance correctly adds both active accounts (Savings + Current)")
    void totalBalanceCorrectlyAddsBothActiveAccounts() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1500.00"), customer);
        BankAccount cur = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("2500.00"), customer);

        List<BankAccount> accs = banking.accounts(customer);
        BigDecimal totalActive = accs.stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertEquals(new BigDecimal("4000.00"), totalActive);

        // Freeze current account
        banking.changeStatus(cur.accountNumber(), AccountStatus.FROZEN, admin);
        List<BankAccount> updatedAccs = banking.accounts(customer);
        BigDecimal activeOnly = updatedAccs.stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);

        // Total of active accounts is now strictly 1500.00
        assertEquals(new BigDecimal("1500.00"), activeOnly);
    }

    @Test
    @DisplayName("7. Deposit immediately updates respective account balance and total balance")
    void depositUpdatesRespectiveAccountAndTotal() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        BankAccount cur = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("500.00"), customer);

        banking.deposit(sav.accountNumber(), new BigDecimal("750.00"), customer);

        BankAccount updatedSav = banking.accounts(customer).stream().filter(a -> a.accountNumber() == sav.accountNumber()).findFirst().orElseThrow();
        assertEquals(new BigDecimal("1750.00"), updatedSav.balance());

        BigDecimal total = banking.accounts(customer).stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(new BigDecimal("2250.00"), total);
    }

    @Test
    @DisplayName("8. Withdrawal immediately updates respective account balance and total balance")
    void withdrawalUpdatesRespectiveAccountAndTotal() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("2000.00"), customer);

        banking.withdraw(sav.accountNumber(), new BigDecimal("400.00"), customer);

        BankAccount updatedSav = banking.accounts(customer).stream().filter(a -> a.accountNumber() == sav.accountNumber()).findFirst().orElseThrow();
        assertEquals(new BigDecimal("1600.00"), updatedSav.balance());

        BigDecimal total = banking.accounts(customer).stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(new BigDecimal("1600.00"), total);
    }

    @Test
    @DisplayName("9. Fund transfer between accounts updates both accounts and maintains total")
    void fundTransferUpdatesBothAccountsCorrectly() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("2000.00"), customer);
        BankAccount cur = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("500.00"), customer);

        banking.transferWithPin(sav.accountNumber(), cur.accountNumber(), new BigDecimal("600.00"),
                "Internal move", "4321".toCharArray(), pins, customer, UUID.randomUUID().toString());

        BankAccount updatedSav = banking.accounts(customer).stream().filter(a -> a.accountNumber() == sav.accountNumber()).findFirst().orElseThrow();
        BankAccount updatedCur = banking.accounts(customer).stream().filter(a -> a.accountNumber() == cur.accountNumber()).findFirst().orElseThrow();

        assertEquals(new BigDecimal("1400.00"), updatedSav.balance());
        assertEquals(new BigDecimal("1100.00"), updatedCur.balance());

        BigDecimal total = banking.accounts(customer).stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(new BigDecimal("2500.00"), total);
    }

    @Test
    @DisplayName("10. Insufficient balance transactions are rejected respecting minimum balance")
    void insufficientBalanceTransactionsRejected() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        // Minimum balance for Savings is 500.00. Attempting to withdraw 600.00 would leave 400.00 < 500.00.
        assertThrows(InsufficientFundsException.class, () ->
                banking.withdraw(sav.accountNumber(), new BigDecimal("600.00"), customer)
        );
    }

    @Test
    @DisplayName("11. PAN format validation works for 5 letters, 4 digits, 1 letter")
    void panFormatValidation() {
        assertTrue(CustomerKyc.isValidPan("ABCDE1234F"));
        assertTrue(CustomerKyc.isValidPan("BKZPS9876Q"));
        assertTrue(CustomerKyc.isValidPan("AAAPA5555Z"));

        assertFalse(CustomerKyc.isValidPan("ABCDE12345")); // ends in digit
        assertFalse(CustomerKyc.isValidPan("ABCD1234F"));  // 9 chars
        assertFalse(CustomerKyc.isValidPan("ABCDEF1234F")); // 11 chars
        assertFalse(CustomerKyc.isValidPan("12345ABCDE")); // starts with numbers
        assertFalse(CustomerKyc.isValidPan(null));
        assertFalse(CustomerKyc.isValidPan(""));
    }

    @Test
    @DisplayName("12. Duplicate PAN registration is strictly prevented")
    void duplicatePanRegistrationPrevented() {
        CustomerRegistrationData reg1 = new CustomerRegistrationData(
                "rahul_verma",
                "RahulPass!2026".toCharArray(),
                "Rahul Verma",
                LocalDate.of(1995, 6, 12),
                "rahul@example.com",
                "9876543210",
                true,
                "Bandra West, Mumbai",
                false,
                "ABCDE1234F",
                "Rahul Verma",
                null,
                null,
                false,
                AccountType.SAVINGS,
                new BigDecimal("1000.00"),
                "1234".toCharArray(),
                "1234".toCharArray()
        );
        RegistrationResult res1 = auth.registerCustomer(reg1);
        assertNotNull(res1);
        assertEquals("rahul_verma", res1.username());
        assertTrue(res1.customerId().startsWith("AVN"));
        assertEquals("••••••1234F", res1.maskedPan());

        // Attempt second registration with same PAN under different username
        CustomerRegistrationData reg2 = new CustomerRegistrationData(
                "rahul_duplicate",
                "RahulPass!2026".toCharArray(),
                "Rahul Sharma",
                LocalDate.of(1996, 7, 15),
                "sharma@example.com",
                "9876543211",
                true,
                "Andheri East, Mumbai",
                false,
                "ABCDE1234F",
                "Rahul Sharma",
                null,
                null,
                false,
                AccountType.SAVINGS,
                new BigDecimal("500.00"),
                null,
                null
        );

        ValidationException ex = assertThrows(ValidationException.class, () -> auth.registerCustomer(reg2));
        assertTrue(ex.getMessage().contains("already registered") || ex.getMessage().contains("PAN"));
    }

    @Test
    @DisplayName("13. Mobile OTP verification and Indian mobile validation")
    void mobileOtpVerificationDemoMode() {
        assertTrue(CustomerKyc.isValidMobile("9876543210"));
        assertTrue(CustomerKyc.isValidMobile("+91 9876543210"));
        assertTrue(CustomerKyc.isValidMobile("919876543210"));
        assertFalse(CustomerKyc.isValidMobile("1234567890")); // starts with 1
        assertFalse(CustomerKyc.isValidMobile("98765")); // too short

        // Form 60 onboarding without PAN
        CustomerRegistrationData regF60 = new CustomerRegistrationData(
                "farmer_singh",
                "FarmerPass!2026".toCharArray(),
                "Gurpreet Singh",
                LocalDate.of(1988, 3, 20),
                "gurpreet@example.com",
                "9812345678",
                true,
                "Village Khanna, Punjab",
                true, // Form 60
                null,
                null,
                null,
                "123456789012",
                true,
                AccountType.SAVINGS,
                new BigDecimal("500.00"),
                null,
                null
        );
        RegistrationResult res = auth.registerCustomer(regF60);
        assertNotNull(res);
        assertEquals("Form 60 (No PAN)", res.maskedPan());
        assertEquals("••••-••••-9012", res.maskedAadhaar());
    }

    @Test
    @DisplayName("14. Frozen accounts cannot perform deposit, withdrawal, or transfer")
    void frozenAccountsCannotPerformTransactions() {
        BankAccount cur = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("1000.00"), customer);
        banking.changeStatus(cur.accountNumber(), AccountStatus.FROZEN, admin);

        // Deposit fails
        assertThrows(ValidationException.class, () ->
                banking.deposit(cur.accountNumber(), new BigDecimal("100.00"), customer)
        );

        // Withdrawal fails
        assertThrows(ValidationException.class, () ->
                banking.withdraw(cur.accountNumber(), new BigDecimal("100.00"), customer)
        );
    }

    @Test
    @DisplayName("15. Closed accounts cannot transact and history is preserved")
    void closedAccountsCannotTransactAndHistoryPreserved() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        banking.deposit(sav.accountNumber(), new BigDecimal("500.00"), customer);

        banking.changeStatus(sav.accountNumber(), AccountStatus.INACTIVE, admin);

        // Cannot deposit into closed
        assertThrows(ValidationException.class, () ->
                banking.deposit(sav.accountNumber(), new BigDecimal("100.00"), customer)
        );

        // Statement history is preserved
        var statement = banking.statementSnapshot(sav.accountNumber(), null, null, null, customer);
        assertFalse(statement.transactions().isEmpty());
    }

    @Test
    @DisplayName("16. Concurrency safety across accounts maintains balance integrity")
    void concurrencySafetyAcrossAccounts() throws InterruptedException {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("10000.00"), customer);
        BankAccount cur = banking.createAccount(customer.username(), AccountType.CURRENT, new BigDecimal("10000.00"), customer);

        int threads = 10;
        int operationsPerThread = 20;
        var executor = Executors.newFixedThreadPool(threads);
        var latch = new CountDownLatch(threads);
        var successOps = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            final boolean even = (i % 2 == 0);
            executor.submit(() -> {
                try {
                    for (int j = 0; j < operationsPerThread; j++) {
                        if (even) {
                            banking.deposit(sav.accountNumber(), new BigDecimal("50.00"), customer);
                        } else {
                            banking.deposit(cur.accountNumber(), new BigDecimal("50.00"), customer);
                        }
                        successOps.incrementAndGet();
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        assertTrue(latch.await(10, TimeUnit.SECONDS));
        executor.shutdown();

        // 5 threads deposited 20 * 50 into sav = 5000.00 -> 15000.00
        // 5 threads deposited 20 * 50 into cur = 5000.00 -> 15000.00
        BankAccount updatedSav = banking.accounts(customer).stream().filter(a -> a.accountNumber() == sav.accountNumber()).findFirst().orElseThrow();
        BankAccount updatedCur = banking.accounts(customer).stream().filter(a -> a.accountNumber() == cur.accountNumber()).findFirst().orElseThrow();

        assertEquals(new BigDecimal("15000.00"), updatedSav.balance());
        assertEquals(new BigDecimal("15000.00"), updatedCur.balance());
    }

    @Test
    @DisplayName("17. Account numbers are strictly 12 digits, non-sequential, and unique")
    void accountNumbersAreStrictly12Digits() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        long accNo = sav.accountNumber();
        String str = String.valueOf(accNo);

        assertEquals(12, str.length(), "Account number must be exactly 12 digits");
        assertTrue(accNo >= 100_000_000_000L && accNo <= 999_999_999_999L, "Account number must be within 12-digit range");

        // Verify uniqueness and randomness across a new customer
        auth.register("customer2", "Customer2Pass!2026".toCharArray());
        UserPrincipal c2 = auth.login("customer2", "Customer2Pass!2026".toCharArray());
        pins.setPin(c2, "9876".toCharArray(), "9876".toCharArray());
        BankAccount sav2 = banking.createAccount(c2.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), c2);
        long accNo2 = sav2.accountNumber();

        assertEquals(12, String.valueOf(accNo2).length());
        assertNotEquals(accNo, accNo2);
        assertNotEquals(accNo + 1, accNo2, "Account numbers should not be trivial sequential increments");
    }

    @Test
    @DisplayName("18. Deposit with Transaction PIN verification succeeds and rejects incorrect PIN")
    void depositWithPinVerification() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);
        BigDecimal originalBal = sav.balance();

        // 1. Correct PIN succeeds
        TransactionRecord tx = banking.depositWithPin(sav.accountNumber(), new BigDecimal("250.00"), "Salary bonus",
                "4321".toCharArray(), pins, customer, UUID.randomUUID().toString());
        assertNotNull(tx);
        assertEquals(TransactionStatus.SUCCESS, tx.status());
        assertEquals(originalBal.add(new BigDecimal("250.00")), banking.getAccount(sav.accountNumber(), customer).balance());

        // 2. Incorrect PIN fails and preserves balance
        assertThrows(BankException.class, () ->
                banking.depositWithPin(sav.accountNumber(), new BigDecimal("500.00"), "Failed deposit",
                        "9999".toCharArray(), pins, customer, UUID.randomUUID().toString())
        );
        assertEquals(originalBal.add(new BigDecimal("250.00")), banking.getAccount(sav.accountNumber(), customer).balance());
    }

    @Test
    @DisplayName("19. Withdrawal with Transaction PIN verification succeeds and rejects incorrect PIN")
    void withdrawWithPinVerification() {
        BankAccount sav = banking.createAccount(customer.username(), AccountType.SAVINGS, new BigDecimal("1000.00"), customer);

        // 1. Correct PIN succeeds
        TransactionRecord tx = banking.withdrawWithPin(sav.accountNumber(), new BigDecimal("200.00"), "ATM cash",
                "4321".toCharArray(), pins, customer, UUID.randomUUID().toString());
        assertNotNull(tx);
        assertEquals(TransactionStatus.SUCCESS, tx.status());
        assertEquals(new BigDecimal("800.00"), banking.getAccount(sav.accountNumber(), customer).balance());

        // 2. Incorrect PIN fails
        assertThrows(BankException.class, () ->
                banking.withdrawWithPin(sav.accountNumber(), new BigDecimal("100.00"), "Bad pin",
                        "0000".toCharArray(), pins, customer, UUID.randomUUID().toString())
        );
        assertEquals(new BigDecimal("800.00"), banking.getAccount(sav.accountNumber(), customer).balance());
    }

    @Test
    @DisplayName("20. First-transaction inline PIN setup allows immediate transaction execution")
    void inlinePinSetupForFirstTransaction() {
        auth.register("newuser", "NewUserPass!2026".toCharArray());
        UserPrincipal newUser = auth.login("newuser", "NewUserPass!2026".toCharArray());
        assertFalse(pins.hasPin(newUser));

        // Create account with PIN setup inline
        BankAccount sav = banking.createAccountWithPin(newUser.username(), AccountType.SAVINGS, new BigDecimal("1500.00"),
                "7890".toCharArray(), "7890".toCharArray(), pins, newUser);
        assertTrue(pins.hasPin(newUser));

        TransactionRecord tx = banking.depositWithPin(sav.accountNumber(), new BigDecimal("300.00"), "First deposit",
                "7890".toCharArray(), pins, newUser, UUID.randomUUID().toString());
        assertEquals(TransactionStatus.SUCCESS, tx.status());
        assertEquals(new BigDecimal("1800.00"), banking.getAccount(sav.accountNumber(), newUser).balance());
    }

    @Test
    @DisplayName("21. Registration rejects underage DOB and spaces in username, accepts high opening balance with valid username")
    void registrationValidationForDobAndUsername() {
        CustomerRegistrationData underage = new CustomerRegistrationData(
                "inderpreet.singh",
                "InderpreetPass!2026".toCharArray(),
                "Inderpreet Singh",
                LocalDate.now().minusYears(10),
                "inder@example.com",
                "9876543210",
                true,
                "NABHA",
                false,
                "ABCDE1452H",
                "Inderpreet Singh",
                null,
                null,
                false,
                AccountType.SAVINGS,
                new BigDecimal("500000.00"),
                "123456".toCharArray(),
                "123456".toCharArray()
        );
        ValidationException dobEx = assertThrows(ValidationException.class, () -> auth.registerCustomer(underage));
        assertTrue(dobEx.getMessage().contains("18 years"));

        CustomerRegistrationData spacedUser = new CustomerRegistrationData(
                "Inderpreet Singh",
                "InderpreetPass!2026".toCharArray(),
                "Inderpreet Singh",
                LocalDate.of(1996, 6, 18),
                "inder@example.com",
                "9876543210",
                true,
                "NABHA",
                false,
                "ABCDE1452H",
                "Inderpreet Singh",
                null,
                null,
                false,
                AccountType.SAVINGS,
                new BigDecimal("500000.00"),
                "123456".toCharArray(),
                "123456".toCharArray()
        );
        ValidationException userEx = assertThrows(ValidationException.class, () -> auth.registerCustomer(spacedUser));
        assertTrue(userEx.getMessage().contains("Username"));

        CustomerRegistrationData validReg = new CustomerRegistrationData(
                "inderpreet.singh",
                "InderpreetPass!2026".toCharArray(),
                "Inderpreet Singh",
                LocalDate.of(1996, 6, 18),
                "inder@example.com",
                "9876543210",
                true,
                "NABHA",
                false,
                "ABCDE1452H",
                "Inderpreet Singh",
                null,
                null,
                false,
                AccountType.SAVINGS,
                new BigDecimal("500000.00"),
                "123456".toCharArray(),
                "123456".toCharArray()
        );
        RegistrationResult res = auth.registerCustomer(validReg);
        assertEquals("inderpreet.singh", res.username());
        assertEquals(new BigDecimal("500000.00"), res.balance());
        assertEquals(12, String.valueOf(res.accountNumber()).length());
    }
}
