package com.example.bank.web;

import com.example.bank.BankingContext;
import com.example.bank.model.*;
import com.example.bank.service.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.example.bank.web.WebUi.*;

/** Server-rendered pages for core customer banking workflows and navigation hubs. */
public final class CustomerPages {
    private CustomerPages() { }

    public static String dashboard(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> accounts = ctx.banking().accounts(user);
        Map<TransactionType, BigDecimal> totals = ctx.banking().totalsByType(user);
        BigDecimal totalBalance = accounts.stream().filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal savingsTotal = accounts.stream().filter(a -> a.type() == AccountType.SAVINGS && a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal currentTotal = accounts.stream().filter(a -> a.type() == AccountType.CURRENT && a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance).reduce(BigDecimal.ZERO, BigDecimal::add);

        BankAccount savingsAcc = accounts.stream().filter(a -> a.type() == AccountType.SAVINGS).findFirst().orElse(null);
        BankAccount currentAcc = accounts.stream().filter(a -> a.type() == AccountType.CURRENT).findFirst().orElse(null);
        long activeCount = accounts.stream().filter(a -> a.status() == AccountStatus.ACTIVE).count();

        BigDecimal moneyReceived = totals.getOrDefault(TransactionType.DEPOSIT, BigDecimal.ZERO)
                .add(totals.getOrDefault(TransactionType.OPEN_ACCOUNT, BigDecimal.ZERO));
        BigDecimal moneySent = totals.getOrDefault(TransactionType.WITHDRAW, BigDecimal.ZERO)
                .add(totals.getOrDefault(TransactionType.TRANSFER, BigDecimal.ZERO));

        boolean customer = user.role() == Role.CUSTOMER;
        boolean hasPin = !customer || ctx.pins().hasPin(user);
        StringBuilder out = new StringBuilder();

        // SECTION 1: Welcome Header
        String displayName = ctx.auth().displayName(user);
        String name = (displayName == null || displayName.isBlank()) ? user.username() : displayName;
        int hour = java.time.LocalTime.now().getHour();
        String timeGreeting = hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";
        String dateFormatted = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy"));

        out.append("<section class=\"dashboard-welcome-banner\">")
                .append("<div class=\"welcome-text-col\">")
                .append("<div class=\"welcome-eyebrow\"><span class=\"live-beacon\"></span> AVENOR PREMIER BANKING · ").append(esc(dateFormatted)).append("</div>")
                .append("<h1>").append(esc(timeGreeting)).append(", ").append(esc(name)).append("</h1>")
                .append("<p class=\"welcome-sub\">Welcome to your AVENOR BANK financial dashboard. Here is your portfolio summary.</p>")
                .append("</div>")
                .append("<div class=\"welcome-actions-col\">")
                .append("<a href=\"/profile\" class=\"button secondary\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg> Profile</a>")
                .append("<a href=\"/notifications\" class=\"button secondary\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9\"/></svg> Notifications</a>")
                .append("</div></section>");

        if (!hasPin) {
            out.append("<div class=\"action-banner security-action-card\" role=\"region\" aria-label=\"Security Recommendation\">")
                    .append("<div class=\"action-banner-icon\"><svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"M12 8v4\"/><path d=\"M12 16h.01\"/></svg></div>")
                    .append("<div class=\"action-banner-text\"><span class=\"security-badge\">ACCOUNT SECURITY</span><strong>Transaction PIN Recommended:</strong> Configure your 4–6 digit security PIN to enable instant money transfers, bill payments, and deposit booking.</div>")
                    .append("<a href=\"/safety-centre\" class=\"button secondary action-banner-btn\">Set Up PIN Now →</a>")
                    .append("</div>");
        }

        // Open Account Dynamic CTA based on holdings (Requirement 2)
        String openAccountCta;
        String openAccountQuickTitle;
        String openAccountQuickSub;
        String openAccountQuickLink;
        boolean openAccountDisabled = false;

        if (accounts.isEmpty()) {
            openAccountCta = "<a class=\"button primary open-acct-cta\" href=\"/open-account\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.5\"><path d=\"M12 5v14M5 12h14\"/></svg> Open Your First Account</a>";
            openAccountQuickTitle = "Open Your First Account";
            openAccountQuickSub = "Savings or Current";
            openAccountQuickLink = "/open-account";
        } else if (savingsAcc != null && currentAcc == null) {
            openAccountCta = "<a class=\"button primary open-acct-cta\" href=\"/open-account?type=CURRENT\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.5\"><path d=\"M12 5v14M5 12h14\"/></svg> Open Current Account</a>";
            openAccountQuickTitle = "Open Current Account";
            openAccountQuickSub = "Zero minimum balance";
            openAccountQuickLink = "/open-account?type=CURRENT";
        } else if (currentAcc != null && savingsAcc == null) {
            openAccountCta = "<a class=\"button primary open-acct-cta\" href=\"/open-account?type=SAVINGS\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.5\"><path d=\"M12 5v14M5 12h14\"/></svg> Open Savings Account</a>";
            openAccountQuickTitle = "Open Savings Account";
            openAccountQuickSub = "Interest earning · Min ₹500";
            openAccountQuickLink = "/open-account?type=SAVINGS";
        } else {
            openAccountCta = "<span class=\"badge limit-badge\" style=\"display:inline-flex;align-items:center;gap:6px;padding:6px 14px;font-size:0.85rem;background:rgba(40,167,69,0.12);color:var(--success,#28a745);border:1px solid rgba(40,167,69,0.25);border-radius:20px;font-weight:600;\"><svg viewBox=\"0 0 24 24\" width=\"14\" height=\"14\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.5\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg> You have reached your account limit (2/2 accounts)</span>";
            openAccountQuickTitle = "Account Limit Reached";
            openAccountQuickSub = "Maximum 2/2 accounts opened";
            openAccountQuickLink = "/accounts";
            openAccountDisabled = true;
        }

        // SECTION 2: Financial Overview (4 KPI Cards - Available Balance removed; Total Balance = Sum of Active Accounts)
        out.append("<section class=\"panel kpi-hero-section\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">FINANCIAL OVERVIEW</p><h2>Portfolio &amp; Balance Summary</h2></div>")
                .append("<div class=\"inline-actions\">")
                .append(openAccountCta)
                .append("<a class=\"button secondary\" href=\"/statement\">View Statements</a>")
                .append("<a class=\"button secondary\" href=\"/send-money\">Send Money</a></div></div>")
                .append("<div class=\"kpi-grid four-col\">")
                .append(kpiCard("Total Balance", money(totalBalance), "Active Accounts Combined (" + activeCount + ")", "kpi-balance", "balance"))
                .append(kpiCard("Savings Account", (savingsAcc != null ? money(savingsAcc.balance()) : "Not Opened"),
                        (savingsAcc != null ? "A/C: " + savingsAcc.accountNumber() + " · " + savingsAcc.status() : "Eligible to open (Min ₹500)"), "kpi-savings", "savings"))
                .append(kpiCard("Current Account", (currentAcc != null ? money(currentAcc.balance()) : "Not Opened"),
                        (currentAcc != null ? "A/C: " + currentAcc.accountNumber() + " · " + currentAcc.status() : "Eligible to open (Zero Min)"), "kpi-current", "current"))
                .append(kpiCard("Accounts Limit", "<span class=\"kpi-count\">" + accounts.size() + " / 2</span>",
                        (accounts.size() >= 2 ? "Maximum 2/2 accounts reached" : "1 of 2 accounts used"), "kpi-accounts", "accounts"))
                .append("</div></section>");

        // SECTION 3: Quick Actions (Prominent shortcuts)
        out.append("<section class=\"panel quick-actions-panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">QUICK ACTIONS</p><h2>Frequent Banking Shortcuts</h2></div>")
                .append("<a class=\"text-link\" href=\"/services\">All Services →</a></div>")
                .append("<div class=\"quick-action-strip\">");
        if (openAccountDisabled) {
            out.append("<div class=\"quick-action-card disabled\" style=\"opacity:0.65;cursor:not-allowed;\"><div class=\"quick-action-icon\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg></div><div class=\"quick-action-text\"><strong>Account Limit (2/2)</strong><small>Maximum accounts opened</small></div></div>");
        } else {
            out.append(quickActionCard(openAccountQuickLink, "open-account", openAccountQuickTitle, openAccountQuickSub));
        }
        out.append(quickActionCard("/deposit", "deposit", "Deposit Money", "Instant credit"))
                .append(quickActionCard("/withdraw", "withdraw", "Withdraw Money", "Fast cash withdrawal"))
                .append(quickActionCard("/send-money", "send-money", "Send Money", "PIN-verified transfer"))
                .append(quickActionCard("/statement", "statement", "View Statements", "Download PDF / Excel"))
                .append("</div></section>");

        // Savings & Current Accounts Split
        out.append("<section id=\"accounts\" class=\"grid two\">")
                .append("<article class=\"panel account-overview-card\"><div class=\"section-head\"><div><p class=\"eyebrow\">SAVINGS PORTFOLIO</p><h2>Savings Account</h2></div>")
                .append("<span class=\"badge success\">Min ₹500.00</span></div>")
                .append("<p class=\"big-metric\">").append(savingsAcc != null ? money(savingsAcc.balance()) : "₹0.00").append("</p>")
                .append(savingsAcc != null ? accountMiniList(List.of(savingsAcc)) : "<p class=\"muted\" style=\"margin-top:10px\">No savings account yet. <a href=\"/open-account?type=SAVINGS\" class=\"button secondary\" style=\"margin-top:8px;display:inline-block\">+ Open Savings Account →</a></p>")
                .append("</article>")
                .append("<article class=\"panel account-overview-card\"><div class=\"section-head\"><div><p class=\"eyebrow\">CURRENT PORTFOLIO</p><h2>Current Account</h2></div>")
                .append("<span class=\"badge neutral\">Zero Minimum</span></div>")
                .append("<p class=\"big-metric\">").append(currentAcc != null ? money(currentAcc.balance()) : "₹0.00").append("</p>")
                .append(currentAcc != null ? accountMiniList(List.of(currentAcc)) : "<p class=\"muted\" style=\"margin-top:10px\">No current account yet. <a href=\"/open-account?type=CURRENT\" class=\"button secondary\" style=\"margin-top:8px;display:inline-block\">+ Open Current Account →</a></p>")
                .append("</article></section>");

        // Additional Services Directory Link
        out.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ESSENTIAL PRODUCTS</p><h2>Banking &amp; Wealth Solutions</h2></div>")
                .append("<a class=\"text-link\" href=\"/services\">Explore All 20+ Services →</a></div>")
                .append("<div class=\"quick-grid\">")
                .append(quickTile("/fd-rd", "📈", "FD / RD", "Fixed & recurring deposits"))
                .append(quickTile("/my-money", "📊", "My Money", "Income & spend analytics"))
                .append(quickTile("/credit-cards", "💳", "Credit Cards", "Cards, billing & limits"))
                .append(quickTile("/loans", "🏠", "Loans", "EMI & loan applications"))
                .append(quickTile("/insurance", "🛡️", "Insurance", "Life, health & vehicle"))
                .append(quickTile("/bill-pay", "🧾", "Bill Pay & Recharge", "Utilities, mobile & DTH"))
                .append(quickTile("/cards-forex", "🌍", "Debit Card & Forex", "Card controls & FX"))
                .append(quickTile("/upi", "📱", "BHIM UPI", "Internal UPI simulator"))
                .append(quickTile("/mutual-funds", "📉", "Mutual Funds", "Funds & SIP portfolio"))
                .append(quickTile("/tax-reports", "📑", "Tax & Reports", "Interest & statements"))
                .append(quickTile("/safety-centre", "🔒", "Safety Centre", "PIN, password & audit"))
                .append(quickTile("/support", "💬", "Customer Support", "Help desk & tickets"))
                .append("</div></section>");

        // SECTION 4: Recent Transactions + SECTION 5: Upcoming Payments
        List<TransactionRecord> recent = ctx.banking().statementPage(null, null, null, null, 0, 6, user).transactions();
        List<AppNotification> notifs = ctx.notifications().list(user, false, 4);
        List<DepositSchemeService.RecurringDeposit> rds = ctx.deposits().listRds(user).stream()
                .filter(r -> "ACTIVE".equals(r.status())).toList();
        List<LoanService.LoanRecord> activeLoans = ctx.loans().listLoans(user).stream()
                .filter(l -> "APPROVED".equals(l.status())).toList();
        List<CreditCardService.CreditCard> activeCards = ctx.creditCards().listCards(user).stream()
                .filter(c -> c.outstandingBalance().compareTo(BigDecimal.ZERO) > 0).toList();

        out.append("<section class=\"grid two\">")
                .append("<article class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">RECENT ACTIVITY</p><h2>Recent Transactions</h2></div>")
                .append("<a class=\"text-link\" href=\"/transactions\">View All →</a></div>");
        if (recent.isEmpty()) {
            out.append("<div class=\"empty-state-card\"><p class=\"empty-title\">No transactions recorded yet</p><p class=\"muted\">Make a deposit or transfer to see your live activity.</p><a href=\"/deposit\" class=\"button secondary\">Deposit Funds</a></div>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Details</th><th>Date</th><th>Type</th><th>Amount</th><th>Status</th></tr></thead><tbody>");
            for (TransactionRecord tx : recent) {
                String cls = tx.status() == TransactionStatus.FAILED ? "debit"
                        : (tx.type() == TransactionType.DEPOSIT || tx.type() == TransactionType.OPEN_ACCOUNT ? "credit" : "debit");
                String sign = (tx.type() == TransactionType.DEPOSIT || tx.type() == TransactionType.OPEN_ACCOUNT) ? "+ " : "- ";
                out.append("<tr><td><a href=\"/transaction?id=").append(esc(tx.id())).append("\"><strong>")
                        .append(esc(tx.id().substring(0, Math.min(8, tx.id().length())))).append("…</strong></a><br><small class=\"muted\">")
                        .append(tx.sourceAccount() != null && tx.destinationAccount() != null ? tx.sourceAccount() + " → " + tx.destinationAccount() : "Account Activity")
                        .append("</small></td>")
                        .append("<td>").append(fmtTime(tx.createdAt())).append("</td>")
                        .append("<td><span class=\"badge neutral\">").append(tx.type()).append("</span></td>")
                        .append("<td class=\"").append(cls).append("\"><strong>").append(tx.status() == TransactionStatus.SUCCESS ? sign : "").append(money(tx.amount())).append("</strong></td>")
                        .append("<td><span class=\"badge ").append(tx.status() == TransactionStatus.SUCCESS ? "success" : "failed").append("\">")
                        .append(tx.status()).append("</span></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</article>");

        // SECTION 5: Upcoming Payments & Alerts
        out.append("<article class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">OBLIGATIONS &amp; ALERTS</p><h2>Upcoming Payments</h2></div>")
                .append("<a class=\"text-link\" href=\"/notifications\">All Alerts →</a></div>");
        if (rds.isEmpty() && activeLoans.isEmpty() && activeCards.isEmpty()) {
            out.append("<div class=\"empty-state-card mini\"><div class=\"empty-state-icon\">")
                    .append("<svg viewBox=\"0 0 24 24\" width=\"28\" height=\"28\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M22 11.08V12a10 10 0 1 1-5.93-9.14\"/><polyline points=\"22 4 12 14.01 9 11.01\"/></svg>")
                    .append("</div><p class=\"empty-title\">All Payments Up to Date</p>")
                    .append("<p class=\"muted\">No pending recurring deposit installments, loan EMIs, or card dues scheduled.</p></div>");
        } else {
            out.append("<ul class=\"clean-list upcoming-list\">");
            for (var rd : rds) {
                out.append("<li><div class=\"upcoming-item\"><span class=\"upcoming-badge rd-badge\">RD</span><div><strong>Recurring Deposit Due</strong> · ").append(money(rd.monthlyInstallment()))
                        .append("<div class=\"muted\"><small>Due date: ").append(rd.nextDueDate()).append("</small></div></div></div><a href=\"/fd-rd\" class=\"button secondary btn-xs\">Pay</a></li>");
            }
            for (var loan : activeLoans) {
                out.append("<li><div class=\"upcoming-item\"><span class=\"upcoming-badge loan-badge\">LOAN</span><div><strong>").append(loan.loanType()).append(" EMI</strong> · ").append(money(loan.emiAmount()))
                        .append("<div class=\"muted\"><small>Active Loan ID: ").append(loan.id().substring(0, 8)).append("…</small></div></div></div><a href=\"/loans\" class=\"button secondary btn-xs\">Pay EMI</a></li>");
            }
            for (var card : activeCards) {
                out.append("<li><div class=\"upcoming-item\"><span class=\"upcoming-badge card-badge\">CARD</span><div><strong>Card ").append(esc(card.maskedNumber())).append("</strong> · Min due ")
                        .append(money(card.minimumDue())).append("<div class=\"muted\"><small>Due by ").append(card.dueDate()).append("</small></div></div></div><a href=\"/credit-cards\" class=\"button secondary btn-xs\">Pay</a></li>");
            }
            out.append("</ul>");
        }
        out.append("<h3 style=\"margin-top:20px\">Recent Security &amp; Activity Alerts</h3>");
        if (notifs.isEmpty()) {
            out.append("<p class=\"muted\">You are completely up to date. No unread alerts.</p>");
        } else {
            out.append("<ul class=\"clean-list notifs-list\">");
            for (AppNotification n : notifs) {
                out.append("<li><span class=\"badge ").append(n.read() ? "neutral" : "amber").append("\">")
                        .append(esc(n.category())).append("</span> <strong>").append(esc(n.title())).append("</strong> — ")
                        .append(esc(n.message())).append("</li>");
            }
            out.append("</ul>");
        }
        out.append("</article></section>");

        // SECTION 6: Financial Analytics Canvas
        out.append("<section id=\"analytics\" class=\"panel analytics-panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">FINANCIAL INTELLIGENCE</p><h2>Monthly Income &amp; Expenditure Analysis</h2></div>")
                .append("<label class=\"range-select-lbl\">Analysis Range <select id=\"analytics-days\"><option value=\"7\">Last 7 days</option><option value=\"30\" selected>Last 30 days</option><option value=\"90\">Last 90 days</option></select></label></div>")
                .append("<p id=\"analytics-summary\" class=\"muted skeleton-loading\" aria-busy=\"true\">Computing verified financial inflow and outflow statistics…</p>")
                .append("<canvas id=\"activity-chart\" class=\"canvas-loading\" aria-label=\"Daily deposit, withdrawal, and transfer breakdown\" role=\"img\"></canvas>")
                .append("<div id=\"account-statistics\" class=\"stat-grid\" aria-busy=\"true\"><span class=\"skeleton-tile\"></span><span class=\"skeleton-tile\"></span><span class=\"skeleton-tile\"></span></div>")
                .append("<p id=\"chart-tooltip\" class=\"chart-tooltip\" aria-live=\"polite\"></p>")
                .append("</section>");
        return out.toString();
    }

    public static String servicesDirectory(UserPrincipal user) {
        StringBuilder out = new StringBuilder();
        out.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">SERVICES DIRECTORY</p><h2>All Banking Modules</h2></div>")
                .append("<input id=\"service-search\" type=\"search\" placeholder=\"Search services (e.g., UPI, Loan, PIN, Tax)...\" aria-label=\"Search services\" style=\"max-width:320px\"></div>")
                .append("<div class=\"quick-grid\" id=\"services-grid\">");
        String[][] items = {
                {"/accounts", "🏦", "My Accounts", "View balances, statements, details, and close accounts."},
                {"/open-account", "➕", "Open Account", "Create Savings or Current account with Transaction PIN."},
                {"/send-money", "💸", "Send Money", "PIN-verified internal transfers with beneficiary lookup."},
                {"/deposit", "⬇️", "Deposit Money", "Credit funds into an active account with receipt."},
                {"/withdraw", "⬆️", "Withdraw Money", "Withdraw funds subject to minimum balance rules."},
                {"/transactions", "🔍", "Transaction Search", "Multi-filter search, sort, pagination, and exports."},
                {"/statement", "📄", "Statements", "Account statements with running balances and PDF/CSV/XLSX."},
                {"/beneficiaries", "👥", "Beneficiaries", "Save, verify, edit, and manage transfer recipients."},
                {"/fd-rd", "📈", "FD / RD", "Fixed and Recurring Deposits with demonstration rates."},
                {"/my-money", "📊", "My Money", "Income vs expenditure, spending breakdown, and cashflow."},
                {"/credit-cards", "💳", "Credit Cards", "Apply, spend, pay bills, and manage card limits."},
                {"/loans", "🏠", "Loans", "Personal, Home, Education, Vehicle loans & EMI calculator."},
                {"/insurance", "🛡️", "Insurance", "Simulated Life, Health, Vehicle, and Travel policies."},
                {"/safety-centre", "🔒", "Safety Centre", "Password, Transaction PIN, audit logs & account freeze."},
                {"/bill-pay", "🧾", "Bill Pay & Recharge", "Pay electricity, water, gas, mobile, DTH & broadband."},
                {"/cards-forex", "🌍", "Debit Card & Forex", "Debit card limits/toggles and currency converter."},
                {"/upi", "📱", "BHIM UPI Simulator", "Create @simbank UPI ID, QR code, pay & collect."},
                {"/mutual-funds", "📉", "Mutual Funds & SIP", "Simulated equity/debt/hybrid funds, NAV & SIP."},
                {"/tax-reports", "📑", "Tax & Reports", "Annual interest estimates and downloadable reports."},
                {"/notifications", "🔔", "Notifications", "Transaction, security, and upcoming payment alerts."},
                {"/profile", "👤", "My Profile", "Personal details, email, mobile, and alert preferences."},
                {"/support", "💬", "Customer Support", "Submit support tickets or report suspicious activity."}
        };
        for (String[] item : items) {
            out.append("<a class=\"quick-tile service-item\" href=\"").append(item[0]).append("\" data-service-text=\"")
                    .append(esc((item[2] + " " + item[3]).toLowerCase())).append("\">")
                    .append("<span class=\"q-icon\" aria-hidden=\"true\">").append(item[1]).append("</span>")
                    .append("<strong>").append(esc(item[2])).append("</strong>")
                    .append("<small>").append(esc(item[3])).append("</small></a>");
        }
        if (user.role() == Role.ADMIN) {
            String[][] adminItems = {
                    {"/admin", "🛡️", "Admin Dashboard", "System KPIs, live monitor, and fraud overview."},
                    {"/admin/customers", "🧑‍💼", "Customer Management", "Search customers and freeze/unfreeze accounts."},
                    {"/admin/approvals", "✅", "Approvals Queue", "Approve or reject Loans, Credit Cards & Insurance."},
                    {"/reports", "📈", "Activity Reports", "Daily/monthly transaction and fraud alert exports."},
                    {"/reconciliation", "⚖️", "Ledger Reconciliation", "Verify double-entry ledger balance parity."},
                    {"/admin/audit", "📜", "Audit & Settings", "Security audit logs, demo rates, FX & billers."}
            };
            for (String[] item : adminItems) {
                out.append("<a class=\"quick-tile service-item\" href=\"").append(item[0]).append("\" data-service-text=\"")
                        .append(esc((item[2] + " " + item[3]).toLowerCase())).append("\">")
                        .append("<span class=\"q-icon\" aria-hidden=\"true\">").append(item[1]).append("</span>")
                        .append("<strong>").append(esc(item[2])).append("</strong>")
                        .append("<small>").append(esc(item[3])).append("</small></a>");
            }
        }
        out.append("</div></section>");
        return out.toString();
    }

    public static String applyNowHub() {
        return "<section class=\"panel\"><p class=\"eyebrow\">APPLY NOW</p><h2>Open Accounts &amp; Apply for Products</h2>" +
                "<div class=\"quick-grid\">" +
                quickTile("/open-account?type=SAVINGS", "🏦", "Savings Account", "Min balance ₹500.00") +
                quickTile("/open-account?type=CURRENT", "🏢", "Current Account", "Zero minimum balance") +
                quickTile("/fd-rd", "📈", "Fixed Deposit", "Lock funds at demo rates") +
                quickTile("/fd-rd#rd", "🗓️", "Recurring Deposit", "Monthly savings plan") +
                quickTile("/loans", "🏠", "Loans", "Personal, Home, Edu, Auto") +
                quickTile("/credit-cards", "💳", "Credit Cards", "Classic, Gold & Platinum") +
                quickTile("/insurance", "🛡️", "Insurance", "Life, Health, Vehicle, Travel") +
                "</div></section>";
    }

    public static String payHub() {
        return "<section class=\"panel\"><p class=\"eyebrow\">PAYMENTS HUB</p><h2>Pay, Transfer &amp; Move Money</h2>" +
                "<div class=\"quick-grid\">" +
                quickTile("/send-money", "💸", "Send Money", "Account-to-account with PIN") +
                quickTile("/upi", "📱", "BHIM UPI", "Pay or request via @simbank") +
                quickTile("/bill-pay", "🧾", "Bill Payments", "Electricity, Mobile, DTH & more") +
                quickTile("/deposit", "⬇️", "Deposit Money", "Add funds to your account") +
                quickTile("/withdraw", "⬆️", "Withdraw Money", "Withdraw from active account") +
                "</div></section>";
    }

    public static String accountsPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> accounts = ctx.banking().accounts(user);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ACCOUNTS</p><h2>My Bank Accounts</h2></div>")
                .append("<a class=\"button\" href=\"/open-account\">+ Open New Account</a></div>");
        if (accounts.isEmpty()) {
            out.append("<p class=\"muted\">You do not have any accounts yet. Open a Savings or Current account to get started.</p>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Account No</th><th>Owner</th><th>Type</th><th>Status</th><th>Balance</th><th>Min Balance</th><th>Actions</th></tr></thead><tbody>");
            for (BankAccount a : accounts) {
                String badge = a.status() == AccountStatus.ACTIVE ? "success"
                        : a.status() == AccountStatus.FROZEN ? "amber" : "failed";
                out.append("<tr><td><a href=\"/account?number=").append(a.accountNumber()).append("\"><strong>")
                        .append(a.accountNumber()).append("</strong></a></td>")
                        .append("<td>").append(esc(a.ownerUsername())).append("</td>")
                        .append("<td>").append(a.type()).append("</td>")
                        .append("<td><span class=\"badge ").append(badge).append("\">").append(a.status()).append("</span></td>")
                        .append("<td class=\"credit\">").append(money(a.balance())).append("</td>")
                        .append("<td>").append(money(a.minimumBalance())).append("</td>")
                        .append("<td class=\"inline-actions\">")
                        .append("<a class=\"button secondary\" href=\"/account?number=").append(a.accountNumber()).append("\">Details</a>")
                        .append("<a class=\"button secondary\" href=\"/statement?account=").append(a.accountNumber()).append("\">Statement</a>");
                if (a.status() != AccountStatus.CLOSED && a.balance().compareTo(BigDecimal.ZERO) == 0) {
                    out.append("<form method=\"post\" action=\"/accounts/close\" style=\"display:inline\">")
                            .append(csrf(csrf)).append("<input type=\"hidden\" name=\"account\" value=\"").append(a.accountNumber()).append("\">")
                            .append("<button class=\"button debit\">Close</button></form>");
                }
                out.append("</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String openAccountPage(BankingContext ctx, UserPrincipal user, String csrf, String preselectedType) {
        boolean customer = user.role() == Role.CUSTOMER;
        boolean hasPin = !customer || ctx.pins().hasPin(user);

        List<BankAccount> myAccounts = customer ? ctx.banking().accounts(user) : List.of();
        boolean hasSavings = myAccounts.stream().anyMatch(a -> a.type() == AccountType.SAVINGS);
        boolean hasCurrent = myAccounts.stream().anyMatch(a -> a.type() == AccountType.CURRENT);

        String customerId = user.customerId();
        if (customerId == null || customerId.isBlank()) {
            try (var conn = ctx.database().connection()) {
                customerId = new com.example.bank.dao.UserDao().customerId(conn, user.username());
            } catch (Exception ignore) {}
        }
        if (customerId == null) customerId = "AVN-CUSTOMER";

        StringBuilder out = new StringBuilder();

        // 1. Both accounts already exist (2/2 maximum limit)
        if (customer && hasSavings && hasCurrent) {
            out.append("<section class=\"panel limit-reached-panel\">")
                    .append("<div class=\"section-head\"><div>")
                    .append("<p class=\"eyebrow\">ACCOUNT CAPACITY LIMIT REACHED</p>")
                    .append("<h2>Maximum Allowed Accounts (2 / 2)</h2></div>")
                    .append("<span class=\"badge neutral\">Limit Reached</span></div>")
                    .append("<div class=\"alert\" style=\"background: var(--royal-blue-soft); border-color: var(--royal-blue); color: var(--navy); margin-bottom: 20px;\">")
                    .append("<strong>Regulatory Limit Enforced:</strong> Under AVENOR BANK's account policy, each customer is entitled to a maximum of <strong>TWO bank accounts</strong> (one Savings Account and one Current Account). Both accounts are already active under your Customer ID <strong>").append(esc(customerId)).append("</strong>.")
                    .append("</div>")
                    .append("<div class=\"grid two\" style=\"margin-bottom: 24px;\">");
            for (BankAccount a : myAccounts) {
                out.append("<div class=\"panel\" style=\"background: var(--panel-subtle); border-radius: var(--radius-md); padding: 18px;\">")
                        .append("<div style=\"display:flex; justify-content:space-between; align-items:center; margin-bottom:10px;\">")
                        .append("<strong style=\"font-size:1.05rem;\">").append(a.type()).append(" Account</strong>")
                        .append("<span class=\"badge success\">").append(a.status()).append("</span></div>")
                        .append("<p class=\"muted\" style=\"margin-bottom:6px;\">Account No: <span class=\"mono\">").append(a.accountNumber()).append("</span></p>")
                        .append("<p class=\"muted\" style=\"margin-bottom:12px;\">Customer ID: <span class=\"mono\">").append(esc(customerId)).append("</span></p>")
                        .append("<p class=\"money\" style=\"font-size:1.45rem; font-weight:800; color:var(--royal-blue); margin-bottom:0;\">").append(money(a.balance())).append("</p>")
                        .append("</div>");
            }
            out.append("</div>")
                    .append("<div style=\"display:flex; gap:12px;\">")
                    .append("<a href=\"/accounts\" class=\"button\">View All Accounts</a>")
                    .append("<a href=\"/dashboard\" class=\"button secondary\">Return to Dashboard</a>")
                    .append("</div></section>");
            return out.toString();
        }

        // 2. Customer has 1 account: determine the eligible account type
        String selected;
        String noticeMessage = "";
        if (customer && hasSavings) {
            selected = "CURRENT";
            noticeMessage = "You already hold an active Savings Account. Under AVENOR BANK's two-account policy, you are eligible to open your one Current Account.";
        } else if (customer && hasCurrent) {
            selected = "SAVINGS";
            noticeMessage = "You already hold an active Current Account. Under AVENOR BANK's two-account policy, you are eligible to open your one Savings Account.";
        } else {
            selected = "CURRENT".equalsIgnoreCase(preselectedType) ? "CURRENT" : "SAVINGS";
        }

        out.append("<section class=\"panel\"><p class=\"eyebrow\">ACCOUNT OPENING</p><h2>Open a New Account</h2>");
        if (!noticeMessage.isEmpty()) {
            out.append("<div class=\"alert\" style=\"background: var(--royal-blue-soft); border-color: #B8CBDD; color: var(--navy); margin-bottom: 20px;\">")
                    .append("ℹ️ ").append(esc(noticeMessage))
                    .append("</div>");
        }
        out.append("<p class=\"muted\">Savings accounts require at least ₹500.00 opening deposit; Current accounts allow ₹0.00. ")
                .append(!customer ? "Choose an account type and opening deposit." : hasPin ? "Your existing Transaction PIN will be used." : "Create your 4–6 digit Transaction PIN below.")
                .append("</p><form method=\"post\" action=\"/accounts\" class=\"form-grid\" data-once>")
                .append(csrf(csrf));
        if (user.role() == Role.ADMIN) {
            out.append("<label>Customer Username<input name=\"owner\" type=\"text\" required maxlength=\"64\" placeholder=\"e.g. demo\"></label>");
        }
        out.append("<label>Account Type<select name=\"type\" required>");
        if (!customer || (!hasSavings && !hasCurrent)) {
            out.append("<option value=\"SAVINGS\"").append("SAVINGS".equals(selected) ? " selected" : "").append(">Savings Account (Min ₹500.00)</option>")
                    .append("<option value=\"CURRENT\"").append("CURRENT".equals(selected) ? " selected" : "").append(">Current Account (Zero Min)</option>");
        } else if (!hasSavings) {
            out.append("<option value=\"SAVINGS\" selected>Savings Account (Min ₹500.00 opening deposit)</option>");
        } else {
            out.append("<option value=\"CURRENT\" selected>Current Account (Zero Min opening deposit)</option>");
        }
        out.append("</select></label>")
                .append("<label>Initial Deposit (₹)<input name=\"opening\" type=\"number\" min=\"0\" step=\"0.01\" value=\"")
                .append("SAVINGS".equals(selected) ? "500.00" : "0.00").append("\" required></label>");
        if (customer && !hasPin) {
            out.append("<label>Create Transaction PIN (4–6 digits)<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" required></label>")
                    .append("<label>Confirm Transaction PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" required></label>");
        }
        out.append("<div><button class=\"button\">Open Account</button></div></form></section>");
        return out.toString();
    }

    public static String sendMoneyPage(BankingContext ctx, UserPrincipal user, String csrf, String prefillTo) {
        List<BankAccount> activeAccounts = ctx.banking().accounts(user).stream()
                .filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<Beneficiary> beneficiaries = ctx.beneficiaries().list(user, null);
        boolean hasPin = ctx.pins().hasPin(user);
        List<TransactionRecord> transfers = ctx.banking().statementPage(null, null, null, null, 0, 10, user).transactions()
                .stream().filter(t -> t.type() == TransactionType.TRANSFER).toList();

        StringBuilder out = new StringBuilder();
        if (!hasPin) {
            out.append("<div class=\"action-banner security-action-card\" style=\"margin-bottom:20px;\"><div class=\"action-banner-icon\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"M12 8v4\"/><path d=\"M12 16h.01\"/></svg></div><div class=\"action-banner-text\"><strong>First Transaction Notice:</strong> Set your 6-digit Transaction PIN below to authorize this transfer and future transactions.</div></div>");
        }
        out.append("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">MONEY TRANSFER</p><h2>Send Money</h2>")
                .append("<form method=\"post\" action=\"/transfer\" class=\"form-grid\" data-confirm-transfer data-once>")
                .append(csrf(csrf)).append(keyField())
                .append("<label>From Account<select name=\"source\" required>");
        for (BankAccount a : activeAccounts) {
            out.append("<option value=\"").append(a.accountNumber()).append("\">")
                    .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(moneyPlain(a.balance())).append(")</option>");
        }
        out.append("</select></label>");
        out.append("<label>Select Saved Beneficiary<select id=\"beneficiary-picker\">")
                .append("<option value=\"\">— Enter account number manually —</option>");
        for (Beneficiary b : beneficiaries) {
            out.append("<option value=\"").append(b.accountNumber()).append("\">")
                    .append(esc(b.nickname())).append(" (").append(esc(b.recipientName())).append(" · ").append(b.accountNumber()).append(")</option>");
        }
        out.append("</select></label>");
        out.append("<label>Recipient Account Number<div class=\"inline-actions\">")
                .append("<input id=\"transfer-dest\" name=\"destination\" type=\"number\" required value=\"").append(esc(prefillTo == null ? "" : prefillTo)).append("\">")
                .append("<button type=\"button\" id=\"verify-recipient-btn\" class=\"button secondary\">Verify</button></div>")
                .append("<small id=\"recipient-verify-status\" class=\"muted\"></small></label>");
        out.append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" required></label>")
                .append("<label>Description / Remarks<input name=\"description\" type=\"text\" maxlength=\"120\" placeholder=\"e.g., Rent, Invoice #42\"></label>");

        if (hasPin) {
            out.append("<label>Transaction PIN (6 digits)<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" placeholder=\"Enter 6-digit PIN\" required autocomplete=\"one-time-code\"></label>");
        } else {
            out.append("<div class=\"card\" style=\"border:1px dashed var(--royal-blue, #1a4f9c); padding:16px; border-radius:10px; margin-top:8px; background:rgba(26,79,156,0.04);\">")
                    .append("<p class=\"eyebrow\" style=\"color:var(--royal-blue, #1a4f9c); margin-bottom:4px;\">FIRST TRANSACTION · TRANSACTION PIN SETUP</p>")
                    .append("<p style=\"margin:0 0 12px; font-size:0.9rem; color:var(--muted, #666);\">Choose a 6-digit PIN to authorize this transfer and future transactions.</p>")
                    .append("<div class=\"grid two\">")
                    .append("<label>Create 6-Digit PIN<input name=\"createPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Choose 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("<label>Confirm 6-Digit PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Confirm 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("</div></div>");
        }

        out.append("<div><button class=\"button\">Review &amp; Send Money</button></div></form></article>");

        out.append("<article class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">RECENT TRANSFERS</p><h2>Transfer History</h2></div>")
                .append("<a class=\"text-link\" href=\"/beneficiaries\">Manage Beneficiaries →</a></div>");
        if (transfers.isEmpty()) {
            out.append("<p class=\"muted\">No transfers yet.</p>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>From → To</th><th>Amount</th><th>Status</th><th>Receipt</th></tr></thead><tbody>");
            for (TransactionRecord tx : transfers) {
                out.append("<tr><td>").append(tx.sourceAccount()).append(" → ").append(tx.destinationAccount()).append("</td>")
                        .append("<td>").append(money(tx.amount())).append("</td>")
                        .append("<td><span class=\"badge ").append(tx.status() == TransactionStatus.SUCCESS ? "success" : "failed").append("\">")
                        .append(tx.status()).append("</span></td>")
                        .append("<td><a href=\"/transaction?id=").append(esc(tx.id())).append("\">View</a></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</article></section>");
        return out.toString();
    }

    public static String depositPage(BankingContext ctx, UserPrincipal user, String csrf) {
        return depositPage(ctx, user, csrf, null);
    }

    public static String depositPage(BankingContext ctx, UserPrincipal user, String csrf, String prefillAccount) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        boolean hasPin = user.role() != Role.CUSTOMER || ctx.pins().hasPin(user);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><p class=\"eyebrow\">CASH / EXTERNAL DEPOSIT</p><h2>Deposit Money</h2>")
                .append("<p class=\"muted\">Per-transaction limit: ").append(moneyPlain(ctx.banking().transactionLimits().maximumPerTransaction()))
                .append(" · Daily limit: ").append(moneyPlain(ctx.banking().transactionLimits().maximumPerDay())).append("</p>")
                .append("<form method=\"post\" action=\"/deposit\" class=\"form-grid\" data-confirm-deposit data-once>")
                .append(csrf(csrf)).append(keyField())
                .append("<label>Destination Account<select name=\"account\" required>");
        for (BankAccount a : active) {
            boolean isSelected = prefillAccount != null && prefillAccount.equals(String.valueOf(a.accountNumber()));
            out.append("<option value=\"").append(a.accountNumber()).append("\"").append(isSelected ? " selected" : "").append(">")
                    .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(moneyPlain(a.balance())).append(")</option>");
        }
        out.append("</select></label>")
                .append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" required></label>")
                .append("<label>Description<input name=\"description\" type=\"text\" maxlength=\"120\" placeholder=\"e.g., Cash deposit, Salary\"></label>");

        if (hasPin) {
            out.append("<label>6-Digit Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required autocomplete=\"one-time-code\" placeholder=\"Enter 6-digit PIN\"></label>");
        } else {
            out.append("<div class=\"card\" style=\"border:1px dashed var(--royal-blue, #1a4f9c); padding:16px; border-radius:10px; margin-top:8px; background:rgba(26,79,156,0.04);\">")
                    .append("<p class=\"eyebrow\" style=\"color:var(--royal-blue, #1a4f9c); margin-bottom:4px;\">FIRST TRANSACTION · TRANSACTION PIN SETUP</p>")
                    .append("<p style=\"margin:0 0 12px; font-size:0.9rem; color:var(--muted, #666);\">You haven't set a Transaction PIN yet. Please choose a secure 6-digit PIN to authorize this deposit and future transactions.</p>")
                    .append("<div class=\"grid two\">")
                    .append("<label>Create 6-Digit PIN<input name=\"createPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Choose 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("<label>Confirm 6-Digit PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Confirm 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("</div></div>");
        }

        out.append("<div><button class=\"button credit\">Confirm Deposit</button></div></form></section>");
        return out.toString();
    }

    public static String withdrawPage(BankingContext ctx, UserPrincipal user, String csrf) {
        return withdrawPage(ctx, user, csrf, null);
    }

    public static String withdrawPage(BankingContext ctx, UserPrincipal user, String csrf, String prefillAccount) {
        List<BankAccount> active = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        boolean hasPin = user.role() != Role.CUSTOMER || ctx.pins().hasPin(user);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><p class=\"eyebrow\">WITHDRAWAL</p><h2>Withdraw Money</h2>")
                .append("<p class=\"muted\">Savings accounts retain a minimum balance of ₹500.00; Current accounts can reach ₹0.00.</p>")
                .append("<form method=\"post\" action=\"/withdraw\" class=\"form-grid\" data-confirm-withdraw data-once>")
                .append(csrf(csrf)).append(keyField())
                .append("<label>Source Account<select name=\"account\" required>");
        for (BankAccount a : active) {
            boolean isSelected = prefillAccount != null && prefillAccount.equals(String.valueOf(a.accountNumber()));
            out.append("<option value=\"").append(a.accountNumber()).append("\"").append(isSelected ? " selected" : "").append(">")
                    .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(moneyPlain(a.balance())).append(")</option>");
        }
        out.append("</select></label>")
                .append("<label>Amount (₹)<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" required></label>")
                .append("<label>Description<input name=\"description\" type=\"text\" maxlength=\"120\" placeholder=\"e.g., ATM withdrawal\"></label>");

        if (hasPin) {
            out.append("<label>6-Digit Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required autocomplete=\"one-time-code\" placeholder=\"Enter 6-digit PIN\"></label>");
        } else {
            out.append("<div class=\"card\" style=\"border:1px dashed var(--royal-blue, #1a4f9c); padding:16px; border-radius:10px; margin-top:8px; background:rgba(26,79,156,0.04);\">")
                    .append("<p class=\"eyebrow\" style=\"color:var(--royal-blue, #1a4f9c); margin-bottom:4px;\">FIRST TRANSACTION · TRANSACTION PIN SETUP</p>")
                    .append("<p style=\"margin:0 0 12px; font-size:0.9rem; color:var(--muted, #666);\">You haven't set a Transaction PIN yet. Please choose a secure 6-digit PIN to authorize this withdrawal and future transactions.</p>")
                    .append("<div class=\"grid two\">")
                    .append("<label>Create 6-Digit PIN<input name=\"createPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Choose 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("<label>Confirm 6-Digit PIN<input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Confirm 6-digit PIN\" autocomplete=\"new-password\"></label>")
                    .append("</div></div>");
        }

        out.append("<div><button class=\"button debit\">Confirm Withdrawal</button></div></form></section>");
        return out.toString();
    }

    public static String transactionSearchPage(BankingContext ctx, UserPrincipal user, Map<String, String> query) {
        String txId = query.getOrDefault("txId", "");
        String accountStr = query.getOrDefault("account", "");
        String q = query.getOrDefault("q", "");
        String exactStr = query.getOrDefault("exact", "");
        String minStr = query.getOrDefault("min", "");
        String maxStr = query.getOrDefault("max", "");
        String fromStr = query.getOrDefault("from", "");
        String throughStr = query.getOrDefault("through", "");
        String typeStr = query.getOrDefault("type", "");
        String statusStr = query.getOrDefault("status", "");
        String sortStr = query.getOrDefault("sort", "NEWEST");
        int page = 0;
        try { if (query.containsKey("page")) page = Math.max(0, Integer.parseInt(query.get("page"))); } catch (NumberFormatException ignored) { }

        String parseError = null;
        TransactionPage result = new TransactionPage(List.of(), 0, 25, 0, 0);
        try {
            TransactionSearchCriteria criteria = new TransactionSearchCriteria(
                    txId,
                    accountStr.isBlank() ? null : Long.parseLong(accountStr.trim()),
                    q,
                    exactStr.isBlank() ? null : new BigDecimal(exactStr.trim()),
                    minStr.isBlank() ? null : new BigDecimal(minStr.trim()),
                    maxStr.isBlank() ? null : new BigDecimal(maxStr.trim()),
                    fromStr.isBlank() ? null : LocalDate.parse(fromStr.trim()),
                    throughStr.isBlank() ? null : LocalDate.parse(throughStr.trim()),
                    typeStr.isBlank() ? null : TransactionType.valueOf(typeStr.trim()),
                    statusStr.isBlank() ? null : TransactionStatus.valueOf(statusStr.trim()),
                    TransactionSearchCriteria.SortOrder.valueOf(sortStr),
                    page,
                    25
            );
            result = ctx.banking().searchTransactions(criteria, user);
        } catch (RuntimeException e) {
            parseError = e.getMessage() == null || e.getMessage().isBlank()
                    ? "Enter valid numbers, amounts, and YYYY-MM-DD dates for search filters."
                    : e.getMessage();
        }

        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">TRANSACTIONS</p><h2>Transaction History &amp; Search</h2></div>")
                .append("<div class=\"inline-actions\">")
                .append("<a class=\"button secondary\" href=\"/statement.pdf?txId=").append(urlEnc(txId)).append("&account=").append(urlEnc(accountStr)).append("&q=").append(urlEnc(q)).append("&exact=").append(urlEnc(exactStr)).append("&min=").append(urlEnc(minStr)).append("&max=").append(urlEnc(maxStr)).append("&from=").append(urlEnc(fromStr)).append("&through=").append(urlEnc(throughStr)).append("&type=").append(urlEnc(typeStr)).append("&status=").append(urlEnc(statusStr)).append("&sort=").append(urlEnc(sortStr)).append("\">PDF</a>")
                .append("<a class=\"button secondary\" href=\"/statement.csv?txId=").append(urlEnc(txId)).append("&account=").append(urlEnc(accountStr)).append("&q=").append(urlEnc(q)).append("&exact=").append(urlEnc(exactStr)).append("&min=").append(urlEnc(minStr)).append("&max=").append(urlEnc(maxStr)).append("&from=").append(urlEnc(fromStr)).append("&through=").append(urlEnc(throughStr)).append("&type=").append(urlEnc(typeStr)).append("&status=").append(urlEnc(statusStr)).append("&sort=").append(urlEnc(sortStr)).append("\">CSV</a>")
                .append("<a class=\"button secondary\" href=\"/statement.xlsx?txId=").append(urlEnc(txId)).append("&account=").append(urlEnc(accountStr)).append("&q=").append(urlEnc(q)).append("&exact=").append(urlEnc(exactStr)).append("&min=").append(urlEnc(minStr)).append("&max=").append(urlEnc(maxStr)).append("&from=").append(urlEnc(fromStr)).append("&through=").append(urlEnc(throughStr)).append("&type=").append(urlEnc(typeStr)).append("&status=").append(urlEnc(statusStr)).append("&sort=").append(urlEnc(sortStr)).append("\">XLSX</a>")
                .append("</div></div>");

        out.append("<form method=\"get\" action=\"/transactions\" class=\"form-grid\">")
                .append("<label>Transaction ID<input name=\"txId\" type=\"text\" value=\"").append(esc(txId)).append("\" placeholder=\"UUID or prefix\"></label>")
                .append("<label>Account Number<input name=\"account\" type=\"number\" value=\"").append(esc(accountStr)).append("\"></label>")
                .append("<label>Beneficiary / Description<input name=\"q\" type=\"text\" value=\"").append(esc(q)).append("\" placeholder=\"Keyword or beneficiary\"></label>")
                .append("<label>Exact Amount<input name=\"exact\" type=\"number\" step=\"0.01\" value=\"").append(esc(exactStr)).append("\"></label>")
                .append("<label>Min Amount<input name=\"min\" type=\"number\" step=\"0.01\" value=\"").append(esc(minStr)).append("\"></label>")
                .append("<label>Max Amount<input name=\"max\" type=\"number\" step=\"0.01\" value=\"").append(esc(maxStr)).append("\"></label>")
                .append("<label>Start Date<input name=\"from\" type=\"date\" value=\"").append(esc(fromStr)).append("\"></label>")
                .append("<label>End Date<input name=\"through\" type=\"date\" value=\"").append(esc(throughStr)).append("\"></label>")
                .append("<label>Type<select name=\"type\"><option value=\"\">All types</option>");
        for (TransactionType t : TransactionType.values()) {
            out.append("<option value=\"").append(t.name()).append("\"").append(t.name().equals(typeStr) ? " selected" : "").append(">").append(t.name()).append("</option>");
        }
        out.append("</select></label>")
                .append("<label>Status<select name=\"status\"><option value=\"\">All statuses</option>")
                .append("<option value=\"SUCCESS\"").append("SUCCESS".equals(statusStr) ? " selected" : "").append(">SUCCESS</option>")
                .append("<option value=\"FAILED\"").append("FAILED".equals(statusStr) ? " selected" : "").append(">FAILED</option></select></label>")
                .append("<label>Sort By<select name=\"sort\">")
                .append("<option value=\"NEWEST\"").append("NEWEST".equals(sortStr) ? " selected" : "").append(">Newest first</option>")
                .append("<option value=\"OLDEST\"").append("OLDEST".equals(sortStr) ? " selected" : "").append(">Oldest first</option>")
                .append("<option value=\"HIGHEST_AMOUNT\"").append("HIGHEST_AMOUNT".equals(sortStr) ? " selected" : "").append(">Highest amount</option>")
                .append("<option value=\"LOWEST_AMOUNT\"").append("LOWEST_AMOUNT".equals(sortStr) ? " selected" : "").append(">Lowest amount</option></select></label>")
                .append("<div class=\"inline-actions\"><button class=\"button\">Apply Filters</button><a class=\"button secondary\" href=\"/transactions\">Clear Filters</a></div></form>");

        if (parseError != null) {
            out.append("<div class=\"alert error\" style=\"margin-top:14px\">").append(esc(parseError)).append("</div>");
        }
        out.append("<p class=\"muted\" style=\"margin-top:14px\">Found <strong>").append(result.totalRecords()).append("</strong> matching transaction(s) · Page ")
                .append(result.page() + 1).append(" of ").append(Math.max(1, result.totalPages())).append("</p>");

        if (result.transactions().isEmpty()) {
            out.append("<p class=\"muted\">No transactions match your search criteria.</p>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>ID</th><th>Type</th><th>From</th><th>To</th><th>Amount</th><th>Status</th><th>Details</th><th>Date</th><th>Receipt</th></tr></thead><tbody>");
            for (TransactionRecord tx : result.transactions()) {
                out.append("<tr><td><a href=\"/transaction?id=").append(esc(tx.id())).append("\">").append(esc(tx.id().substring(0, 8))).append("…</a></td>")
                        .append("<td>").append(tx.type()).append("</td>")
                        .append("<td>").append(tx.sourceAccount() == null ? "—" : tx.sourceAccount()).append("</td>")
                        .append("<td>").append(tx.destinationAccount() == null ? "—" : tx.destinationAccount()).append("</td>")
                        .append("<td>").append(money(tx.amount())).append("</td>")
                        .append("<td><span class=\"badge ").append(tx.status() == TransactionStatus.SUCCESS ? "success" : "failed").append("\">").append(tx.status()).append("</span></td>")
                        .append("<td>").append(esc(tx.failureReason() != null ? tx.failureReason() : tx.details())).append("</td>")
                        .append("<td>").append(fmtTime(tx.createdAt())).append("</td>")
                        .append("<td><a href=\"/receipt.pdf?id=").append(esc(tx.id())).append("\">PDF</a></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        String baseParams = "txId=" + urlEnc(txId) + "&account=" + urlEnc(accountStr) + "&q=" + urlEnc(q)
                + "&exact=" + urlEnc(exactStr) + "&min=" + urlEnc(minStr) + "&max=" + urlEnc(maxStr)
                + "&from=" + urlEnc(fromStr) + "&through=" + urlEnc(throughStr)
                + "&type=" + urlEnc(typeStr) + "&status=" + urlEnc(statusStr) + "&sort=" + urlEnc(sortStr);
        out.append("<div class=\"pager\">");
        if (result.page() > 0) {
            out.append("<a class=\"button secondary\" href=\"/transactions?").append(baseParams).append("&page=").append(result.page() - 1).append("\">← Previous</a>");
        }
        if (result.page() + 1 < result.totalPages()) {
            out.append("<a class=\"button secondary\" href=\"/transactions?").append(baseParams).append("&page=").append(result.page() + 1).append("\">Next →</a>");
        }
        out.append("</div></section>");
        return out.toString();
    }

    public static String beneficiariesPage(BankingContext ctx, UserPrincipal user, String csrf, String search) {
        List<Beneficiary> list = ctx.beneficiaries().list(user, search);
        StringBuilder out = new StringBuilder("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">ADD BENEFICIARY</p><h2>Save New Recipient</h2>")
                .append("<form method=\"post\" action=\"/beneficiaries/add\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Recipient Account Number<input name=\"account\" type=\"number\" required></label>")
                .append("<label>Nickname<input name=\"nickname\" type=\"text\" required maxlength=\"80\" placeholder=\"e.g., Mom, Rent Landlord\"></label>")
                .append("<div><button class=\"button\">Verify &amp; Save Beneficiary</button></div></form></article>");

        out.append("<article class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">SAVED RECIPIENTS</p><h2>Beneficiaries</h2></div>")
                .append("<form method=\"get\" action=\"/beneficiaries\" class=\"inline-actions\"><input name=\"q\" type=\"search\" value=\"").append(esc(search == null ? "" : search))
                .append("\" placeholder=\"Search...\"><button class=\"button secondary\">Search</button></form></div>");
        if (list.isEmpty()) {
            out.append("<p class=\"muted\">No saved beneficiaries found.</p>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Nickname</th><th>Recipient</th><th>Account</th><th>Status</th><th>Actions</th></tr></thead><tbody>");
            for (Beneficiary b : list) {
                out.append("<tr><td><strong>").append(b.favorite() ? "★ " : "").append(esc(b.nickname())).append("</strong></td>")
                        .append("<td>").append(esc(b.recipientName())).append("</td>")
                        .append("<td>").append(b.accountNumber()).append("<br><small class=\"muted\">Limit ").append(money(b.dailyLimit())).append(" / day</small></td>")
                        .append("<td><span class=\"badge ").append(b.active() ? "success" : "neutral").append("\">").append(b.active() ? "ACTIVE" : "INACTIVE").append("</span>")
                        .append(b.lastUsedAt() == null ? "" : "<br><small class=\"muted\">Used " + fmtTime(b.lastUsedAt()) + "</small>").append("</td>")
                        .append("<td class=\"inline-actions\">")
                        .append(b.active() ? "<a class=\"button\" href=\"/send-money?to=" + b.accountNumber() + "\">Send</a>" : "")
                        .append("<form method=\"post\" action=\"/beneficiaries/favorite\">").append(csrf(csrf)).append("<input type=\"hidden\" name=\"id\" value=\"").append(b.id()).append("\"><input type=\"hidden\" name=\"favorite\" value=\"").append(!b.favorite()).append("\"><button class=\"button secondary\">").append(b.favorite() ? "Unfavorite" : "Favorite").append("</button></form>")
                        .append("<form method=\"post\" action=\"/beneficiaries/active\">").append(csrf(csrf)).append("<input type=\"hidden\" name=\"id\" value=\"").append(b.id()).append("\"><input type=\"hidden\" name=\"active\" value=\"").append(!b.active()).append("\"><button class=\"button secondary\">").append(b.active() ? "Deactivate" : "Activate").append("</button></form>")
                        .append("<form method=\"post\" action=\"/beneficiaries/limit\" class=\"inline-actions\">").append(csrf(csrf)).append("<input type=\"hidden\" name=\"id\" value=\"").append(b.id()).append("\"><input name=\"limit\" type=\"number\" min=\"1\" step=\"0.01\" value=\"").append(b.dailyLimit()).append("\" required style=\"width:120px;height:36px\"><button class=\"button secondary\">Set limit</button></form>")
                        .append("<form method=\"post\" action=\"/beneficiaries/edit\" class=\"inline-actions\" style=\"display:inline-flex\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"id\" value=\"").append(b.id()).append("\">")
                        .append("<input name=\"nickname\" type=\"text\" value=\"").append(esc(b.nickname())).append("\" maxlength=\"80\" required style=\"width:120px;height:36px\">")
                        .append("<button class=\"button secondary\">Rename</button></form>")
                        .append("<form method=\"post\" action=\"/beneficiaries/delete\" style=\"display:inline\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"id\" value=\"").append(b.id()).append("\">")
                        .append("<button class=\"button secondary\">Remove</button></form></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</article></section>");
        return out.toString();
    }

    public static String notificationsPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<AppNotification> list = ctx.notifications().list(user, false, 100);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ALERTS &amp; UPDATES</p><h2>Notifications</h2></div>")
                .append("<form method=\"post\" action=\"/notifications/read-all\">").append(csrf(csrf))
                .append("<button class=\"button secondary\">Mark all as read</button></form></div>");
        if (list.isEmpty()) {
            out.append("<p class=\"muted\">No notifications yet.</p>");
        } else {
            out.append("<div class=\"monitor-list\">");
            for (AppNotification n : list) {
                out.append("<div class=\"monitor-row\"><div><span class=\"badge ").append(n.read() ? "neutral" : "amber").append("\">")
                        .append(esc(n.category())).append("</span> <strong>").append(esc(n.title())).append("</strong>")
                        .append("<p class=\"muted\" style=\"margin:4px 0 0\">").append(esc(n.message())).append(" · ").append(fmtTime(n.createdAt())).append("</p></div>");
                if (!n.read()) {
                    out.append("<form method=\"post\" action=\"/notifications/read\">").append(csrf(csrf))
                            .append("<input type=\"hidden\" name=\"id\" value=\"").append(esc(n.id())).append("\">")
                            .append("<button class=\"button secondary\">Mark read</button></form>");
                }
                out.append("</div>");
            }
            out.append("</div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String scheduledTransfersPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<BankAccount> accounts = ctx.banking().accounts(user).stream().filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<Beneficiary> beneficiaries = ctx.beneficiaries().list(user, null).stream().filter(Beneficiary::active).toList();
        List<PaymentScheduleService.Schedule> schedules = ctx.paymentSchedules().list(user);
        StringBuilder out = new StringBuilder("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">FUTURE PAYMENTS</p><h2>Schedule a transfer</h2>")
                .append("<p class=\"muted\">Transfers execute from this saved instruction on their due date. Your transaction PIN is required to schedule.</p>");
        if (!ctx.pins().hasPin(user)) {
            out.append("<p class=\"empty\">Set a transaction PIN before creating a scheduled transfer.</p>");
        } else if (accounts.isEmpty() || beneficiaries.isEmpty()) {
            out.append("<p class=\"empty\">Add an active account and saved beneficiary before scheduling a transfer.</p>");
        } else {
            out.append("<form method=\"post\" action=\"/scheduled-transfers/create\" class=\"form-grid\">").append(csrf(csrf));
            out.append("<label>From account<select name=\"account\" required>");
            for (BankAccount account : accounts) out.append("<option value=\"").append(account.accountNumber()).append("\">")
                    .append(account.accountNumber()).append(" · ").append(esc(account.type().name())).append(" · ").append(money(account.balance())).append("</option>");
            out.append("</select></label><label>Beneficiary<select name=\"beneficiaryId\" required>");
            for (Beneficiary beneficiary : beneficiaries) out.append("<option value=\"").append(beneficiary.id()).append("\">")
                    .append(esc(beneficiary.nickname())).append(" · ").append(beneficiary.accountNumber()).append(" · Daily limit ").append(money(beneficiary.dailyLimit())).append("</option>");
            out.append("</select></label><label>Amount<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" required></label>")
                    .append("<label>Frequency<select name=\"frequency\"><option value=\"ONCE\">One time</option><option value=\"DAILY\">Daily</option><option value=\"WEEKLY\">Weekly</option><option value=\"MONTHLY\">Monthly</option></select></label>")
                    .append("<label>First payment date<input name=\"startDate\" type=\"date\" min=\"").append(LocalDate.now().plusDays(1)).append("\" value=\"").append(LocalDate.now().plusDays(1)).append("\" required></label>")
                    .append("<label>End date (optional)<input name=\"endDate\" type=\"date\"></label><label>Maximum payments (optional)<input name=\"maxCount\" type=\"number\" min=\"1\" max=\"1200\"></label>")
                    .append("<label>Remarks<input name=\"remarks\" maxlength=\"120\"></label><label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" minlength=\"4\" maxlength=\"6\" required></label>")
                    .append("<div><button class=\"button\">Schedule transfer</button></div></form>");
        }
        out.append("</article><article class=\"panel\"><p class=\"eyebrow\">YOUR INSTRUCTIONS</p><h2>Scheduled &amp; recurring transfers</h2>");
        if (schedules.isEmpty()) out.append("<p class=\"empty\">No scheduled transfers yet.</p>");
        else for (PaymentScheduleService.Schedule schedule : schedules) {
            out.append("<div class=\"monitor-row\"><div><strong>").append(esc(schedule.nickname())).append(" · ").append(money(schedule.amount())).append("</strong><p class=\"muted\">")
                    .append(esc(schedule.frequency())).append(" · Next: ").append(schedule.nextRunDate()).append(" · ").append(schedule.executionCount()).append(" completed · ")
                    .append("<span class=\"badge ").append("COMPLETED".equals(schedule.status()) ? "neutral" : "amber").append("\">").append(esc(schedule.status())).append("</span></p>")
                    .append(schedule.lastError() == null ? "" : "<p class=\"error\">Latest issue: " + esc(schedule.lastError()) + "</p>").append("</div><div class=\"inline-actions\">");
            if ("ACTIVE".equals(schedule.status())) out.append(stateForm(csrf, "/scheduled-transfers/pause", schedule.id(), "Pause"));
            if ("PAUSED".equals(schedule.status())) out.append(stateForm(csrf, "/scheduled-transfers/resume", schedule.id(), "Resume"));
            if (List.of("SCHEDULED", "ACTIVE", "PAUSED").contains(schedule.status())) out.append(stateForm(csrf, "/scheduled-transfers/cancel", schedule.id(), "Cancel"));
            out.append("</div></div>");
            if (schedule.executionCount() == 0 && List.of("SCHEDULED", "ACTIVE", "PAUSED").contains(schedule.status())) {
                out.append("<details><summary>Edit before first payment</summary><form method=\"post\" action=\"/scheduled-transfers/edit\" class=\"form-grid\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"id\" value=\"").append(esc(schedule.id())).append("\"><label>Amount<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" value=\"").append(schedule.amount()).append("\" required></label>")
                        .append("<label>Next payment date<input name=\"startDate\" type=\"date\" min=\"").append(LocalDate.now().plusDays(1)).append("\" value=\"").append(schedule.nextRunDate()).append("\" required></label>")
                        .append("<label>End date<input name=\"endDate\" type=\"date\" value=\"").append(schedule.endDate() == null ? "" : schedule.endDate()).append("\"></label>")
                        .append("<label>Maximum payments<input name=\"maxCount\" type=\"number\" min=\"1\" max=\"1200\" value=\"").append(schedule.maxCount() == null ? "" : schedule.maxCount()).append("\"></label>")
                        .append("<label>Remarks<input name=\"remarks\" maxlength=\"120\" value=\"").append(esc(schedule.remarks())).append("\"></label>")
                        .append("<label>Transaction PIN<input name=\"pin\" type=\"password\" inputmode=\"numeric\" minlength=\"4\" maxlength=\"6\" required></label><button class=\"button secondary\">Save changes</button></form></details>");
            }
            List<PaymentScheduleService.Run> history = ctx.paymentSchedules().history(schedule.id(), user);
            if (!history.isEmpty()) {
                out.append("<details><summary>Payment history ( ").append(history.size()).append(" )</summary><div class=\"table-wrap\"><table><thead><tr><th>Run date</th><th>Attempt</th><th>Status</th><th>Reference / issue</th></tr></thead><tbody>");
                for (PaymentScheduleService.Run run : history) out.append("<tr><td>").append(run.scheduledDate()).append("</td><td>").append(run.attempt()).append("</td><td>")
                        .append(esc(run.status())).append("</td><td>").append(esc(run.transactionId() == null ? run.error() : run.transactionId())).append("</td></tr>");
                out.append("</tbody></table></div></details>");
            }
        }
        return out.append("</article></section>").toString();
    }

    private static String stateForm(String csrf, String action, String id, String label) {
        return "<form method=\"post\" action=\"" + action + "\">" + csrf(csrf) + "<input type=\"hidden\" name=\"id\" value=\"" + esc(id) + "\"><button class=\"button secondary\">" + label + "</button></form>";
    }

    public static String supportPage(BankingContext ctx, UserPrincipal user, String csrf) {
        List<TaxReportService.SupportTicket> tickets = ctx.taxReports().listTickets(user);
        StringBuilder out = new StringBuilder("<section class=\"grid two\"><article class=\"panel\"><p class=\"eyebrow\">HELP &amp; REPORTING</p><h2>Customer Support</h2>")
                .append("<form method=\"post\" action=\"/support\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Category<select name=\"category\"><option value=\"GENERAL\">General Inquiry</option><option value=\"TRANSACTION\">Transaction Issue</option><option value=\"SUSPICIOUS_ACTIVITY\">Suspicious Activity Report</option><option value=\"ACCOUNT\">Account Request</option></select></label>")
                .append("<label>Subject<input name=\"subject\" type=\"text\" required maxlength=\"120\"></label>")
                .append("<label style=\"grid-column:1/-1\">Description<textarea name=\"description\" rows=\"3\" required maxlength=\"600\"></textarea></label>")
                .append("<div><button class=\"button\">Submit Ticket</button></div></form></article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">MY TICKETS</p><h2>Support History</h2>");
        if (tickets.isEmpty()) {
            out.append("<p class=\"muted\">No support tickets submitted.</p>");
        } else {
            out.append("<ul class=\"clean-list\">");
            for (var t : tickets) {
                out.append("<li><span class=\"badge neutral\">").append(esc(t.status())).append("</span> <strong>").append(esc(t.subject()))
                        .append("</strong> (").append(esc(t.category())).append(") · ").append(fmtTime(t.createdAt())).append("</li>");
            }
            out.append("</ul>");
        }
        out.append("</article></section>");
        return out.toString();
    }

    private static String urlEnc(String s) {
        return s == null ? "" : java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String kpiCard(String label, String valueHtml, String sub) {
        return kpiCard(label, valueHtml, sub, "", "");
    }

    private static String kpiCard(String label, String valueHtml, String sub, String cls) {
        return kpiCard(label, valueHtml, sub, cls, "");
    }

    private static String kpiCard(String label, String valueHtml, String sub, String cls, String type) {
        String iconSvg = switch (type) {
            case "balance" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 12V7H5a2 2 0 0 1 0-4h14v4\"/><path d=\"M3 5v14a2 2 0 0 0 2 2h16v-5\"/><path d=\"M18 12a2 2 0 0 0 0 4h4v-4Z\"/></svg>";
            case "savings" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 5c-1.5 0-2.8 1.4-3 2-3.5-1.5-11-.3-11 5 0 1.8 0 3 2 4.5V20h4v-2h3v2h4v-4c1-.5 1.5-1 2-2.5 1-3 0-5.5-1-6.5.3-.7 0-2-1-2z\"/><circle cx=\"8\" cy=\"11\" r=\"1\"/></svg>";
            case "current" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg>";
            case "accounts" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M23 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>";
            case "received" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"23 6 13.5 15.5 8.5 10.5 1 18\"/><polyline points=\"17 6 23 6 23 12\"/></svg>";
            case "sent" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"23 18 13.5 8.5 8.5 13.5 1 6\"/><polyline points=\"17 18 23 18 23 12\"/></svg>";
            default -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/></svg>";
        };
        return "<div class=\"stat kpi-card " + cls + "\">" +
                "<div class=\"kpi-card-header\"><span class=\"kpi-label\">" + esc(label) + "</span>" +
                "<div class=\"kpi-icon-wrap\" aria-hidden=\"true\">" + iconSvg + "</div></div>" +
                "<strong class=\"kpi-value " + cls + "\">" + valueHtml + "</strong>" +
                "<small class=\"kpi-sub\">" + esc(sub) + "</small></div>";
    }

    private static String accountMiniList(List<BankAccount> list) {
        if (list.isEmpty()) return "<p class=\"muted\">No accounts of this type.</p>";
        StringBuilder sb = new StringBuilder("<div class=\"account-mini-card-list\">");
        for (BankAccount a : list) {
            String badgeCls = a.status() == AccountStatus.ACTIVE ? "badge success" : (a.status() == AccountStatus.FROZEN ? "badge error" : "badge neutral");
            sb.append("<div class=\"account-detail-row\" style=\"display:flex;justify-content:space-between;align-items:center;padding:12px 0;border-top:1px solid rgba(0,0,0,0.06)\">")
                    .append("<div><div><a href=\"/account?number=").append(a.accountNumber()).append("\"><strong>A/C: ")
                    .append(a.accountNumber()).append("</strong></a> <span class=\"").append(badgeCls).append("\">").append(a.status()).append("</span></div>")
                    .append("<small class=\"muted\">Status: ").append(a.status()).append("</small></div>")
                    .append("<div style=\"text-align:right\"><strong style=\"font-size:1.15rem;color:var(--text,#0b1e3f)\">").append(money(a.balance())).append("</strong>")
                    .append("<div><a href=\"/deposit?account=").append(a.accountNumber()).append("\" class=\"text-link\" style=\"font-size:0.8rem;margin-right:10px\">Deposit</a>")
                    .append("<a href=\"/statement?account=").append(a.accountNumber()).append("\" class=\"text-link\" style=\"font-size:0.8rem\">Statement</a></div></div>")
                    .append("</div>");
        }
        return sb.append("</div>").toString();
    }

    private static String quickActionCard(String href, String actionType, String title, String desc) {
        String svg = switch (actionType) {
            case "open-account" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/><line x1=\"8\" y1=\"12\" x2=\"16\" y2=\"12\"/></svg>";
            case "deposit" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"8 12 12 16 16 12\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/></svg>";
            case "withdraw" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"16 12 12 8 8 12\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"8\"/></svg>";
            case "send-money" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><line x1=\"22\" y1=\"2\" x2=\"11\" y2=\"13\"/><polygon points=\"22 2 15 22 11 13 2 9 22 2\"/></svg>";
            case "statement" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
            default -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/></svg>";
        };
        return "<a class=\"quick-action-tile\" href=\"" + href + "\"><div class=\"action-icon-wrap\">" + svg +
                "</div><div class=\"action-text-wrap\"><strong>" + esc(title) + "</strong><small>" + esc(desc) + "</small></div></a>";
    }

    private static String quickTile(String href, String icon, String title, String desc) {
        return "<a class=\"quick-tile\" href=\"" + href + "\"><span class=\"q-icon\" aria-hidden=\"true\">" + icon +
                "</span><strong>" + esc(title) + "</strong><small>" + esc(desc) + "</small></a>";
    }
}
