package com.example.bank.web;

import com.example.bank.BankingContext;
import com.example.bank.dao.SecurityAuditDao;
import com.example.bank.model.*;
import com.example.bank.service.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.example.bank.web.WebUi.*;

/** Server-rendered pages for all expanded banking services (FD/RD, My Money, Cards, Loans, Insurance, Safety, Bills, Forex, UPI, MF, Tax). */
public final class ModulePages {
    private ModulePages() { }

    public static String fdRdPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<DepositSchemeService.FixedDeposit> fds = ctx.deposits().listFds(user);
        List<DepositSchemeService.RecurringDeposit> rds = ctx.deposits().listRds(user);
        BigDecimal penalty = ctx.deposits().fdPenaltyRate();
        BigDecimal rdRate = ctx.deposits().rdDefaultRate();

        StringBuilder out = new StringBuilder("<div class=\"alert\" role=\"note\"><strong>Demonstration Rates:</strong> FD rates (6.25%–7.50% p.a., premature penalty ")
                .append(penalty).append("%) and RD rate (").append(rdRate).append("% p.a.) are configurable demonstration rates.</div>");

        out.append("<section class=\"grid two\">")
                .append("<article class=\"panel\"><p class=\"eyebrow\">FIXED DEPOSIT</p><h2>Open Fixed Deposit (FD)</h2>")
                .append("<form method=\"post\" action=\"/fd/open\" class=\"form-grid\" data-once>").append(csrf(csrf)).append(keyField())
                .append("<label>Source Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Principal Amount (Min ₹1000)<input id=\"fd-principal\" name=\"principal\" type=\"number\" min=\"1000\" step=\"0.01\" required></label>")
                .append("<label>Tenure<select id=\"fd-tenure\" name=\"tenure\">")
                .append("<option value=\"6\">6 Months (" + ctx.deposits().fdRateForTenure(6) + "%)</option>")
                .append("<option value=\"12\" selected>12 Months (" + ctx.deposits().fdRateForTenure(12) + "%)</option>")
                .append("<option value=\"24\">24 Months (" + ctx.deposits().fdRateForTenure(24) + "%)</option>")
                .append("<option value=\"36\">36 Months (" + ctx.deposits().fdRateForTenure(36) + "%)</option>")
                .append("<option value=\"60\">60 Months (" + ctx.deposits().fdRateForTenure(60) + "%)</option></select></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Book Fixed Deposit</button></div></form></article>");

        out.append("<article class=\"panel\" id=\"rd\"><p class=\"eyebrow\">RECURRING DEPOSIT</p><h2>Open Recurring Deposit (RD)</h2>")
                .append("<form method=\"post\" action=\"/rd/open\" class=\"form-grid\" data-once>").append(csrf(csrf)).append(keyField())
                .append("<label>Linked Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Monthly Installment (Min ₹500)<input name=\"installment\" type=\"number\" min=\"500\" step=\"0.01\" required></label>")
                .append("<label>Tenure (Months, 6–120)<input name=\"tenure\" type=\"number\" min=\"6\" max=\"120\" value=\"12\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Start Recurring Deposit</button></div></form></article></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">MY DEPOSITS</p><h2>Fixed Deposits</h2>");
        if (fds.isEmpty()) out.append("<p class=\"muted\">No Fixed Deposits booked yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>FD ID</th><th>Account</th><th>Principal</th><th>Rate</th><th>Tenure</th><th>Maturity</th><th>Maturity Date</th><th>Status</th><th>Action</th></tr></thead><tbody>");
            for (var fd : fds) {
                out.append("<tr><td>").append(esc(fd.id().substring(0, 8))).append("</td><td>").append(fd.linkedAccount()).append("</td>")
                        .append("<td>").append(money(fd.principal())).append("</td><td>").append(fd.interestRate()).append("%</td>")
                        .append("<td>").append(fd.tenureMonths()).append("m</td><td>").append(money(fd.maturityAmount())).append("</td>")
                        .append("<td>").append(fd.maturityDate()).append("</td>")
                        .append("<td><span class=\"badge ").append("ACTIVE".equals(fd.status()) ? "success" : "neutral").append("\">").append(fd.status()).append("</span></td><td>");
                if ("ACTIVE".equals(fd.status())) {
                    out.append("<form method=\"post\" action=\"/fd/close\" style=\"display:inline\">").append(csrf(csrf))
                            .append("<input type=\"hidden\" name=\"fdId\" value=\"").append(esc(fd.id())).append("\">")
                            .append("<button class=\"button secondary\">Premature Close</button></form>");
                } else if (fd.payoutAmount() != null) {
                    out.append("Payout: ").append(money(fd.payoutAmount()));
                }
                out.append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("<h3>Recurring Deposits</h3>");
        if (rds.isEmpty()) out.append("<p class=\"muted\">No Recurring Deposits started yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>RD ID</th><th>Account</th><th>Monthly</th><th>Paid</th><th>Total</th><th>Maturity</th><th>Next Due</th><th>Status</th><th>Actions</th></tr></thead><tbody>");
            for (var rd : rds) {
                out.append("<tr><td>").append(esc(rd.id().substring(0, 8))).append("</td><td>").append(rd.linkedAccount()).append("</td>")
                        .append("<td>").append(money(rd.monthlyInstallment())).append("</td>")
                        .append("<td>").append(rd.paidInstallments()).append("/").append(rd.tenureMonths()).append("</td>")
                        .append("<td>").append(money(rd.totalDeposited())).append("</td>")
                        .append("<td>").append(money(rd.maturityAmount())).append("</td>")
                        .append("<td>").append(rd.nextDueDate()).append("</td>")
                        .append("<td><span class=\"badge ").append("ACTIVE".equals(rd.status()) ? "success" : "neutral").append("\">").append(rd.status()).append("</span></td><td class=\"inline-actions\">");
                if ("ACTIVE".equals(rd.status())) {
                    out.append("<form method=\"post\" action=\"/rd/pay\" style=\"display:inline\">").append(csrf(csrf))
                            .append("<input type=\"hidden\" name=\"rdId\" value=\"").append(esc(rd.id())).append("\">")
                            .append("<button class=\"button\">Pay Installment</button></form>");
                }
                if (!"CLOSED".equals(rd.status())) {
                    out.append("<form method=\"post\" action=\"/rd/close\" style=\"display:inline\">").append(csrf(csrf))
                            .append("<input type=\"hidden\" name=\"rdId\" value=\"").append(esc(rd.id())).append("\">")
                            .append("<button class=\"button secondary\">Close</button></form>");
                }
                out.append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String myMoneyPage(BankingContext ctx, UserPrincipal user) {
        List<BankAccount> accounts = ctx.banking().accounts(user);
        Map<TransactionType, BigDecimal> totals = ctx.banking().totalsByType(user);
        BigDecimal totalBal = accounts.stream().map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal income = totals.getOrDefault(TransactionType.DEPOSIT, BigDecimal.ZERO)
                .add(totals.getOrDefault(TransactionType.OPEN_ACCOUNT, BigDecimal.ZERO));
        BigDecimal expenditure = totals.getOrDefault(TransactionType.WITHDRAW, BigDecimal.ZERO);
        BigDecimal transfers = totals.getOrDefault(TransactionType.TRANSFER, BigDecimal.ZERO);
        BigDecimal billsTotal = ctx.billPay().listPayments(user).stream()
                .map(BillPayService.BillPayment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);

        StringBuilder out = new StringBuilder("<section class=\"panel\"><p class=\"eyebrow\">MY MONEY</p><h2>Financial Overview &amp; Cashflow</h2>")
                .append("<div class=\"kpi-grid\">")
                .append("<div class=\"stat\"><span class=\"muted\">Net Account Balance</span><strong>").append(money(totalBal)).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Income (Deposits)</span><strong class=\"credit\">").append(money(income)).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Expenditure (Withdrawals)</span><strong class=\"debit\">").append(money(expenditure)).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Transfers</span><strong>").append(money(transfers)).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Bill &amp; Recharge Spend</span><strong>").append(money(billsTotal)).append("</strong></div>")
                .append("</div></section>");

        out.append("<section id=\"analytics\" class=\"panel analytics-panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">INCOME VS EXPENDITURE</p><h2>Cashflow Trends</h2></div>")
                .append("<label>Range<select id=\"analytics-days\"><option value=\"7\">7 days</option><option value=\"30\" selected>30 days</option><option value=\"90\">90 days</option></select></label></div>")
                .append("<p id=\"analytics-summary\" class=\"muted skeleton-loading\" aria-busy=\"true\">Loading analytics…</p>")
                .append("<canvas id=\"activity-chart\" class=\"canvas-loading\" role=\"img\" aria-label=\"Income vs expenditure chart\"></canvas>")
                .append("<div id=\"account-statistics\" class=\"stat-grid\" aria-busy=\"true\"></div>")
                .append("<p id=\"chart-tooltip\" class=\"chart-tooltip\" aria-live=\"polite\"></p></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">ACCOUNT-WISE SUMMARY</p><h2>Account Breakdown</h2><div class=\"table-wrap\"><table><thead><tr><th>Account</th><th>Type</th><th>Status</th><th>Balance</th></tr></thead><tbody>");
        for (BankAccount a : accounts) {
            out.append("<tr><td>").append(a.accountNumber()).append("</td><td>").append(a.type()).append("</td><td>").append(a.status()).append("</td><td>").append(money(a.balance())).append("</td></tr>");
        }
        out.append("</tbody></table></div></section>");
        return out.toString();
    }

    public static String creditCardsPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<CreditCardService.CreditCard> cards = ctx.creditCards().listCards(user);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><p class=\"eyebrow\">CREDIT CARDS</p><h2>Apply for a Simulated Credit Card</h2>")
                .append("<form method=\"post\" action=\"/credit-cards/apply\" class=\"inline-form\">").append(csrf(csrf))
                .append("<label>Card Tier<select name=\"tier\"><option value=\"CLASSIC\">Classic (up to ₹50,000)</option><option value=\"GOLD\">Gold (up to ₹2,00,000)</option><option value=\"PLATINUM\">Platinum (up to ₹5,00,000)</option></select></label>")
                .append("<label>Requested Limit (₹)<input name=\"limit\" type=\"number\" min=\"10000\" max=\"500000\" step=\"1000\" value=\"50000\" required></label>")
                .append("<button class=\"button\">Submit Application</button></form></section>");

        for (var card : cards) {
            out.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">").append(esc(card.tier())).append(" CREDIT CARD</p>")
                    .append("<h2>").append(esc(card.maskedNumber())).append("</h2></div>")
                    .append("<span class=\"badge ").append("ACTIVE".equals(card.status()) ? "success" : "BLOCKED".equals(card.status()) ? "failed" : "amber").append("\">")
                    .append(esc(card.status())).append("</span></div>")
                    .append("<div class=\"kpi-grid\">")
                    .append("<div class=\"stat\"><span class=\"muted\">Credit Limit</span><strong>").append(money(card.creditLimit())).append("</strong></div>")
                    .append("<div class=\"stat\"><span class=\"muted\">Available Credit</span><strong class=\"credit\">").append(money(card.availableCredit())).append("</strong></div>")
                    .append("<div class=\"stat\"><span class=\"muted\">Outstanding</span><strong class=\"debit\">").append(money(card.outstandingBalance())).append("</strong></div>")
                    .append("<div class=\"stat\"><span class=\"muted\">Minimum Due</span><strong>").append(money(card.minimumDue())).append("</strong></div>")
                    .append("<div class=\"stat\"><span class=\"muted\">Due Date</span><strong>").append(card.dueDate()).append("</strong></div>")
                    .append("</div>");
            if ("ACTIVE".equals(card.status()) || "BLOCKED".equals(card.status())) {
                out.append("<div class=\"grid two\" style=\"margin-top:16px\">")
                        .append("<form method=\"post\" action=\"/credit-cards/spend\" class=\"form-grid\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"cardId\" value=\"").append(esc(card.id())).append("\">")
                        .append("<label>Merchant<input name=\"merchant\" type=\"text\" required placeholder=\"e.g., Amazon, Grocery\"></label>")
                        .append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" required></label>")
                        .append("<button class=\"button secondary\">Simulate Card Purchase</button></form>")
                        .append("<form method=\"post\" action=\"/credit-cards/pay\" class=\"form-grid\">").append(csrf(csrf)).append(keyField())
                        .append("<input type=\"hidden\" name=\"cardId\" value=\"").append(esc(card.id())).append("\">")
                        .append("<label>Pay From Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                        .append("<label>Payment Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" value=\"").append(card.outstandingBalance()).append("\" required></label>")
                        .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                        .append("<button class=\"button\">Pay Card Bill</button></form></div>")
                        .append("<form method=\"post\" action=\"/credit-cards/controls\" class=\"inline-form\" style=\"margin-top:12px\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"cardId\" value=\"").append(esc(card.id())).append("\">")
                        .append("<label>Per-Tx Spending Limit<input name=\"spendingLimit\" type=\"number\" min=\"1\" max=\"").append(card.creditLimit()).append("\" step=\"1\" value=\"").append(card.spendingLimit()).append("\"></label>")
                        .append("<label>Card Status<select name=\"block\"><option value=\"false\"").append("ACTIVE".equals(card.status()) ? " selected" : "").append(">Active</option><option value=\"true\"").append("BLOCKED".equals(card.status()) ? " selected" : "").append(">Blocked</option></select></label>")
                        .append("<button class=\"button secondary\">Update Controls</button></form>");
            }
            var txs = ctx.creditCards().listTransactions(card.id(), user);
            if (!txs.isEmpty()) {
                out.append("<h3>Card Statement</h3><div class=\"table-wrap\"><table><thead><tr><th>Merchant</th><th>Type</th><th>Amount</th><th>Date</th></tr></thead><tbody>");
                for (var t : txs) {
                    out.append("<tr><td>").append(esc(t.merchant())).append("</td><td>").append(t.txType()).append("</td><td>").append(money(t.amount())).append("</td><td>").append(fmtTime(t.createdAt())).append("</td></tr>");
                }
                out.append("</tbody></table></div>");
            }
            out.append("</section>");
        }
        return out.toString();
    }

    public static String loansPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<LoanService.LoanRecord> loans = ctx.loans().listLoans(user);

        StringBuilder out = new StringBuilder("<section class=\"grid two\">")
                .append("<article class=\"panel\"><p class=\"eyebrow\">EMI CALCULATOR</p><h2>Reducing-Balance EMI Estimator</h2>")
                .append("<div class=\"form-grid\">")
                .append("<label>Loan Principal (₹)<input id=\"emi-p\" type=\"number\" min=\"10000\" value=\"500000\"></label>")
                .append("<label>Annual Rate (%)<input id=\"emi-r\" type=\"number\" min=\"1\" max=\"36\" step=\"0.05\" value=\"10.50\"></label>")
                .append("<label>Tenure (Months)<input id=\"emi-n\" type=\"number\" min=\"3\" max=\"360\" value=\"36\"></label>")
                .append("<div style=\"display:flex;align-items:end\"><button type=\"button\" id=\"calc-emi-btn\" class=\"button secondary\">Calculate EMI</button></div>")
                .append("</div><p id=\"emi-result\" class=\"muted\" style=\"margin-top:12px\">Adjust values and click Calculate EMI.</p></article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">APPLY FOR LOAN</p><h2>Loan Application</h2>")
                .append("<p class=\"muted\">Applications require administrator approval before disbursement.</p>")
                .append("<form method=\"post\" action=\"/loans/apply\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Disbursement Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Loan Type<select name=\"loanType\"><option value=\"PERSONAL\">Personal (12.50%)</option><option value=\"HOME\">Home (8.50%)</option><option value=\"EDUCATION\">Education (9.25%)</option><option value=\"VEHICLE\">Vehicle (9.75%)</option></select></label>")
                .append("<label>Amount (Min ₹10,000)<input name=\"principal\" type=\"number\" min=\"10000\" step=\"100\" required></label>")
                .append("<label>Tenure (Months, 3–360)<input name=\"tenure\" type=\"number\" min=\"3\" max=\"360\" value=\"24\" required></label>")
                .append("<div><button class=\"button\">Submit Loan Application</button></div></form></article></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">MY LOANS</p><h2>Loan Accounts &amp; Repayments</h2>");
        if (loans.isEmpty()) out.append("<p class=\"muted\">No loan applications yet.</p>");
        else {
            for (var loan : loans) {
                out.append("<div class=\"monitor-row\" style=\"display:block;margin-bottom:14px\">")
                        .append("<div class=\"section-head\"><strong>").append(loan.loanType()).append(" Loan · ").append(money(loan.principal()))
                        .append(" @ ").append(loan.interestRate()).append("%</strong>")
                        .append("<span class=\"badge ").append("APPROVED".equals(loan.status()) ? "success" : "REJECTED".equals(loan.status()) ? "failed" : "amber").append("\">").append(loan.status()).append("</span></div>")
                        .append("<p class=\"muted\">EMI: ").append(money(loan.emiAmount())).append(" · Outstanding: ").append(money(loan.outstandingBalance()))
                        .append(" · Total Interest: ").append(money(loan.totalInterest())).append(" · Tenure: ").append(loan.tenureMonths()).append("m</p>");
                if ("APPROVED".equals(loan.status())) {
                    out.append("<form method=\"post\" action=\"/loans/pay\" class=\"inline-form\">").append(csrf(csrf)).append(keyField())
                            .append("<input type=\"hidden\" name=\"loanId\" value=\"").append(esc(loan.id())).append("\">")
                            .append("<label>Payment Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" value=\"").append(loan.emiAmount()).append("\" required></label>")
                            .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                            .append("<button class=\"button\">Pay EMI / Early Repay</button></form>");
                }
                out.append("</div>");
            }
        }
        out.append("</section>");
        return out.toString();
    }

    public static String insurancePage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<InsuranceService.InsurancePolicy> policies = ctx.insurance().listPolicies(user);
        StringBuilder out = new StringBuilder("<div class=\"alert\" role=\"note\"><strong>Simulation Notice:</strong> All insurance policies, premiums, and coverage amounts in this module are simulated for demonstration and are not real insurance contracts.</div>")
                .append("<section class=\"panel\"><p class=\"eyebrow\">INSURANCE CATALOGUE</p><h2>Apply &amp; Purchase Simulated Policy</h2>")
                .append("<form method=\"post\" action=\"/insurance/apply\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Linked Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Insurance Type<select name=\"type\"><option value=\"LIFE\">Life Insurance</option><option value=\"HEALTH\">Health Insurance</option><option value=\"VEHICLE\">Vehicle Insurance</option><option value=\"TRAVEL\">Travel Insurance</option></select></label>")
                .append("<label>Plan Name<input name=\"planName\" type=\"text\" placeholder=\"e.g., Family Care Shield\" required></label>")
                .append("<label>Coverage Amount (Min ₹50,000)<input name=\"coverage\" type=\"number\" min=\"50000\" step=\"10000\" value=\"500000\" required></label>")
                .append("<label>Insured Age (18–80)<input name=\"age\" type=\"number\" min=\"18\" max=\"80\" value=\"30\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Calculate Premium &amp; Apply</button></div></form></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">MY POLICIES</p><h2>Simulated Insurance Policies</h2>");
        if (policies.isEmpty()) out.append("<p class=\"muted\">No simulated insurance policies yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Type</th><th>Plan</th><th>Coverage</th><th>Annual Premium</th><th>Renewal</th><th>Status</th></tr></thead><tbody>");
            for (var p : policies) {
                out.append("<tr><td>").append(esc(p.insuranceType())).append("</td><td>").append(esc(p.planName())).append("</td>")
                        .append("<td>").append(money(p.coverageAmount())).append("</td><td>").append(money(p.annualPremium())).append("</td>")
                        .append("<td>").append(p.renewalDate()).append("</td><td><span class=\"badge ").append("ACTIVE".equals(p.status()) ? "success" : "amber").append("\">").append(p.status()).append("</span></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String safetyCentrePage(BankingContext ctx, UserPrincipal user, String csrf) {
        PinService.PinStatus pinStatus = ctx.pins().status(user);
        List<SecurityAuditDao.SecurityEvent> events = ctx.auth().securityEvents(user, null, null, 20);
        StringBuilder out = new StringBuilder("<section class=\"grid two\">");

        // Transaction PIN Management
        out.append("<article class=\"panel\"><p class=\"eyebrow\">TRANSACTION PIN</p><h2>")
                .append(pinStatus.configured() ? "Change or Reset Transaction PIN" : "Set Transaction PIN").append("</h2>")
                .append("<p class=\"muted\">Status: ").append(pinStatus.configured() ? "Configured" : "Not configured")
                .append(pinStatus.failedAttempts() > 0 ? " · Failed attempts: " + pinStatus.failedAttempts() : "").append("</p>");
        if (!pinStatus.configured()) {
            out.append("<form method=\"post\" action=\"/pin/set\" class=\"form-grid\">").append(csrf(csrf))
                    .append("<label>New PIN (4–6 digits)<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" required></label>")
                    .append("<label>Confirm PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" required></label>")
                    .append("<div><button class=\"button\">Set Transaction PIN</button></div></form>");
        } else {
            out.append("<form method=\"post\" action=\"/pin/change\" class=\"form-grid\">").append(csrf(csrf))
                    .append("<label>Current PIN<input name=\"currentPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                    .append("<label>New PIN (4–6 digits)<input name=\"newPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                    .append("<label>Confirm New PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                    .append("<div><button class=\"button\">Change PIN</button></div></form>")
                    .append("<hr><h3>Forgot PIN? Reset with Account Password</h3>")
                    .append("<form method=\"post\" action=\"/pin/reset\" class=\"form-grid\">").append(csrf(csrf))
                    .append("<label>Account Password<input name=\"accountPassword\" type=\"password\" required></label>")
                    .append("<label>New PIN (4–6 digits)<input name=\"newPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                    .append("<label>Confirm New PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                    .append("<div><button class=\"button secondary\">Reset PIN</button></div></form>");
        }
        out.append("</article>");

        // Password & Freeze Request
        out.append("<article class=\"panel\"><p class=\"eyebrow\">ACCOUNT SECURITY</p><h2>Password &amp; Emergency Controls</h2>")
                .append("<form method=\"post\" action=\"/password\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Current Password<input name=\"currentPassword\" type=\"password\" required></label>")
                .append("<label>New Password (12+ chars)<input name=\"newPassword\" type=\"password\" minlength=\"12\" required></label>")
                .append("<div><button class=\"button secondary\">Change Password</button></div></form>")
                .append("<hr><h3>Report Suspicious Activity / Request Account Freeze</h3>")
                .append("<form method=\"post\" action=\"/support\" class=\"form-grid\">").append(csrf(csrf))
                .append("<input type=\"hidden\" name=\"category\" value=\"SUSPICIOUS_ACTIVITY\">")
                .append("<label>Subject<input name=\"subject\" type=\"text\" value=\"Urgent: Security / Freeze Request\" required></label>")
                .append("<label>Details<input name=\"description\" type=\"text\" placeholder=\"Describe suspicious activity or account to freeze\" required></label>")
                .append("<div><button class=\"button debit\">Submit Security Report</button></div></form></article></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">LOGIN &amp; PIN AUDIT</p><h2>Recent Security Activity</h2>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>Event</th><th>User</th><th>Timestamp</th></tr></thead><tbody>");
        for (var e : events) {
            out.append("<tr><td><span class=\"badge ").append(e.eventType().contains("FAIL") || e.eventType().contains("LOCK") ? "failed" : "neutral").append("\">")
                    .append(esc(e.eventType())).append("</span></td><td>").append(esc(e.username())).append("</td><td>").append(fmtTime(e.createdAt())).append("</td></tr>");
        }
        out.append("</tbody></table></div></section>");
        return out.toString();
    }

    public static String billPayPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<BillPayService.BillProvider> providers = ctx.billPay().listProviders(false);
        List<BillPayService.SavedBiller> saved = ctx.billPay().listSavedBillers(user);
        List<BillPayService.BillPayment> payments = ctx.billPay().listPayments(user);

        StringBuilder out = new StringBuilder("<div class=\"alert\" role=\"note\"><strong>Demonstration Providers:</strong> Bill payments use local demonstration provider data and are recorded in the bank ledger.</div>")
                .append("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">BILL PAY &amp; RECHARGE</p><h2>Pay Utility or Recharge</h2>")
                .append("<form method=\"post\" action=\"/bill-pay\" class=\"form-grid\" data-once>").append(csrf(csrf)).append(keyField())
                .append("<label>Pay From Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Service Provider<select name=\"providerId\" required>");
        for (var p : providers) {
            out.append("<option value=\"").append(esc(p.id())).append("\">").append(esc(p.category())).append(" · ").append(esc(p.name())).append("</option>");
        }
        out.append("</select></label>")
                .append("<label>Consumer ID / Mobile No<input name=\"consumerId\" type=\"text\" required maxlength=\"64\"></label>")
                .append("<label>Bill Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<label><input type=\"checkbox\" name=\"saveBiller\" value=\"true\" style=\"width:auto;height:auto\"> Save biller for quick pay</label>")
                .append("<label>Biller Nickname (optional)<input name=\"nickname\" type=\"text\" maxlength=\"80\"></label>")
                .append("<div><button class=\"button\">Pay Bill</button></div></form></article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">SAVED BILLERS</p><h2>Quick Billers</h2>");
        if (saved.isEmpty()) out.append("<p class=\"muted\">No saved billers yet.</p>");
        else {
            out.append("<ul class=\"clean-list\">");
            for (var s : saved) {
                out.append("<li><strong>").append(esc(s.nickname())).append("</strong> · ").append(esc(s.providerName()))
                        .append(" (").append(esc(s.consumerId())).append(")</li>");
            }
            out.append("</ul>");
        }
        out.append("<h3>Recent Bill Payments</h3>");
        if (payments.isEmpty()) out.append("<p class=\"muted\">No bill payments yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Provider</th><th>Consumer</th><th>Amount</th><th>Date</th></tr></thead><tbody>");
            for (var p : payments) {
                out.append("<tr><td>").append(esc(p.providerId())).append("</td><td>").append(esc(p.consumerId())).append("</td><td>").append(money(p.amount())).append("</td><td>").append(fmtTime(p.paidAt())).append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</article></section>");
        return out.toString();
    }

    public static String cardsForexPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<DebitForexService.DebitCard> cards = ctx.debitForex().listCards(user);
        List<DebitForexService.ForexRate> rates = ctx.debitForex().listRates();
        List<DebitForexService.ForexTransaction> fxHistory = ctx.debitForex().listForexTransactions(user);

        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">DEBIT CARDS</p><h2>Debit Card Management</h2></div>");
        if (!active.isEmpty()) {
            out.append("<form method=\"post\" action=\"/debit-cards/issue\" class=\"inline-actions\">").append(csrf(csrf))
                    .append("<select name=\"account\">").append(accountOptions(active)).append("</select>")
                    .append("<button class=\"button\">Issue / View Card</button></form>");
        }
        out.append("</div>");
        if (cards.isEmpty()) out.append("<p class=\"muted\">Select an active account above to issue a virtual debit card.</p>");
        else {
            for (var c : cards) {
                out.append("<form method=\"post\" action=\"/debit-cards/controls\" class=\"inline-form\" style=\"padding:12px 0;border-bottom:1px solid var(--line)\">")
                        .append(csrf(csrf)).append("<input type=\"hidden\" name=\"cardId\" value=\"").append(esc(c.id())).append("\">")
                        .append("<div><strong>").append(esc(c.maskedNumber())).append("</strong><br><small class=\"muted\">Acct ").append(c.accountNo()).append(" · CVV hidden</small></div>")
                        .append("<label>Status<select name=\"status\"><option value=\"ACTIVE\"").append("ACTIVE".equals(c.status()) ? " selected" : "").append(">ACTIVE</option><option value=\"INACTIVE\"").append("INACTIVE".equals(c.status()) ? " selected" : "").append(">INACTIVE</option><option value=\"BLOCKED\"").append("BLOCKED".equals(c.status()) ? " selected" : "").append(">BLOCKED</option></select></label>")
                        .append("<label>Daily Limit (₹)<input name=\"dailyLimit\" type=\"number\" min=\"1000\" max=\"200000\" value=\"").append(c.dailyLimit()).append("\"></label>")
                        .append("<label>Online<select name=\"online\"><option value=\"true\"").append(c.onlineEnabled() ? " selected" : "").append(">Enabled</option><option value=\"false\"").append(!c.onlineEnabled() ? " selected" : "").append(">Disabled</option></select></label>")
                        .append("<label>International<select name=\"international\"><option value=\"true\"").append(c.internationalEnabled() ? " selected" : "").append(">Enabled</option><option value=\"false\"").append(!c.internationalEnabled() ? " selected" : "").append(">Disabled</option></select></label>")
                        .append("<button class=\"button secondary\">Save</button></form>");
            }
        }
        out.append("</section>");

        out.append("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">FOREX CONVERTER (DEMO RATES)</p><h2>Buy / Sell Foreign Currency</h2>")
                .append("<form method=\"post\" action=\"/forex/convert\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Direction<select name=\"direction\"><option value=\"BUY_FOREX\">Buy Forex (Debit INR)</option><option value=\"SELL_FOREX\">Sell Forex (Credit INR)</option></select></label>")
                .append("<label>Currency<select name=\"currency\">");
        for (var r : rates) {
            out.append("<option value=\"").append(esc(r.currencyCode())).append("\">").append(esc(r.currencyCode())).append(" — ").append(esc(r.currencyName())).append(" (₹").append(r.rateToInr()).append(")</option>");
        }
        out.append("</select></label>")
                .append("<label>Foreign Amount<input name=\"foreignAmount\" type=\"number\" min=\"1\" step=\"0.01\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Execute Forex Simulation</button></div></form></article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">FOREX HISTORY</p><h2>Recent Conversions</h2>");
        if (fxHistory.isEmpty()) out.append("<p class=\"muted\">No forex conversions yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Type</th><th>Foreign</th><th>INR</th><th>Rate</th><th>Date</th></tr></thead><tbody>");
            for (var fx : fxHistory) {
                out.append("<tr><td>").append(esc(fx.direction())).append("</td><td>").append(fx.foreignAmount()).append(" ").append(esc(fx.currencyCode())).append("</td><td>").append(money(fx.inrAmount())).append("</td><td>₹").append(fx.rateApplied()).append("</td><td>").append(fmtTime(fx.createdAt())).append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</article></section>");
        return out.toString();
    }

    public static String upiPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<UpiService.UpiProfile> profiles = ctx.upi().listProfiles(user);
        List<UpiService.UpiTransaction> txs = ctx.upi().listTransactions(user);

        StringBuilder out = new StringBuilder("<div class=\"alert\" role=\"note\"><strong>Internal UPI Simulator:</strong> Simulates BHIM UPI-style @simbank transfers and collect requests inside this banking simulator (no real NPCI/BHIM network connection).</div>");
        out.append("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">UPI PROFILE</p><h2>Create @simbank UPI ID</h2>")
                .append("<form method=\"post\" action=\"/upi/create\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Handle Prefix<input name=\"handle\" type=\"text\" value=\"").append(esc(user.username())).append("\" pattern=\"[a-z0-9._-]{3,32}\" required></label>")
                .append("<label>Link Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<div><button class=\"button\">Create UPI ID</button></div></form>");
        if (!profiles.isEmpty()) {
            out.append("<h3>My UPI IDs &amp; QR Payload</h3><ul class=\"clean-list\">");
            for (var p : profiles) {
                out.append("<li><strong>").append(esc(p.upiId())).append("</strong> → Account ").append(p.linkedAccount())
                        .append("<br><small class=\"muted\">QR: <code>").append(esc(ctx.upi().qrPayload(p.upiId()))).append("</code></small></li>");
            }
            out.append("</ul>");
        }
        out.append("</article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">SEND / REQUEST</p><h2>UPI Payment</h2>")
                .append("<form method=\"post\" action=\"/upi/send\" class=\"form-grid\" data-once>").append(csrf(csrf)).append(keyField())
                .append("<label>From My UPI ID<select name=\"payerUpi\" required>");
        for (var p : profiles) out.append("<option value=\"").append(esc(p.upiId())).append("\">").append(esc(p.upiId())).append("</option>");
        out.append("</select></label>")
                .append("<label>Payee UPI ID<input name=\"payeeUpi\" type=\"text\" placeholder=\"e.g., demo@simbank\" required></label>")
                .append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" required></label>")
                .append("<label>Note<input name=\"note\" type=\"text\" maxlength=\"100\"></label>")
                .append("<label>UPI / Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Pay via UPI</button></div></form>")
                .append("<hr><h3>Request Money (Collect Simulation)</h3>")
                .append("<form method=\"post\" action=\"/upi/request\" class=\"inline-form\">").append(csrf(csrf))
                .append("<label>My Receiving UPI<select name=\"myUpi\" required>");
        for (var p : profiles) out.append("<option value=\"").append(esc(p.upiId())).append("\">").append(esc(p.upiId())).append("</option>");
        out.append("</select></label>")
                .append("<label>Request From UPI<input name=\"fromUpi\" type=\"text\" required></label>")
                .append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"1\" step=\"0.01\" required></label>")
                .append("<button class=\"button secondary\">Send Request</button></form></article></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">UPI HISTORY</p><h2>Recent UPI Activity</h2>");
        if (txs.isEmpty()) out.append("<p class=\"muted\">No UPI transactions yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Payer</th><th>Payee</th><th>Kind</th><th>Amount</th><th>Status</th><th>Action</th></tr></thead><tbody>");
            for (var t : txs) {
                out.append("<tr><td>").append(esc(t.payerUpi())).append("</td><td>").append(esc(t.payeeUpi())).append("</td><td>").append(t.txKind()).append("</td><td>").append(money(t.amount())).append("</td><td><span class=\"badge neutral\">").append(t.status()).append("</span></td><td>");
                if ("PENDING".equals(t.status()) && profiles.stream().anyMatch(p -> p.upiId().equals(t.payerUpi()))) {
                    out.append("<form method=\"post\" action=\"/upi/respond\" class=\"inline-actions\">").append(csrf(csrf))
                            .append("<input type=\"hidden\" name=\"upiTxId\" value=\"").append(esc(t.id())).append("\">")
                            .append("<input name=\"pin\" type=\"password\" inputmode=\"numeric\" placeholder=\"PIN\" style=\"width:84px\">")
                            .append("<button name=\"approve\" value=\"true\" class=\"button\">Pay</button>")
                            .append("<button name=\"approve\" value=\"false\" class=\"button secondary\">Decline</button></form>");
                }
                out.append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String mutualFundsPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        var funds = ctx.mutualFunds().catalogue();
        var holdings = ctx.mutualFunds().portfolio(user);
        var sips = ctx.mutualFunds().listSips(user);

        StringBuilder out = new StringBuilder("<div class=\"alert\" role=\"note\"><strong>Simulated Market Data:</strong> All NAVs, returns, and portfolio valuations are simulated for educational demonstration.</div>");
        out.append("<section class=\"panel\"><p class=\"eyebrow\">MUTUAL FUND CATALOGUE</p><h2>Available Funds</h2><div class=\"table-wrap\"><table><thead><tr><th>Fund</th><th>Category</th><th>Risk</th><th>NAV (₹)</th><th>1Y Return</th></tr></thead><tbody>");
        for (var f : funds) {
            out.append("<tr><td><strong>").append(esc(f.name())).append("</strong></td><td>").append(f.category()).append("</td><td>").append(f.riskLevel()).append("</td><td>₹").append(f.nav()).append("</td><td class=\"credit\">+").append(f.oneYearReturn()).append("%</td></tr>");
        }
        out.append("</tbody></table></div></section>");

        out.append("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">LUMPSUM INVESTMENT</p><h2>Buy Mutual Fund Units</h2>")
                .append("<form method=\"post\" action=\"/mutual-funds/buy\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Fund<select name=\"fundCode\" required>");
        for (var f : funds) out.append("<option value=\"").append(esc(f.code())).append("\">").append(esc(f.name())).append(" (NAV ₹").append(f.nav()).append(")</option>");
        out.append("</select></label>")
                .append("<label>Amount (Min ₹500)<input name=\"amount\" type=\"number\" min=\"500\" step=\"100\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Buy Units</button></div></form></article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">SYSTEMATIC INVESTMENT PLAN</p><h2>Start Monthly SIP</h2>")
                .append("<form method=\"post\" action=\"/mutual-funds/sip\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Account<select name=\"account\" required>").append(accountOptions(active)).append("</select></label>")
                .append("<label>Fund<select name=\"fundCode\" required>");
        for (var f : funds) out.append("<option value=\"").append(esc(f.code())).append("\">").append(esc(f.name())).append("</option>");
        out.append("</select></label>")
                .append("<label>Monthly SIP (Min ₹500)<input name=\"amount\" type=\"number\" min=\"500\" step=\"100\" required></label>")
                .append("<label>Duration (Months)<input name=\"duration\" type=\"number\" min=\"3\" max=\"240\" value=\"12\" required></label>")
                .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" required></label>")
                .append("<div><button class=\"button\">Start SIP</button></div></form></article></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">PORTFOLIO</p><h2>My Holdings &amp; Active SIPs</h2>");
        if (holdings.isEmpty()) out.append("<p class=\"muted\">No mutual fund holdings yet.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Fund</th><th>Units</th><th>Invested</th><th>Current Value</th><th>P&amp;L</th><th>Redeem</th></tr></thead><tbody>");
            for (var h : holdings) {
                out.append("<tr><td><strong>").append(esc(h.fundName())).append("</strong></td><td>").append(h.units()).append("</td><td>").append(money(h.investedAmount())).append("</td><td>").append(money(h.currentValue())).append("</td><td class=\"")
                        .append(h.profitLoss().signum() >= 0 ? "credit" : "debit").append("\">").append(money(h.profitLoss())).append("</td><td>")
                        .append("<form method=\"post\" action=\"/mutual-funds/redeem\" class=\"inline-actions\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"fundCode\" value=\"").append(esc(h.fundCode())).append("\">")
                        .append("<select name=\"account\" style=\"width:130px\">").append(accountOptions(active)).append("</select>")
                        .append("<input name=\"units\" type=\"number\" step=\"0.0001\" max=\"").append(h.units()).append("\" value=\"").append(h.units()).append("\" style=\"width:100px\">")
                        .append("<input name=\"pin\" type=\"password\" inputmode=\"numeric\" placeholder=\"PIN\" style=\"width:80px\" required>")
                        .append("<button class=\"button secondary\">Redeem</button></form></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        if (!sips.isEmpty()) {
            out.append("<h3>Active SIP Schedules</h3><ul class=\"clean-list\">");
            for (var s : sips) {
                out.append("<li><strong>").append(esc(s.fundName())).append("</strong> · ").append(money(s.monthlyAmount()))
                        .append("/mo · ").append(s.installmentsPaid()).append("/").append(s.durationMonths()).append(" paid · Next: ").append(s.nextRunDate()).append("</li>");
            }
            out.append("</ul>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String taxReportsPage(BankingContext ctx, UserPrincipal user) {
        int year = LocalDate.now().getYear();
        TaxReportService.TaxSummary summary = ctx.taxReports().annualEstimate(year, user);
        return "<div class=\"alert\" role=\"note\"><strong>Tax Estimate Disclaimer:</strong> Figures below are estimated interest summaries from simulated records and do not constitute official tax advice or filings.</div>" +
                "<section class=\"panel\"><p class=\"eyebrow\">TAX &amp; INTEREST SUMMARY (" + year + ")</p><h2>Annual Financial &amp; Interest Estimates</h2>" +
                "<div class=\"kpi-grid\">" +
                "<div class=\"stat\"><span class=\"muted\">Est. Savings Interest (3.5%)</span><strong>" + money(summary.estimatedSavingsInterest()) + "</strong></div>" +
                "<div class=\"stat\"><span class=\"muted\">Est. FD Interest</span><strong>" + money(summary.estimatedFdInterest()) + "</strong></div>" +
                "<div class=\"stat\"><span class=\"muted\">Est. RD Interest</span><strong>" + money(summary.estimatedRdInterest()) + "</strong></div>" +
                "<div class=\"stat\"><span class=\"muted\">Total Est. Taxable Interest</span><strong>" + money(summary.totalEstimatedTaxableInterest()) + "</strong></div>" +
                "<div class=\"stat\"><span class=\"muted\">Loan Interest (Approved)</span><strong>" + money(summary.estimatedLoanInterestPaid()) + "</strong></div>" +
                "</div></section>" +
                "<section class=\"panel\"><p class=\"eyebrow\">DOWNLOADABLE STATEMENTS</p><h2>Monthly &amp; Annual Exports</h2>" +
                "<div class=\"inline-actions\">" +
                "<a class=\"button\" href=\"/statement.pdf?from=" + year + "-01-01&through=" + LocalDate.now() + "\">Annual Statement (PDF)</a>" +
                "<a class=\"button secondary\" href=\"/statement.csv?from=" + year + "-01-01&through=" + LocalDate.now() + "\">Annual Statement (CSV)</a>" +
                "<a class=\"button secondary\" href=\"/statement.xlsx?from=" + year + "-01-01&through=" + LocalDate.now() + "\">Annual Statement (XLSX)</a>" +
                "<a class=\"button secondary\" href=\"/statement\">Custom Statement Builder →</a>" +
                "</div></section>";
    }

    public static String fullProfilePage(BankingContext ctx, UserPrincipal user, String csrf) {
        UserProfile p = ctx.auth().profile(user);
        List<BankAccount> accounts = ctx.banking().accounts(user);
        CustomerKyc kyc = ctx.kyc().find(ctx.database(), user.username());

        String cid = user.customerId();
        if ((cid == null || cid.isBlank()) && kyc != null && kyc.customerId() != null && !kyc.customerId().isBlank()) {
            cid = kyc.customerId();
        }
        if (cid == null || cid.isBlank()) {
            try (var conn = ctx.database().connection()) {
                cid = new com.example.bank.dao.UserDao().customerId(conn, user.username());
            } catch (Exception ignore) { }
        }
        String cidDisplay = (cid != null && !cid.isBlank()) ? cid : "Not Assigned";

        String displayName = (p.displayName() != null && !p.displayName().isBlank()) ? p.displayName() : p.username();
        String fullName = (kyc != null && kyc.fullName() != null && !kyc.fullName().isBlank()) ? kyc.fullName() : displayName;
        String avatarInitials = WebUi.initials(displayName);

        long activeAccounts = accounts.stream().filter(a -> a.status() == AccountStatus.ACTIVE).count();
        long savingsCount = accounts.stream().filter(a -> a.type() == AccountType.SAVINGS && a.status() == AccountStatus.ACTIVE).count();
        long currentCount = accounts.stream().filter(a -> a.type() == AccountType.CURRENT && a.status() == AccountStatus.ACTIVE).count();
        boolean isCustomer = user.role() == Role.CUSTOMER;
        boolean hasPin = !isCustomer || ctx.pins().hasPin(user);

        String accountStatusLabel;
        String accountStatusBadge;
        if (!isCustomer) {
            accountStatusLabel = user.role().name();
            accountStatusBadge = "neutral";
        } else if (activeAccounts > 0) {
            accountStatusLabel = "Active Customer";
            accountStatusBadge = "success";
        } else if (accounts.isEmpty()) {
            accountStatusLabel = "No Accounts Yet";
            accountStatusBadge = "neutral";
        } else {
            accountStatusLabel = "Account Restricted";
            accountStatusBadge = "amber";
        }

        String panDisplay = (kyc != null && kyc.hasForm60()) ? "Form 60 Declared"
                : (kyc != null && kyc.panNumber() != null && !kyc.panNumber().isBlank()) ? CustomerKyc.maskPan(kyc.panNumber())
                : "Not Provided";
        boolean kycVerified = kyc != null && "VERIFIED".equalsIgnoreCase(kyc.kycStatus());
        boolean kycPending = kyc != null && "PENDING".equalsIgnoreCase(kyc.kycStatus());
        String kycBadgeText = kycVerified ? "KYC Verified ✓" : kycPending ? "KYC Pending" : "Not Verified";
        String kycBadgeCls = kycVerified ? "success" : kycPending ? "amber" : "neutral";

        boolean aadhaarLinked = kyc != null && (("SIMULATED_EKYC_LINKED".equalsIgnoreCase(kyc.aadhaarStatus()))
                || (kyc.aadhaarLast4() != null && !kyc.aadhaarLast4().isBlank()));
        String aadhaarText = aadhaarLinked ? "Linked (" + CustomerKyc.maskAadhaar(kyc.aadhaarLast4()) + ")" : "Not Linked";

        boolean ckycRegistered = kyc != null && kyc.ckycId() != null && !kyc.ckycId().isBlank();
        String ckycText = ckycRegistered ? "Registered (" + kyc.ckycId() + ")" : "Not Registered";

        boolean mobileVerified = kyc != null && kyc.mobileVerified();
        String mobileStatusText = mobileVerified ? "Verified" : (p.mobile() != null && !p.mobile().isBlank() ? "Self-declared" : "Not Provided");

        String checkSvg = "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M22 11.08V12a10 10 0 1 1-5.93-9.14\"/><polyline points=\"22 4 12 14.01 9 11.01\"/></svg>";
        String infoSvg = "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"12\"/><line x1=\"12\" y1=\"8\" x2=\"12.01\" y2=\"8\"/></svg>";

        String accountsSummary = isCustomer
                ? activeAccounts + " / 2 Allowed"
                : accounts.size() + " Managed Account(s)";
        String accountsSubSummary = isCustomer
                ? "(" + savingsCount + " Savings, " + currentCount + " Current)"
                : "Administrator workspace access";

        return "<section class=\"profile-workspace\">" +
                "<form method=\"post\" action=\"/profile\" id=\"profile-form\" class=\"profile-col-left\">" + csrf(csrf) +
                "<article class=\"panel profile-personal-panel\" id=\"profile-personal-panel\">" +
                "<div class=\"profile-card-head\">" +
                "<div class=\"profile-card-title-group\">" +
                "<div class=\"profile-title-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg></div>" +
                "<div><h2>My Profile</h2><p class=\"profile-subtitle\">Personal Information &amp; Preferences</p></div>" +
                "</div>" +
                "<a href=\"#profile-displayName\" role=\"button\" class=\"button secondary btn-sm profile-edit-trigger\" id=\"profile-edit-toggle\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"14\" height=\"14\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M12 20h9\"/><path d=\"M16.5 3.5a2.121 2.121 0 1 1 3 3L7 19l-4 1 1-4Z\"/></svg>" +
                "<span>Edit Profile</span></a>" +
                "</div>" +

                "<div class=\"profile-identity-banner\">" +
                "<div class=\"profile-avatar-lg\" aria-hidden=\"true\">" + esc(avatarInitials) + "</div>" +
                "<div class=\"profile-identity-meta\">" +
                "<div class=\"profile-name-row\"><h3>" + esc(displayName) + "</h3><span class=\"badge " + accountStatusBadge + "\">" + esc(accountStatusLabel) + "</span></div>" +
                "<p class=\"profile-cid-line\">Customer ID: <strong class=\"mono\">" + esc(cidDisplay) + "</strong> <span class=\"muted\">· @" + esc(p.username()) + "</span></p>" +
                "</div>" +
                "</div>" +

                "<div class=\"profile-section-label\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M23 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>" +
                "<span>Personal Information</span>" +
                "<small class=\"profile-edit-status\" id=\"profile-edit-status\">Click fields or Edit Profile to update</small>" +
                "</div>" +

                "<div class=\"profile-info-rows\">" +
                "<div class=\"profile-info-row\"><span class=\"profile-row-label\">Full Name</span><span class=\"profile-row-static\">" + esc(fullName) + "</span></div>" +
                "<label class=\"profile-info-row\" for=\"profile-displayName\"><span class=\"profile-row-label\">Display Name</span>" +
                "<input id=\"profile-displayName\" class=\"profile-inline-input\" name=\"displayName\" type=\"text\" required maxlength=\"80\" value=\"" + esc(displayName) + "\" placeholder=\"Enter display name\"></label>" +
                "<label class=\"profile-info-row\" for=\"profile-email\"><span class=\"profile-row-label\">Email Address</span>" +
                "<input id=\"profile-email\" class=\"profile-inline-input\" name=\"email\" type=\"email\" maxlength=\"120\" value=\"" + esc(p.email()) + "\" placeholder=\"Not provided\"></label>" +
                "<label class=\"profile-info-row\" for=\"profile-mobile\"><span class=\"profile-row-label\">Mobile Number</span>" +
                "<input id=\"profile-mobile\" class=\"profile-inline-input\" name=\"mobile\" type=\"text\" maxlength=\"20\" value=\"" + esc(p.mobile()) + "\" placeholder=\"Not provided\"></label>" +
                "<label class=\"profile-info-row\" for=\"profile-address\"><span class=\"profile-row-label\">Permanent Address</span>" +
                "<input id=\"profile-address\" class=\"profile-inline-input\" name=\"address\" type=\"text\" maxlength=\"250\" value=\"" + esc(p.address()) + "\" placeholder=\"Not provided\"></label>" +
                "</div>" +
                "</article>" +

                "<article class=\"panel profile-alerts-panel\">" +
                "<div class=\"profile-section-label\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9\"/><path d=\"M10.3 21a1.94 1.94 0 0 0 3.4 0\"/></svg>" +
                "<span>Account Alerts &amp; Preferences</span>" +
                "</div>" +
                "<div class=\"profile-alerts-row\">" +
                "<div class=\"profile-alerts-checks\">" +
                "<label class=\"profile-check-item\"><input type=\"checkbox\" name=\"notifyTx\" value=\"true\"" + (p.notifyTransactions() ? " checked" : "") + "><span>Transaction alerts</span></label>" +
                "<label class=\"profile-check-item\"><input type=\"checkbox\" name=\"notifySec\" value=\"true\"" + (p.notifySecurity() ? " checked" : "") + "><span>Security alerts</span></label>" +
                "<label class=\"profile-check-item\"><input type=\"checkbox\" name=\"notifyUp\" value=\"true\"" + (p.notifyUpcoming() ? " checked" : "") + "><span>Upcoming payment alerts</span></label>" +
                "</div>" +
                "<button type=\"submit\" class=\"button profile-save-btn\" id=\"profile-save-btn\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z\"/><polyline points=\"17 21 17 13 7 13 7 21\"/><polyline points=\"7 3 7 8 15 8\"/></svg>" +
                "<span>Save Profile</span></button>" +
                "</div>" +
                "</article>" +
                "</form>" +

                "<div class=\"profile-col-right\">" +
                "<article class=\"panel profile-kyc-panel\">" +
                "<div class=\"profile-card-head\">" +
                "<div class=\"profile-card-title-group\">" +
                "<div class=\"profile-title-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg></div>" +
                "<h2>KYC &amp; Portfolio Summary</h2>" +
                "</div>" +
                "<span class=\"badge " + kycBadgeCls + " profile-kyc-badge\">" + esc(kycBadgeText) + "</span>" +
                "</div>" +

                "<div class=\"profile-kyc-banner\">" +
                "<div class=\"profile-kyc-banner-item\">" +
                "<span class=\"profile-kyc-banner-label\">Customer ID</span>" +
                "<strong class=\"profile-kyc-banner-val mono\">" + esc(cidDisplay) + "</strong>" +
                "</div>" +
                "<div class=\"profile-kyc-banner-divider\" aria-hidden=\"true\"></div>" +
                "<div class=\"profile-kyc-banner-item\">" +
                "<span class=\"profile-kyc-banner-label\">PAN / Identification</span>" +
                "<strong class=\"profile-kyc-banner-val mono\">" + esc(panDisplay) + "</strong>" +
                "</div>" +
                "</div>" +

                "<div class=\"profile-kyc-checklist\">" +
                "<div class=\"profile-kyc-check-row\"><span class=\"kyc-check-icon " + (aadhaarLinked ? "verified" : "unverified") + "\">" + (aadhaarLinked ? checkSvg : infoSvg) + "</span>" +
                "<span>Aadhaar e-KYC: <strong class=\"" + (aadhaarLinked ? "kyc-val-verified" : "muted") + "\">" + esc(aadhaarText) + "</strong></span></div>" +
                "<div class=\"profile-kyc-check-row\"><span class=\"kyc-check-icon " + (ckycRegistered ? "verified" : "unverified") + "\">" + (ckycRegistered ? checkSvg : infoSvg) + "</span>" +
                "<span>CKYC Identifier: <strong class=\"" + (ckycRegistered ? "kyc-val-verified" : "muted") + "\">" + esc(ckycText) + "</strong></span></div>" +
                "<div class=\"profile-kyc-check-row\"><span class=\"kyc-check-icon " + (mobileVerified ? "verified" : "unverified") + "\">" + (mobileVerified ? checkSvg : infoSvg) + "</span>" +
                "<span>Mobile Verification: <strong class=\"" + (mobileVerified ? "kyc-val-verified" : "muted") + "\">" + esc(mobileStatusText) + "</strong></span></div>" +
                "</div>" +

                "<div class=\"profile-account-overview\">" +
                "<div class=\"profile-section-label\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>" +
                "<span>Account Overview</span>" +
                "</div>" +
                "<div class=\"profile-overview-meta\">" +
                "<div class=\"profile-overview-line\">Active Bank Accounts: <strong>" + esc(accountsSummary) + "</strong> <span class=\"muted\">" + esc(accountsSubSummary) + "</span></div>" +
                "<div class=\"profile-overview-line profile-updated-line\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"12 6 12 12 16 14\"/></svg>" +
                "<span>Profile last updated: <strong>" + esc(fmtTime(p.updatedAt())) + "</strong></span></div>" +
                "</div>" +
                "<div class=\"profile-security-callout\">" +
                "<div class=\"profile-security-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg></div>" +
                "<div class=\"profile-security-copy\"><strong>Your account is secure with AVENOR BANK</strong>" +
                "<span>" + (hasPin ? "Transaction PIN is active · Role-based security &amp; audit logging enabled." : "Set a Transaction PIN in Safety Centre to strengthen transfer security.") + "</span></div>" +
                "</div>" +
                "</div>" +
                "</article>" +

                "<article class=\"panel profile-actions-panel\">" +
                "<div class=\"profile-section-label\">" +
                "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg>" +
                "<span>Quick Actions</span>" +
                "</div>" +
                "<div class=\"profile-quick-actions-grid\">" +
                "<a class=\"button secondary profile-quick-btn\" href=\"/safety-centre\"><svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg><span>Manage Password &amp; PIN</span></a>" +
                "<a class=\"button secondary profile-quick-btn\" href=\"/accounts\"><svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg><span>View Accounts</span></a>" +
                "</div>" +
                "</article>" +
                "</div>" +
                "</section>";
    }

    private static String accountOptions(List<BankAccount> accounts) {
        StringBuilder sb = new StringBuilder();
        for (BankAccount a : accounts) {
            sb.append("<option value=\"").append(a.accountNumber()).append("\">")
                    .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(moneyPlain(a.balance())).append(")</option>");
        }
        return sb.toString();
    }
}
