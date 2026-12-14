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
        int unreadNotifs = ctx.notifications().unreadCount(user);
        String customerId = user.customerId();
        if ((customerId == null || customerId.isBlank()) && customer) {
            try (var conn = ctx.database().connection()) {
                customerId = new com.example.bank.dao.UserDao().customerId(conn, user.username());
            } catch (Exception ignore) {}
        }

        out.append("<section class=\"dashboard-welcome-banner\">")
                .append("<div class=\"welcome-text-col\">")
                .append("<div class=\"welcome-eyebrow\"><span class=\"live-beacon\"></span> AVENOR PREMIER BANKING · ").append(esc(dateFormatted));
        if (customerId != null && !customerId.isBlank()) {
            out.append(" <span class=\"welcome-cid-pill\">ID: ").append(esc(customerId)).append("</span>");
        }
        out.append("</div>")
                .append("<h1>").append(esc(timeGreeting)).append(", ").append(esc(name)).append("</h1>")
                .append("<p class=\"welcome-sub\">Welcome to your AVENOR BANK financial dashboard. Your accounts, balances, and recent activity are synchronized in real time.</p>")
                .append("</div>")
                .append("<div class=\"welcome-actions-col\">")
                .append("<a href=\"/profile\" class=\"button secondary\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg> Profile</a>")
                .append("<a href=\"/notifications\" class=\"button secondary\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9\"/></svg> Notifications")
                .append(unreadNotifs > 0 ? "<span class=\"welcome-notif-pill\">" + unreadNotifs + "</span>" : "")
                .append("</a>")
                .append("</div></section>");

        if (!hasPin) {
            out.append("<div class=\"action-banner security-action-card\" role=\"region\" aria-label=\"Security Recommendation\">")
                    .append("<div class=\"action-banner-icon\"><svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"M12 8v4\"/><path d=\"M12 16h.01\"/></svg></div>")
                    .append("<div class=\"action-banner-text\"><span class=\"security-badge\">ACCOUNT SECURITY</span><strong>Transaction PIN Recommended:</strong> Configure your 4–6 digit security PIN to enable instant money transfers, bill payments, and deposit booking.</div>")
                    .append("<a href=\"/safety-centre\" class=\"button secondary action-banner-btn\">Set Up PIN Now →</a>")
                    .append("</div>");
        }

        // Open Account Dynamic CTA based on holdings
        String openAccountCta;
        String openAccountQuickTitle;
        String openAccountQuickSub;
        String openAccountQuickLink;

        if (accounts.isEmpty()) {
            openAccountCta = "<a class=\"button primary open-acct-cta\" href=\"/open-account\"><svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.5\"><path d=\"M12 5v14M5 12h14\"/></svg> Open Your First Account</a>";
            openAccountQuickTitle = "Open Account";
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
            openAccountQuickSub = "Min ₹500 · 3.50% p.a.";
            openAccountQuickLink = "/open-account?type=SAVINGS";
        } else {
            openAccountCta = "<a class=\"button secondary open-acct-cta\" href=\"/accounts\">Manage Accounts (2/2)</a>";
            openAccountQuickTitle = "My Accounts (2/2)";
            openAccountQuickSub = "View & manage accounts";
            openAccountQuickLink = "/accounts";
        }

        String limitSub = accounts.isEmpty() ? "0 of 2 accounts opened"
                : accounts.size() == 1 ? "1 of 2 accounts used"
                : "Maximum 2/2 accounts active";
        String totalBalSub = activeCount == 1 ? "1 active account" : activeCount + " active accounts combined";

        // SECTION 2: Financial Overview (4 KPI Cards)
        String savingsSubHtml = savingsAcc != null
                ? "A/C <a href=\"/account?number=" + savingsAcc.accountNumber() + "\" class=\"acct-no-badge acct-no-badge-sm\">" + savingsAcc.accountNumber() + "</a> <span class=\"badge " + (savingsAcc.status() == AccountStatus.ACTIVE ? "success" : savingsAcc.status() == AccountStatus.FROZEN ? "amber" : "failed") + " kpi-status-tag\">" + esc(savingsAcc.status().name()) + "</span>"
                : "Eligible to open · Min ₹500.00";
        String currentSubHtml = currentAcc != null
                ? "A/C <a href=\"/account?number=" + currentAcc.accountNumber() + "\" class=\"acct-no-badge acct-no-badge-sm\">" + currentAcc.accountNumber() + "</a> <span class=\"badge " + (currentAcc.status() == AccountStatus.ACTIVE ? "success" : currentAcc.status() == AccountStatus.FROZEN ? "amber" : "failed") + " kpi-status-tag\">" + esc(currentAcc.status().name()) + "</span>"
                : "Eligible to open · Zero minimum";

        out.append("<section class=\"panel kpi-hero-section\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">FINANCIAL OVERVIEW</p><h2>Portfolio &amp; Balance Summary</h2></div>")
                .append("<div class=\"inline-actions dash-hero-actions\">")
                .append(openAccountCta)
                .append("<a class=\"button secondary\" href=\"/statement\">View Statements</a>")
                .append("<a class=\"button secondary\" href=\"/send-money\">Send Money</a></div></div>")
                .append("<div class=\"kpi-grid four-col\">")
                .append(kpiCard("Total Balance", money(totalBalance), totalBalSub, "kpi-balance", "balance"))
                .append(kpiCardWithHtmlSub("Savings Account", (savingsAcc != null ? money(savingsAcc.balance()) : "<span class=\"kpi-empty-val\">Not Opened</span>"),
                        savingsSubHtml, "kpi-savings", "savings"))
                .append(kpiCardWithHtmlSub("Current Account", (currentAcc != null ? money(currentAcc.balance()) : "<span class=\"kpi-empty-val\">Not Opened</span>"),
                        currentSubHtml, "kpi-current", "current"))
                .append(kpiCard("Accounts Limit", "<span class=\"kpi-count\">" + accounts.size() + " / 2</span>",
                        limitSub, "kpi-accounts", "accounts"))
                .append("</div></section>");

        // SECTION 3: Quick Actions (5 aligned shortcuts)
        out.append("<section class=\"panel quick-actions-panel\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">QUICK ACTIONS</p><h2>Frequent Banking Shortcuts</h2></div>")
                .append("<a class=\"text-link\" href=\"/services\">All Services →</a></div>")
                .append("<div class=\"quick-action-strip\">")
                .append(quickActionCard(openAccountQuickLink, accounts.size() >= 2 ? "accounts" : "open-account", openAccountQuickTitle, openAccountQuickSub))
                .append(quickActionCard("/deposit", "deposit", "Deposit Money", "Instant credit"))
                .append(quickActionCard("/withdraw", "withdraw", "Withdraw Money", "Fast cash withdrawal"))
                .append(quickActionCard("/send-money", "send-money", "Send Money", "PIN-verified transfer"))
                .append(quickActionCard("/statement", "statement", "View Statements", "Download PDF / Excel"))
                .append("</div></section>");

        // Savings & Current Accounts Portfolio Split
        out.append("<section id=\"accounts\" class=\"grid two portfolio-split-grid\">")
                .append("<article class=\"panel account-overview-card\"><div class=\"section-head\"><div><p class=\"eyebrow\">SAVINGS PORTFOLIO</p><h2>Savings Account</h2></div>")
                .append("<span class=\"badge success\">Min ₹500.00</span></div>")
                .append(savingsAcc != null ? "<p class=\"big-metric\">" + money(savingsAcc.balance()) + "</p>" : "<p class=\"big-metric portfolio-not-opened\">Not Opened</p>")
                .append(savingsAcc != null ? accountMiniList(List.of(savingsAcc)) : "<div class=\"portfolio-empty-row\"><div class=\"portfolio-empty-copy\"><strong>Ready for personal savings</strong><p class=\"muted\">Min opening deposit ₹500.00 · 3.50% p.a. indicative rate</p></div><a href=\"/open-account?type=SAVINGS\" class=\"button secondary btn-sm\">+ Open Savings Account →</a></div>")
                .append("</article>")
                .append("<article class=\"panel account-overview-card\"><div class=\"section-head\"><div><p class=\"eyebrow\">CURRENT PORTFOLIO</p><h2>Current Account</h2></div>")
                .append("<span class=\"badge neutral\">Zero Minimum</span></div>")
                .append(currentAcc != null ? "<p class=\"big-metric\">" + money(currentAcc.balance()) + "</p>" : "<p class=\"big-metric portfolio-not-opened\">Not Opened</p>")
                .append(currentAcc != null ? accountMiniList(List.of(currentAcc)) : "<div class=\"portfolio-empty-row\"><div class=\"portfolio-empty-copy\"><strong>Ready for daily cashflow</strong><p class=\"muted\">Zero minimum balance · Seamless bill settlements</p></div><a href=\"/open-account?type=CURRENT\" class=\"button secondary btn-sm\">+ Open Current Account →</a></div>")
                .append("</article></section>");

        // Banking & Wealth Solutions
        out.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ESSENTIAL PRODUCTS</p><h2>Banking &amp; Wealth Solutions</h2></div>")
                .append("<a class=\"text-link\" href=\"/services\">Explore All 20+ Services →</a></div>")
                .append("<div class=\"quick-grid\">")
                .append(dashboardServiceTile("/fd-rd", "fd-rd", "FD / RD", "Fixed &amp; recurring deposits"))
                .append(dashboardServiceTile("/my-money", "my-money", "My Money", "Income &amp; spend analytics"))
                .append(dashboardServiceTile("/credit-cards", "credit-cards", "Credit Cards", "Cards, billing &amp; limits"))
                .append(dashboardServiceTile("/loans", "loans", "Loans", "EMI &amp; loan applications"))
                .append(dashboardServiceTile("/insurance", "insurance", "Insurance", "Life, health &amp; vehicle"))
                .append(dashboardServiceTile("/bill-pay", "bill-pay", "Bill Pay & Recharge", "Utilities, mobile &amp; DTH"))
                .append(dashboardServiceTile("/cards-forex", "cards-forex", "Debit Card & Forex", "Card controls &amp; FX"))
                .append(dashboardServiceTile("/upi", "upi", "BHIM UPI", "Internal UPI simulator"))
                .append(dashboardServiceTile("/mutual-funds", "mutual-funds", "Mutual Funds", "Funds &amp; SIP portfolio"))
                .append(dashboardServiceTile("/tax-reports", "tax-reports", "Tax & Reports", "Interest &amp; statements"))
                .append(dashboardServiceTile("/safety-centre", "safety-centre", "Safety Centre", "PIN, password &amp; audit"))
                .append(dashboardServiceTile("/support", "support", "Customer Support", "Help desk &amp; tickets"))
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
            out.append("<div class=\"empty-state-card mini\"><p class=\"empty-title\">No transactions recorded yet</p><p class=\"muted\">Make a deposit or transfer to see your live activity.</p><a href=\"/deposit\" class=\"button secondary\">Deposit Funds</a></div>");
        } else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Transaction</th><th>Date</th><th>Type</th><th>Amount</th><th>Status</th></tr></thead><tbody>");
            for (TransactionRecord tx : recent) {
                String cls = tx.status() == TransactionStatus.FAILED ? "debit"
                        : (tx.type() == TransactionType.DEPOSIT || tx.type() == TransactionType.OPEN_ACCOUNT ? "credit" : "debit");
                String sign = (tx.type() == TransactionType.DEPOSIT || tx.type() == TransactionType.OPEN_ACCOUNT) ? "+ " : "- ";
                String routeSummary;
                if (tx.sourceAccount() != null && tx.destinationAccount() != null) {
                    routeSummary = tx.sourceAccount() + " → " + tx.destinationAccount();
                } else if (tx.destinationAccount() != null) {
                    routeSummary = "To A/C " + tx.destinationAccount();
                } else if (tx.sourceAccount() != null) {
                    routeSummary = "From A/C " + tx.sourceAccount();
                } else {
                    routeSummary = "Account Activity";
                }
                out.append("<tr><td><a href=\"/transaction?id=").append(esc(tx.id())).append("\" class=\"tx-id-link mono\">")
                        .append(esc(tx.id().substring(0, Math.min(8, tx.id().length())))).append("…</a><br><small class=\"muted\">")
                        .append(esc(routeSummary))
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
        String displayName = ctx.auth().displayName(user);
        String holderDisplay = (displayName == null || displayName.isBlank()) ? user.username() : displayName;
        BigDecimal totalActiveBalance = accounts.stream()
                .filter(a -> a.status() == AccountStatus.ACTIVE)
                .map(BankAccount::balance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BankAccount savingsAcc = accounts.stream().filter(a -> a.type() == AccountType.SAVINGS).findFirst().orElse(null);
        BankAccount currentAcc = accounts.stream().filter(a -> a.type() == AccountType.CURRENT).findFirst().orElse(null);
        boolean canOpenMore = user.role() == Role.ADMIN || accounts.size() < 2;
        BankAccount primaryAcc = accounts.stream().filter(a -> a.status() == AccountStatus.ACTIVE).findFirst()
                .orElse(accounts.isEmpty() ? null : accounts.get(0));

        String walletSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 12V7H5a2 2 0 0 1 0-4h14v4\"/><path d=\"M3 5v14a2 2 0 0 0 2 2h16v-5\"/><path d=\"M18 12a2 2 0 0 0 0 4h4v-4Z\"/></svg>";
        String savingsSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 5c-1.5 0-2.8 1.4-3 2-3.5-1.5-11-.3-11 5 0 1.8 0 3 2 4.5V20h4v-2h3v2h4v-4c1-.5 1.5-1 2-2.5 1-3 0-5.5-1-6.5.3-.7 0-2-1-2z\"/><circle cx=\"8\" cy=\"11\" r=\"1\"/></svg>";
        String currentSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg>";
        String usersSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M23 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>";
        String clockSvg = "<svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"12 6 12 12 16 14\"/></svg>";
        String stmtSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
        String pdfSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4\"/><polyline points=\"7 10 12 15 17 10\"/><line x1=\"12\" y1=\"15\" x2=\"12\" y2=\"3\"/></svg>";
        String depositSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"8 12 12 16 16 12\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/></svg>";
        String withdrawSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"16 12 12 8 8 12\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"8\"/></svg>";

        StringBuilder out = new StringBuilder();
        // Top Header + 4 Summary Cards inside unified top panel (matching Reference Screenshot 1)
        out.append("<section class=\"panel accounts-overview-panel\">")
                .append("<div class=\"accounts-hero-head\">")
                .append("<div class=\"accounts-hero-title-group\">")
                .append("<div class=\"accounts-hero-icon\" aria-hidden=\"true\">").append(walletSvg).append("</div>")
                .append("<div><h2>My Bank Accounts</h2>")
                .append("<p class=\"accounts-hero-sub\">Manage your bank accounts and monitor balances.</p></div>")
                .append("</div>");
        if (canOpenMore) {
            out.append("<a class=\"button accounts-open-cta\" href=\"/open-account\">+ Open New Account</a>");
        } else {
            out.append("<span class=\"badge success accounts-limit-badge\">2 / 2 Accounts Active</span>");
        }
        out.append("</div>");

        out.append("<div class=\"accounts-summary-row\">")
                .append("<div class=\"accounts-sum-card\">")
                .append("<div class=\"accounts-sum-icon\" aria-hidden=\"true\">").append(walletSvg).append("</div>")
                .append("<div class=\"accounts-sum-copy\"><span class=\"accounts-sum-label\">Total Active Balance</span>")
                .append("<strong class=\"accounts-sum-val\">").append(money(totalActiveBalance)).append("</strong></div></div>")

                .append("<div class=\"accounts-sum-card\">")
                .append("<div class=\"accounts-sum-icon\" aria-hidden=\"true\">").append(savingsSvg).append("</div>")
                .append("<div class=\"accounts-sum-copy\"><span class=\"accounts-sum-label\">Savings Account</span>")
                .append("<strong class=\"accounts-sum-val\">").append(savingsAcc != null ? money(savingsAcc.balance()) : "<span class=\"acct-not-opened\">Not Opened</span>").append("</strong></div></div>")

                .append("<div class=\"accounts-sum-card\">")
                .append("<div class=\"accounts-sum-icon\" aria-hidden=\"true\">").append(currentSvg).append("</div>")
                .append("<div class=\"accounts-sum-copy\"><span class=\"accounts-sum-label\">Current Account</span>")
                .append("<strong class=\"accounts-sum-val\">").append(currentAcc != null ? money(currentAcc.balance()) : "<span class=\"acct-not-opened\">Not Opened</span>").append("</strong></div></div>")

                .append("<div class=\"accounts-sum-card\">")
                .append("<div class=\"accounts-sum-icon\" aria-hidden=\"true\">").append(usersSvg).append("</div>")
                .append("<div class=\"accounts-sum-copy\"><span class=\"accounts-sum-label\">Accounts Held</span>")
                .append("<strong class=\"accounts-sum-val\">").append(accounts.size()).append(user.role() == Role.CUSTOMER ? " / 2" : "").append("</strong></div></div>")
                .append("</div></section>");

        if (accounts.isEmpty()) {
            out.append("<section class=\"panel\"><div class=\"empty-state-card\"><p class=\"empty-title\">No Bank Accounts Found</p>")
                    .append("<p class=\"muted\">Open a Savings Account (min ₹500.00) or Current Account (₹0.00 min) to start banking with AVENOR BANK.</p>")
                    .append("<a class=\"button\" href=\"/open-account\">Open Your First Account →</a></div></section>");
            return out.toString();
        }

        // Two-Column Section: Left = Account Details Cards, Right = 2x2 Quick Actions
        out.append("<section class=\"accounts-workspace-grid\">");
        out.append("<article class=\"panel accounts-details-panel\">")
                .append("<div class=\"accounts-panel-head\">")
                .append("<span class=\"accounts-panel-icon\" aria-hidden=\"true\">").append(currentSvg).append("</span>")
                .append("<h3>Account Details</h3>")
                .append(accounts.size() > 1 ? "<span class=\"badge neutral accounts-count-pill\">" + accounts.size() + " Accounts</span>" : "")
                .append("</div>");

        out.append("<div class=\"accounts-cards-stack\">");
        for (BankAccount a : accounts) {
            String badge = a.status() == AccountStatus.ACTIVE ? "success"
                    : a.status() == AccountStatus.FROZEN ? "amber" : "failed";
            String typeLabel = a.type() == AccountType.SAVINGS ? "Savings Account" : "Current Account";
            String cardHolder = (user.role() == Role.CUSTOMER && a.ownerUsername().equals(user.username()))
                    ? holderDisplay
                    : a.ownerUsername();
            boolean isSelected = primaryAcc != null && a.accountNumber() == primaryAcc.accountNumber();

            out.append("<div class=\"acct-detail-card").append(isSelected ? " is-selected" : "").append("\" data-acct-card=\"")
                    .append(a.accountNumber()).append("\" data-acct-type=\"").append(a.type()).append("\">")
                    .append("<div class=\"acct-card-top-bar\">")
                    .append("<strong>").append(typeLabel).append("</strong>")
                    .append("<span class=\"badge ").append(badge).append("\">").append(a.status()).append("</span>")
                    .append("</div>")
                    .append("<div class=\"acct-card-meta-grid\">")
                    .append("<div class=\"acct-card-kv\"><span class=\"acct-kv-label\">Account Number</span>")
                    .append("<a href=\"/account?number=").append(a.accountNumber()).append("\" class=\"acct-no-badge acct-no-badge-table\">").append(a.accountNumber()).append("</a></div>")
                    .append("<div class=\"acct-card-kv\"><span class=\"acct-kv-label\">Available Balance</span>")
                    .append("<span class=\"acct-kv-balance\">").append(money(a.balance())).append("</span></div>")
                    .append("<div class=\"acct-card-kv\"><span class=\"acct-kv-label\">Account Holder</span>")
                    .append("<strong class=\"acct-kv-val\">").append(esc(cardHolder)).append("</strong></div>")
                    .append("<div class=\"acct-card-kv\"><span class=\"acct-kv-label\">Minimum Balance</span>")
                    .append("<strong class=\"acct-kv-val\">").append(money(a.minimumBalance())).append("</strong></div>")
                    .append("</div>")
                    .append("<div class=\"acct-card-footer\">")
                    .append("<div class=\"acct-card-opened\"><span class=\"acct-opened-icon\" aria-hidden=\"true\">").append(clockSvg).append("</span>")
                    .append("<div><small>Opened On</small><strong>").append(esc(fmtTime(a.createdAt()))).append("</strong></div></div>")
                    .append("<div class=\"acct-card-links\">")
                    .append("<a class=\"button secondary btn-sm\" href=\"/account?number=").append(a.accountNumber()).append("\">Details</a>")
                    .append("<a class=\"button secondary btn-sm\" href=\"/statement?account=").append(a.accountNumber()).append("\">Statement</a>");
            if (a.status() != AccountStatus.CLOSED && a.balance().compareTo(BigDecimal.ZERO) == 0) {
                out.append("<form method=\"post\" action=\"/accounts/close\" style=\"display:inline\" data-confirm-close data-account=\"")
                        .append(a.accountNumber()).append("\">")
                        .append(csrf(csrf)).append("<input type=\"hidden\" name=\"account\" value=\"").append(a.accountNumber()).append("\">")
                        .append("<button class=\"button debit btn-sm\">Close</button></form>");
            }
            out.append("</div></div></div>");
        }
        out.append("</div></article>");

        // Right Column: Quick Actions 2x2 Grid
        long qaAcctNo = primaryAcc != null ? primaryAcc.accountNumber() : 0L;
        out.append("<article class=\"panel accounts-quick-panel\" id=\"accounts-quick-actions\">")
                .append("<div class=\"accounts-panel-head\">")
                .append("<span class=\"accounts-panel-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg></span>")
                .append("<h3>Quick Actions</h3>")
                .append("</div>");

        if (accounts.size() > 1) {
            out.append("<div class=\"qa-account-selector\">")
                    .append("<label for=\"qa-account-select\">Selected Account</label>")
                    .append("<select id=\"qa-account-select\" aria-label=\"Select target account for quick actions\">");
            for (BankAccount a : accounts) {
                boolean sel = primaryAcc != null && a.accountNumber() == primaryAcc.accountNumber();
                out.append("<option value=\"").append(a.accountNumber()).append("\"")
                        .append(" data-active=\"").append(a.status() == AccountStatus.ACTIVE ? "1" : "0").append("\"")
                        .append(sel ? " selected" : "").append(">")
                        .append(a.type()).append(" · ").append(a.accountNumber())
                        .append(" (").append(moneyPlain(a.balance())).append(")</option>");
            }
            out.append("</select></div>");
        }

        boolean primaryActive = primaryAcc != null && primaryAcc.status() == AccountStatus.ACTIVE;
        out.append("<div class=\"accounts-qa-grid\">")
                .append("<a class=\"accounts-qa-tile\" id=\"qa-btn-statement\" href=\"/statement?account=").append(qaAcctNo).append("\">")
                .append("<span class=\"accounts-qa-icon\" aria-hidden=\"true\">").append(stmtSvg).append("</span>")
                .append("<strong>View Statement</strong></a>")

                .append("<a class=\"accounts-qa-tile download-link\" id=\"qa-btn-pdf\" href=\"/statement.pdf?account=").append(qaAcctNo).append("\">")
                .append("<span class=\"accounts-qa-icon\" aria-hidden=\"true\">").append(pdfSvg).append("</span>")
                .append("<strong>Download PDF</strong></a>")

                .append("<a class=\"accounts-qa-tile").append(primaryActive ? "" : " is-disabled").append("\" id=\"qa-btn-deposit\" href=\"/deposit?account=").append(qaAcctNo).append("\">")
                .append("<span class=\"accounts-qa-icon\" aria-hidden=\"true\">").append(depositSvg).append("</span>")
                .append("<strong>Deposit</strong></a>")

                .append("<a class=\"accounts-qa-tile").append(primaryActive ? "" : " is-disabled").append("\" id=\"qa-btn-withdraw\" href=\"/withdraw?account=").append(qaAcctNo).append("\">")
                .append("<span class=\"accounts-qa-icon\" aria-hidden=\"true\">").append(withdrawSvg).append("</span>")
                .append("<strong>Withdraw</strong></a>")
                .append("</div></article></section>");
        return out.toString();
    }

    public static String openAccountPage(BankingContext ctx, UserPrincipal user, String csrf, String preselectedType) {
        return openAccountPage(ctx, user, csrf, preselectedType, null);
    }

    public static String openAccountPage(BankingContext ctx, UserPrincipal user, String csrf, String preselectedType, String createdAccountParam) {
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

        // 0. Post-creation confirmation card with newly generated 12-digit account number
        if (createdAccountParam != null && !createdAccountParam.isBlank()) {
            try {
                long createdNo = Long.parseLong(createdAccountParam.trim());
                BankAccount created = ctx.banking().getAccount(createdNo, user);
                String holderName = ctx.auth().displayName(user);
                if (holderName == null || holderName.isBlank()) holderName = created.ownerUsername();
                out.append("<section class=\"panel account-created-card\">")
                        .append("<div class=\"section-head\"><div>")
                        .append("<p class=\"eyebrow\">ACCOUNT OPENED SUCCESSFULLY</p>")
                        .append("<h2>Your New ").append(created.type()).append(" Account Is Active</h2></div>")
                        .append("<span class=\"badge success account-status-pill\">").append(created.status()).append("</span></div>")
                        .append("<div class=\"account-number-hero\">")
                        .append("<span class=\"eyebrow\">PERMANENTLY ASSIGNED 12-DIGIT ACCOUNT NUMBER</span>")
                        .append("<div class=\"account-number-hero-row\">")
                        .append("<strong class=\"acct-no-badge acct-no-badge-hero\">").append(created.accountNumber()).append("</strong>")
                        .append("<span class=\"acct-id-pill\">Customer ID: ").append(esc(customerId)).append("</span>")
                        .append("</div>")
                        .append("<small class=\"muted\">Use this unique account number for deposits, transfers, statements, and receipts.</small>")
                        .append("</div>")
                        .append("<dl class=\"detail-grid open-created-grid\">")
                        .append("<div class=\"detail-item\"><dt>Account Holder</dt><dd>").append(esc(holderName)).append("</dd></div>")
                        .append("<div class=\"detail-item\"><dt>Account Type</dt><dd>").append(created.type()).append("</dd></div>")
                        .append("<div class=\"detail-item\"><dt>Available Balance</dt><dd class=\"credit\">").append(money(created.balance())).append("</dd></div>")
                        .append("<div class=\"detail-item\"><dt>Minimum Balance</dt><dd>").append(money(created.minimumBalance())).append("</dd></div>")
                        .append("<div class=\"detail-item\"><dt>Opened On</dt><dd>").append(esc(fmtTime(created.createdAt()))).append("</dd></div>")
                        .append("<div class=\"detail-item\"><dt>Account Status</dt><dd><span class=\"badge success\">").append(created.status()).append("</span></dd></div>")
                        .append("</dl>")
                        .append("<div class=\"detail-actions\">")
                        .append("<a href=\"/accounts\" class=\"button\">Go to My Accounts →</a>")
                        .append("<a href=\"/account?number=").append(created.accountNumber()).append("\" class=\"button secondary\">View Account Details</a>")
                        .append("<a href=\"/statement?account=").append(created.accountNumber()).append("\" class=\"button secondary\">View Statement</a>")
                        .append("<a href=\"/deposit?account=").append(created.accountNumber()).append("\" class=\"button secondary\">Deposit Funds</a>")
                        .append("</div></section>");
                return out.toString();
            } catch (RuntimeException ignored) {
                // Fall through to standard page if invalid account number param
            }
        }

        // 1. Both accounts already exist (2/2 maximum limit)
        if (customer && hasSavings && hasCurrent) {
            out.append("<section class=\"panel limit-reached-panel\">")
                    .append("<div class=\"section-head\"><div>")
                    .append("<p class=\"eyebrow\">ACCOUNT CAPACITY LIMIT REACHED</p>")
                    .append("<h2>Maximum Allowed Accounts (2 / 2)</h2></div>")
                    .append("<span class=\"badge neutral\">Limit Reached</span></div>")
                    .append("<div class=\"eligibility-banner\" style=\"margin-bottom:20px;\">")
                    .append("<strong>Regulatory Limit Enforced:</strong> Under AVENOR BANK's account policy, each customer is entitled to a maximum of <strong>TWO bank accounts</strong> (one Savings Account and one Current Account). Both accounts are already active under your Customer ID <strong>").append(esc(customerId)).append("</strong>.")
                    .append("</div>")
                    .append("<div class=\"grid two\" style=\"margin-bottom: 24px;\">");
            for (BankAccount a : myAccounts) {
                out.append("<div class=\"limit-account-card\">")
                        .append("<div class=\"limit-account-top\">")
                        .append("<strong>").append(a.type()).append(" Account</strong>")
                        .append("<span class=\"badge ").append(a.status() == AccountStatus.ACTIVE ? "success" : "amber").append("\">").append(a.status()).append("</span></div>")
                        .append("<div class=\"limit-account-num\"><a href=\"/account?number=").append(a.accountNumber()).append("\" class=\"acct-no-badge acct-no-badge-table\">").append(a.accountNumber()).append("</a></div>")
                        .append("<p class=\"limit-account-bal money credit\">").append(money(a.balance())).append("</p>")
                        .append("<div class=\"limit-account-actions\">")
                        .append("<a href=\"/account?number=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Details</a>")
                        .append("<a href=\"/statement?account=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Statement</a>")
                        .append("</div></div>");
            }
            out.append("</div>")
                    .append("<div class=\"detail-actions\">")
                    .append("<a href=\"/accounts\" class=\"button\">View All Accounts →</a>")
                    .append("<a href=\"/dashboard\" class=\"button secondary\">Return to Dashboard</a>")
                    .append("</div></section>");
            return out.toString();
        }

        // 2. Determine eligible account type & dynamic copy
        String selected;
        String eligibilityMessage;
        if (customer && hasSavings) {
            selected = "CURRENT";
            eligibilityMessage = "You already hold an active Savings Account and are eligible to open your one Current Account. Please proceed with your application.";
        } else if (customer && hasCurrent) {
            selected = "SAVINGS";
            eligibilityMessage = "You already hold an active Current Account and are eligible to open your one Savings Account. Please proceed with your application.";
        } else if (customer) {
            selected = "CURRENT".equalsIgnoreCase(preselectedType) ? "CURRENT" : "SAVINGS";
            eligibilityMessage = "SAVINGS".equals(selected)
                    ? "You are eligible to open a Savings Account or Current Account. Please proceed with your application."
                    : "You are eligible to open a Current Account or Savings Account. Please proceed with your application.";
        } else {
            selected = "CURRENT".equalsIgnoreCase(preselectedType) ? "CURRENT" : "SAVINGS";
            eligibilityMessage = "Administrator mode: enter a customer username and initial deposit to open an eligible account.";
        }
        boolean isSavingsSel = "SAVINGS".equals(selected);
        String defaultDeposit = isSavingsSel ? "500.00" : "0.00";
        String minRuleText = isSavingsSel ? "Minimum opening deposit: ₹500.00" : "Minimum opening deposit: ₹0.00 (Zero Min)";
        String typeHintText = customer && (hasSavings || hasCurrent)
                ? "Eligible account type based on your holdings"
                : (isSavingsSel ? "Personal interest-bearing account" : "Operational zero-balance account");

        String bankSvg = "<svg viewBox=\"0 0 24 24\" width=\"24\" height=\"24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>";
        String bankSmSvg = "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>";
        String formSvg = "<svg viewBox=\"0 0 24 24\" width=\"19\" height=\"19\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
        String shieldSvg = "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg>";
        String infoSvg = "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"12\"/><line x1=\"12\" y1=\"8\" x2=\"12.01\" y2=\"8\"/></svg>";
        String checkCircleSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><path d=\"m9 12 2 2 4-4\"/></svg>";

        // Clean Borderless Open Account Page Heading
        out.append("<section class=\"open-page-heading open-intro-panel\">")
                .append("<div class=\"open-heading-left\">")
                .append("<div class=\"open-heading-icon\" aria-hidden=\"true\">").append(bankSvg).append("</div>")
                .append("<div><h2>Open a New Account</h2>")
                .append("<p class=\"open-heading-sub\">Choose the account type and complete the account opening process.</p></div>")
                .append("</div>")
                .append("<div class=\"open-intro-badges\">")
                .append("<span class=\"acct-id-pill\">ID: ").append(esc(customerId)).append("</span>")
                .append("<span class=\"badge ").append(myAccounts.isEmpty() ? "success" : "neutral").append("\">").append(myAccounts.size()).append(" / 2 Active</span>")
                .append("</div></section>");

        // Three-Step Progress Indicator
        out.append("<nav class=\"open-stepper\" aria-label=\"Account opening steps\">")
                .append("<div class=\"open-step is-active\">")
                .append("<span class=\"open-step-num\" aria-hidden=\"true\">1</span>")
                .append("<div class=\"open-step-text\"><strong>Account Details</strong><small>Choose type &amp; enter details</small></div>")
                .append("</div>")
                .append("<div class=\"open-step-line\" aria-hidden=\"true\"></div>")
                .append("<div class=\"open-step\">")
                .append("<span class=\"open-step-num\" aria-hidden=\"true\">2</span>")
                .append("<div class=\"open-step-text\"><strong>Verification</strong><small>Confirm your information</small></div>")
                .append("</div>")
                .append("<div class=\"open-step-line\" aria-hidden=\"true\"></div>")
                .append("<div class=\"open-step\">")
                .append("<span class=\"open-step-num\" aria-hidden=\"true\">3</span>")
                .append("<div class=\"open-step-text\"><strong>Completion</strong><small>Account opening request submitted</small></div>")
                .append("</div>")
                .append("</nav>");

        // Two-Column 60% / 40% Open Account Layout
        out.append("<section class=\"open-account-layout\">");

        // LEFT COLUMN (~60%): Account Opening Form
        out.append("<article class=\"panel open-account-panel\">")
                .append("<div class=\"accounts-panel-head open-form-head\">")
                .append("<span class=\"accounts-hero-icon\" aria-hidden=\"true\">").append(formSvg).append("</span>")
                .append("<div><h3>Account Opening Form</h3>")
                .append("<p class=\"accounts-hero-sub\">").append(!customer ? "Fill in customer account details below." : hasPin ? "Fill in the details below to open your new account." : "Fill in the details below and set your Transaction PIN.").append("</p></div>")
                .append("</div>");

        out.append("<form method=\"post\" action=\"/accounts\" class=\"form-grid open-account-form-grid\" id=\"open-account-form\" data-once data-default-type=\"")
                .append(selected).append("\" data-default-deposit=\"").append(defaultDeposit).append("\">")
                .append(csrf(csrf)).append(keyField());
        if (user.role() == Role.ADMIN) {
            out.append("<label class=\"open-field open-field-full\"><span class=\"open-field-title\">Customer Username <span class=\"req-star\">*</span></span><input name=\"owner\" type=\"text\" required maxlength=\"64\" placeholder=\"e.g. demo\"></label>");
        }
        out.append("<label class=\"open-field\"><span class=\"open-field-title\">Account Type <span class=\"req-star\">*</span></span><select name=\"type\" id=\"open-acct-type\" required>");
        if (!customer || (!hasSavings && !hasCurrent)) {
            out.append("<option value=\"SAVINGS\"").append(isSavingsSel ? " selected" : "").append(">Savings Account (Min ₹500.00)</option>")
                    .append("<option value=\"CURRENT\"").append(!isSavingsSel ? " selected" : "").append(">Current Account (Zero Min)</option>");
        } else if (!hasSavings) {
            out.append("<option value=\"SAVINGS\" selected>Savings Account (Min ₹500.00)</option>");
        } else {
            out.append("<option value=\"CURRENT\" selected>Current Account (Zero Min)</option>");
        }
        out.append("</select><small class=\"muted open-field-hint\" id=\"open-acct-type-hint\">").append(typeHintText).append("</small></label>");

        out.append("<label class=\"open-field\"><span class=\"open-field-title\">Initial Deposit (₹) <span class=\"req-star\">*</span></span>")
                .append("<div class=\"open-deposit-wrap\"><span class=\"open-currency-prefix\" aria-hidden=\"true\">₹</span>")
                .append("<input name=\"opening\" id=\"open-acct-opening\" type=\"number\" min=\"")
                .append(isSavingsSel ? "500.00" : "0")
                .append("\" step=\"0.01\" value=\"").append(defaultDeposit).append("\" required></div>")
                .append("<small class=\"muted open-field-hint\" id=\"open-acct-min-hint\">").append(minRuleText).append("</small></label>");

        if (customer && !hasPin) {
            out.append("<label class=\"open-field\"><span class=\"open-field-title\">Create Transaction PIN (4–6 digits) <span class=\"req-star\">*</span></span><input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" placeholder=\"Enter 4–6 digits\" required></label>")
                    .append("<label class=\"open-field\"><span class=\"open-field-title\">Confirm Transaction PIN <span class=\"req-star\">*</span></span><input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" placeholder=\"Re-enter PIN\" required></label>");
        }

        out.append("<div class=\"open-eligibility-pill\" id=\"open-eligibility-pill\">")
                .append("<span class=\"open-elig-icon\" aria-hidden=\"true\">").append(infoSvg).append("</span>")
                .append("<span>").append(esc(eligibilityMessage)).append("</span>")
                .append("</div>");

        out.append("<div class=\"open-acct-confirm-box\" id=\"open-acct-summary\">")
                .append("<div class=\"open-confirm-head\"><span class=\"open-confirm-icon\" aria-hidden=\"true\">").append(shieldSvg).append("</span><strong>Confirmation Summary</strong></div>")
                .append("<div class=\"open-confirm-rows\">")
                .append("<div class=\"open-confirm-item\"><div class=\"open-confirm-cell-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg></div><div class=\"open-confirm-copy\"><span>Selected Account Type</span><strong id=\"sum-acct-type\">").append(isSavingsSel ? "Savings Account" : "Current Account").append("</strong></div></div>")
                .append("<div class=\"open-confirm-item\"><div class=\"open-confirm-cell-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><ellipse cx=\"12\" cy=\"5\" rx=\"9\" ry=\"3\"/><path d=\"M3 5v14a9 3 0 0 0 18 0V5\"/><path d=\"M3 12a9 3 0 0 0 18 0\"/></svg></div><div class=\"open-confirm-copy\"><span>Minimum Balance</span><strong id=\"sum-acct-min\">").append(isSavingsSel ? "₹500.00" : "₹0.00").append("</strong></div></div>")
                .append("<div class=\"open-confirm-item\"><div class=\"open-confirm-cell-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M6 3h12M6 8h12M6 13l8.5 8M6 13h3a4.5 4.5 0 0 0 0-9\"/></svg></div><div class=\"open-confirm-copy\"><span>Initial Deposit</span><strong id=\"sum-acct-dep\" class=\"credit\">₹").append(defaultDeposit).append("</strong></div></div>")
                .append("<div class=\"open-confirm-item\"><div class=\"open-confirm-cell-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/></svg></div><div class=\"open-confirm-copy\"><span>Account Number</span><strong>Unique 12-digit (auto)</strong></div></div>")
                .append("</div></div>");

        out.append("<div class=\"open-acct-submit-row\">")
                .append("<button type=\"submit\" class=\"button open-acct-submit-btn\" id=\"open-acct-submit-btn\"><span>✓ Confirm &amp; Open Account →</span></button>")
                .append("<button type=\"button\" class=\"button secondary open-acct-reset-btn\" id=\"open-acct-reset-btn\">↺ Reset</button>")
                .append("</div></form></article>");

        // RIGHT COLUMN (~40%): Eligibility & Benefits (2x2) + Account Policy & Terms (+ Help footer)
        out.append("<div class=\"open-right-stack\">");
        out.append("<article class=\"panel open-benefits-panel\">")
                .append("<div class=\"open-right-head\">")
                .append("<div class=\"open-right-title-group\"><span class=\"accounts-panel-icon\" aria-hidden=\"true\">").append(shieldSvg).append("</span><h3>Eligibility &amp; Benefits</h3></div>")
                .append("<span class=\"badge success\">✓ Eligible</span>")
                .append("</div>")
                .append("<div class=\"open-benefits-grid\">")
                .append("<div class=\"open-benefit-tile\"><span class=\"open-benefit-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 5c-1.5 0-2.8 1.4-3 2-3.5-1.5-11-.3-11 5 0 1.8 0 3 2 4.5V20h4v-2h3v2h4v-4c1-.5 1.5-1 2-2.5 1-3 0-5.5-1-6.5.3-.7 0-2-1-2z\"/></svg></span><div class=\"open-benefit-copy\"><strong>Attractive Interest Rates</strong><small>3.50% p.a. indicative on Savings</small></div></div>")
                .append("<div class=\"open-benefit-tile\"><span class=\"open-benefit-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg></span><div class=\"open-benefit-copy\"><strong>Instant Activation</strong><small>Active immediately upon opening</small></div></div>")
                .append("<div class=\"open-benefit-tile\"><span class=\"open-benefit-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"14\" height=\"20\" x=\"5\" y=\"2\" rx=\"2\" ry=\"2\"/><line x1=\"12\" y1=\"18\" x2=\"12.01\" y2=\"18\"/></svg></span><div class=\"open-benefit-copy\"><strong>Mobile Banking</strong><small>UPI simulator, alerts &amp; statements</small></div></div>")
                .append("<div class=\"open-benefit-tile\"><span class=\"open-benefit-icon\" aria-hidden=\"true\">").append(shieldSvg).append("</span><div class=\"open-benefit-copy\"><strong>Enhanced Security</strong><small>PIN-verified &amp; audit-protected</small></div></div>")
                .append("</div></article>");

        out.append("<article class=\"panel open-policy-panel\">")
                .append("<div class=\"open-right-head\"><div class=\"open-right-title-group\"><span class=\"accounts-panel-icon\" aria-hidden=\"true\">").append(bankSmSvg).append("</span><h3>Account Policy &amp; Terms</h3></div></div>")
                .append("<ul class=\"open-policy-list\">")
                .append("<li><span class=\"policy-check-ico\" aria-hidden=\"true\">").append(checkCircleSvg).append("</span><span>Minimum opening balance: <strong id=\"policy-min-open\">").append(isSavingsSel ? "₹500.00" : "₹0.00").append("</strong></span></li>")
                .append("<li><span class=\"policy-check-ico\" aria-hidden=\"true\">").append(checkCircleSvg).append("</span><span>Minimum ongoing balance: <strong id=\"policy-min-ongoing\">").append(isSavingsSel ? "₹500.00" : "₹0.00").append("</strong></span></li>")
                .append("<li><span class=\"policy-check-ico\" aria-hidden=\"true\">").append(checkCircleSvg).append("</span><span id=\"policy-interest-term\">").append(isSavingsSel ? "Earns 3.50% p.a. indicative interest on Savings balances" : "Zero minimum balance requirement for flexible cashflow").append("</span></li>")
                .append("<li><span class=\"policy-check-ico\" aria-hidden=\"true\">").append(checkCircleSvg).append("</span><span>Supports UPI simulator, internal transfers &amp; PDF/CSV/Excel statements</span></li>")
                .append("<li><span class=\"policy-check-ico\" aria-hidden=\"true\">").append(checkCircleSvg).append("</span><span>Two-account policy: Maximum 1 Savings + 1 Current account per customer (<strong class=\"mono\">").append(myAccounts.size()).append(" / 2</strong> active)</span></li>")
                .append("</ul>")
                .append("<div class=\"open-help-strip\">")
                .append("<div class=\"open-help-copy\"><span class=\"open-help-icon\" aria-hidden=\"true\">").append(infoSvg).append("</span>")
                .append("<div><strong>Need Help?</strong><span>Our support team is available via Customer Support.</span></div></div>")
                .append("<a href=\"/support\" class=\"button secondary btn-sm\">Contact Support →</a>")
                .append("</div></article></div></section>");
        return out.toString();
    }

    public static String sendMoneyPage(BankingContext ctx, UserPrincipal user, String csrf, String prefillTo) {
        List<BankAccount> activeAccounts = ctx.banking().accounts(user).stream()
                .filter(a -> a.status() == AccountStatus.ACTIVE).toList();
        List<Beneficiary> beneficiaries = ctx.beneficiaries().list(user, null);
        boolean hasPin = ctx.pins().hasPin(user);
        List<TransactionRecord> transfers = ctx.banking().statementPage(null, null, null, null, 0, 6, user).transactions()
                .stream().filter(t -> t.type() == TransactionType.TRANSFER).toList();

        String sendSvg = "<svg viewBox=\"0 0 24 24\" width=\"22\" height=\"22\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"22\" y1=\"2\" x2=\"11\" y2=\"13\"/><polygon points=\"22 2 15 22 11 13 2 9 22 2\"/></svg>";
        String bankSvg = "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>";
        String userSmSvg = "<svg viewBox=\"0 0 24 24\" width=\"15\" height=\"15\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg>";
        String cardSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg>";
        String coinSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M6 3h12M6 8h12M6 13l8.5 8M6 13h3a4.5 4.5 0 0 0 0-9\"/></svg>";
        String noteSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
        String lockSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg>";
        String eyeSvg = "<svg class=\"eye-icon\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg>";
        String checkShieldSvg = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg>";
        String historySvg = "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8\"/><path d=\"M3 3v5h5\"/><path d=\"M12 7v5l4 2\"/></svg>";

        StringBuilder out = new StringBuilder();

        // Top Send Money Banner (Matching Reference Design)
        out.append("<section class=\"panel send-hero-banner\">")
                .append("<div class=\"send-hero-left\">")
                .append("<div class=\"send-hero-icon\" aria-hidden=\"true\">").append(sendSvg).append("</div>")
                .append("<div><h2>Send Money</h2>")
                .append("<p class=\"send-hero-sub\">Transfer money instantly and securely to another account.</p></div>")
                .append("</div>")
                .append("<div class=\"send-hero-flow\" aria-hidden=\"true\">")
                .append("<span class=\"send-flow-node\">").append(bankSvg).append("</span>")
                .append("<span class=\"send-flow-arrow\">→</span>")
                .append("<span class=\"send-flow-node\">").append(bankSvg).append("</span>")
                .append("</div></section>");

        if (!hasPin) {
            out.append("<div class=\"action-banner security-action-card\" style=\"margin-bottom:20px;\"><div class=\"action-banner-icon\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"M12 8v4\"/><path d=\"M12 16h.01\"/></svg></div><div class=\"action-banner-text\"><strong>First Transaction Notice:</strong> Set your 6-digit Transaction PIN below to authorize this transfer and future transactions.</div></div>");
        }

        // Main 2-Column Workspace: Left = Transfer Form (~62%), Right = Recent Transfers + Quick Actions (~38%)
        out.append("<section class=\"send-workspace-grid\">");
        out.append("<article class=\"panel send-form-panel\">")
                .append("<div class=\"send-panel-head\">")
                .append("<div><p class=\"eyebrow\">MONEY TRANSFER</p><h3>Send Money</h3></div>")
                .append("<nav class=\"send-stepper\" aria-label=\"Transfer progress\">")
                .append("<div class=\"send-step is-active\"><span class=\"send-step-num\">1</span><small>Details</small></div>")
                .append("<span class=\"send-step-line\" aria-hidden=\"true\"></span>")
                .append("<div class=\"send-step\"><span class=\"send-step-num\">2</span><small>Verify</small></div>")
                .append("<span class=\"send-step-line\" aria-hidden=\"true\"></span>")
                .append("<div class=\"send-step\"><span class=\"send-step-num\">3</span><small>Complete</small></div>")
                .append("</nav></div>");

        if (activeAccounts.isEmpty()) {
            out.append("<div class=\"empty-state-card mini\"><p class=\"empty-title\">No Active Accounts</p>")
                    .append("<p class=\"muted\">Open an active Savings or Current account before initiating transfers.</p>")
                    .append("<a class=\"button\" href=\"/open-account\">Open Account →</a></div></article>");
        } else {
            out.append("<form method=\"post\" action=\"/transfer\" class=\"form-grid send-form-grid\" data-confirm-transfer data-once>")
                    .append(csrf(csrf)).append(keyField());

            out.append("<label class=\"send-field\"><span class=\"send-field-label\"><span class=\"send-lbl-icon\" aria-hidden=\"true\">").append(userSmSvg).append("</span>From Account</span>")
                    .append("<div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(bankSvg).append("</span>")
                    .append("<select name=\"source\" required>");
            for (BankAccount a : activeAccounts) {
                out.append("<option value=\"").append(a.accountNumber()).append("\">")
                        .append(a.accountNumber()).append(" · ").append(a.type()).append(" (").append(moneyPlain(a.balance())).append(")</option>");
            }
            out.append("</select></div></label>");

            out.append("<label class=\"send-field\"><span class=\"send-field-label\">Select Saved Beneficiary</span>")
                    .append("<div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(userSmSvg).append("</span>")
                    .append("<select id=\"beneficiary-picker\">")
                    .append("<option value=\"\">— Enter account number manually —</option>");
            for (Beneficiary b : beneficiaries) {
                out.append("<option value=\"").append(b.accountNumber()).append("\">")
                        .append(esc(b.nickname())).append(" (").append(esc(b.recipientName())).append(" · ").append(b.accountNumber()).append(")</option>");
            }
            out.append("</select></div></label>");

            out.append("<label class=\"send-field\"><span class=\"send-field-label\">Recipient Account Number</span>")
                    .append("<div class=\"send-recipient-row\">")
                    .append("<div class=\"send-input-box send-recipient-input-wrap\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(cardSvg).append("</span>")
                    .append("<input id=\"transfer-dest\" name=\"destination\" type=\"number\" placeholder=\"Enter recipient account number\" required value=\"").append(esc(prefillTo == null ? "" : prefillTo)).append("\"></div>")
                    .append("<button type=\"button\" id=\"verify-recipient-btn\" class=\"button secondary send-verify-btn\">").append(checkShieldSvg).append("<span>Verify</span></button>")
                    .append("</div>")
                    .append("<small id=\"recipient-verify-status\" class=\"send-verify-status muted\"></small></label>");

            out.append("<label class=\"send-field\"><span class=\"send-field-label\">Amount (₹)</span>")
                    .append("<div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(coinSvg).append("</span>")
                    .append("<input name=\"amount\" type=\"number\" min=\"0.01\" step=\"0.01\" placeholder=\"Enter amount\" required></div></label>");

            out.append("<label class=\"send-field\"><span class=\"send-field-label\">Description / Remarks <span class=\"muted send-opt-tag\">(Optional)</span></span>")
                    .append("<div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(noteSvg).append("</span>")
                    .append("<input name=\"description\" type=\"text\" maxlength=\"120\" placeholder=\"e.g., Rent, Invoice #42\"></div></label>");

            if (hasPin) {
                out.append("<label class=\"send-field\"><span class=\"send-field-label\">Transaction PIN (6 digits)</span>")
                        .append("<div class=\"input-container send-input-box send-pin-wrap\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(lockSvg).append("</span>")
                        .append("<input name=\"pin\" type=\"password\" inputmode=\"numeric\" pattern=\"\\d{4,6}\" minlength=\"4\" maxlength=\"6\" placeholder=\"Enter 6-digit PIN\" required autocomplete=\"one-time-code\">")
                        .append("<button type=\"button\" class=\"eye-toggle send-eye-btn\" data-toggle-password aria-label=\"Show PIN\">").append(eyeSvg).append("</button></div></label>");
            } else {
                out.append("<div class=\"send-pin-setup-box\">")
                        .append("<p class=\"eyebrow\">FIRST TRANSACTION · TRANSACTION PIN SETUP</p>")
                        .append("<p class=\"muted\">Choose a 6-digit PIN to authorize this transfer and future transactions.</p>")
                        .append("<div class=\"grid two\">")
                        .append("<label class=\"send-field\"><span class=\"send-field-label\">Create 6-Digit PIN</span><div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(lockSvg).append("</span><input name=\"createPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Choose 6-digit PIN\" autocomplete=\"new-password\"></div></label>")
                        .append("<label class=\"send-field\"><span class=\"send-field-label\">Confirm 6-Digit PIN</span><div class=\"send-input-box\"><span class=\"send-prefix-icon\" aria-hidden=\"true\">").append(lockSvg).append("</span><input name=\"confirmPin\" type=\"password\" inputmode=\"numeric\" pattern=\"[0-9]{4,6}\" maxlength=\"6\" required placeholder=\"Confirm 6-digit PIN\" autocomplete=\"new-password\"></div></label>")
                        .append("</div></div>");
            }

            out.append("<div class=\"send-submit-row\">")
                    .append("<button type=\"submit\" class=\"button send-submit-btn\">")
                    .append("<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" aria-hidden=\"true\"><line x1=\"22\" y1=\"2\" x2=\"11\" y2=\"13\"/><polygon points=\"22 2 15 22 11 13 2 9 22 2\"/></svg>")
                    .append("<span>Review &amp; Send Money →</span></button></div></form></article>");
        }

        // Right Column: Recent Transfers + Quick Actions
        out.append("<div class=\"send-right-stack\">");
        out.append("<article class=\"panel send-recent-panel\">")
                .append("<div class=\"send-right-head\">")
                .append("<div class=\"send-right-title\"><span class=\"send-right-icon\" aria-hidden=\"true\">").append(historySvg).append("</span><h3>Recent Transfers</h3></div>")
                .append("<a class=\"text-link\" href=\"/beneficiaries\">Manage Beneficiaries →</a></div>");

        if (transfers.isEmpty()) {
            out.append("<div class=\"send-recent-empty\">")
                    .append("<div class=\"send-empty-glyph\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"28\" height=\"28\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><circle cx=\"15.5\" cy=\"15.5\" r=\"2.5\"/><path d=\"m17.5 17.5 2 2\"/></svg></div>")
                    .append("<strong>No transfers yet</strong>")
                    .append("<p class=\"muted\">Your recent transactions will appear here.</p></div>");
        } else {
            out.append("<div class=\"send-transfer-list\">");
            for (TransactionRecord tx : transfers) {
                String badgeCls = tx.status() == TransactionStatus.SUCCESS ? "success" : "failed";
                out.append("<div class=\"send-transfer-row\">")
                        .append("<div class=\"send-transfer-route\"><strong class=\"mono\">").append(tx.sourceAccount()).append(" → ").append(tx.destinationAccount()).append("</strong>")
                        .append("<small class=\"muted\">").append(esc(fmtTime(tx.createdAt()))).append("</small></div>")
                        .append("<div class=\"send-transfer-meta\"><strong>").append(money(tx.amount())).append("</strong>")
                        .append("<div class=\"send-transfer-tags\"><span class=\"badge ").append(badgeCls).append("\">").append(tx.status()).append("</span>")
                        .append("<a class=\"text-link\" href=\"/transaction?id=").append(esc(tx.id())).append("\">View</a></div></div></div>");
            }
            out.append("</div>");
        }
        out.append("</article>");

        out.append("<article class=\"panel send-quick-panel\">")
                .append("<div class=\"send-right-head\"><div class=\"send-right-title\"><span class=\"send-right-icon\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg></span><h3>Quick Actions</h3></div></div>")
                .append("<div class=\"send-quick-grid\">")
                .append("<a class=\"send-quick-tile\" href=\"/beneficiaries\"><span class=\"send-quick-ico\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M22 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg></span><strong>Manage Beneficiaries</strong></a>")
                .append("<a class=\"send-quick-tile\" href=\"/scheduled-transfers\"><span class=\"send-quick-ico\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><rect width=\"18\" height=\"18\" x=\"3\" y=\"4\" rx=\"2\" ry=\"2\"/><line x1=\"16\" y1=\"2\" x2=\"16\" y2=\"6\"/><line x1=\"8\" y1=\"2\" x2=\"8\" y2=\"6\"/><line x1=\"3\" y1=\"10\" x2=\"21\" y2=\"10\"/></svg></span><strong>Scheduled Transfers</strong></a>")
                .append("<a class=\"send-quick-tile\" href=\"/transactions\"><span class=\"send-quick-ico\" aria-hidden=\"true\">").append(historySvg).append("</span><strong>Transaction Search</strong></a>")
                .append("</div></article></div></section>");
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
                .append(" · Daily limit: ").append(moneyPlain(ctx.banking().transactionLimits().maximumPerDay())).append("</p>");
        if (active.isEmpty()) {
            out.append("<div class=\"empty-state-card mini\"><p class=\"empty-title\">No Active Accounts Available</p>")
                    .append("<p class=\"muted\">Open an active Savings or Current account to deposit funds.</p>")
                    .append("<a class=\"button\" href=\"/open-account\">Open Account →</a></div></section>");
            return out.toString();
        }
        out.append("<form method=\"post\" action=\"/deposit\" class=\"form-grid\" data-confirm-deposit data-once>")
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
                .append("<p class=\"muted\">Savings accounts retain a minimum balance of ₹500.00; Current accounts can reach ₹0.00.</p>");
        if (active.isEmpty()) {
            out.append("<div class=\"empty-state-card mini\"><p class=\"empty-title\">No Active Accounts Available</p>")
                    .append("<p class=\"muted\">Open an active Savings or Current account before making withdrawals.</p>")
                    .append("<a class=\"button\" href=\"/open-account\">Open Account →</a></div></section>");
            return out.toString();
        }
        out.append("<form method=\"post\" action=\"/withdraw\" class=\"form-grid\" data-confirm-withdraw data-once>")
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
                    .append(account.accountNumber()).append(" · ").append(esc(account.type().name())).append(" · ").append(moneyPlain(account.balance())).append("</option>");
            out.append("</select></label><label>Beneficiary<select name=\"beneficiaryId\" required>");
            for (Beneficiary beneficiary : beneficiaries) out.append("<option value=\"").append(beneficiary.id()).append("\">")
                    .append(esc(beneficiary.nickname())).append(" · ").append(beneficiary.accountNumber()).append(" · Daily limit ").append(moneyPlain(beneficiary.dailyLimit())).append("</option>");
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
        return kpiCardWithHtmlSub(label, valueHtml, esc(sub), cls, type);
    }

    private static String kpiCardWithHtmlSub(String label, String valueHtml, String subHtml, String cls, String type) {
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
                "<small class=\"kpi-sub\">" + subHtml + "</small></div>";
    }

    private static String accountMiniList(List<BankAccount> list) {
        if (list.isEmpty()) return "<p class=\"muted\">No accounts of this type.</p>";
        StringBuilder sb = new StringBuilder("<div class=\"account-mini-card-list\">");
        for (BankAccount a : list) {
            String badgeCls = a.status() == AccountStatus.ACTIVE ? "badge success" : (a.status() == AccountStatus.FROZEN ? "badge amber" : "badge failed");
            sb.append("<div class=\"account-detail-row\">")
                    .append("<div class=\"account-detail-main\">")
                    .append("<div class=\"account-detail-top\"><a href=\"/account?number=").append(a.accountNumber()).append("\" class=\"acct-no-badge acct-no-badge-table\">")
                    .append(a.accountNumber()).append("</a> <span class=\"").append(badgeCls).append("\">").append(a.status()).append("</span></div>")
                    .append("<small class=\"muted\">Opened ").append(esc(fmtTime(a.createdAt()))).append(" · Min ").append(moneyPlain(a.minimumBalance())).append("</small>")
                    .append("</div>")
                    .append("<div class=\"account-detail-actions\">")
                    .append("<a href=\"/account?number=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Details</a>")
                    .append("<a href=\"/statement?account=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Statement</a>");
            if (a.status() == AccountStatus.ACTIVE) {
                sb.append("<a href=\"/deposit?account=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Deposit</a>")
                        .append("<a href=\"/withdraw?account=").append(a.accountNumber()).append("\" class=\"button secondary btn-xs\">Withdraw</a>");
            }
            sb.append("</div></div>");
        }
        return sb.append("</div>").toString();
    }

    private static String quickActionCard(String href, String actionType, String title, String desc) {
        String svg = switch (actionType) {
            case "open-account" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/><line x1=\"8\" y1=\"12\" x2=\"16\" y2=\"12\"/></svg>";
            case "accounts" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M19 7V4a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v4h-3a2 2 0 0 0 0 4h3a1 1 0 0 0 1-1v-2a1 1 0 0 0-1-1\"/><path d=\"M3 5v14a2 2 0 0 0 2 2h15a1 1 0 0 0 1-1v-4\"/></svg>";
            case "deposit" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"8 12 12 16 16 12\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/></svg>";
            case "withdraw" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"16 12 12 8 8 12\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"8\"/></svg>";
            case "send-money" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><line x1=\"22\" y1=\"2\" x2=\"11\" y2=\"13\"/><polygon points=\"22 2 15 22 11 13 2 9 22 2\"/></svg>";
            case "statement" -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
            default -> "<svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/></svg>";
        };
        return "<a class=\"quick-action-tile\" href=\"" + href + "\"><div class=\"action-icon-wrap\">" + svg +
                "</div><div class=\"action-text-wrap\"><strong>" + esc(title) + "</strong><small>" + esc(desc) + "</small></div></a>";
    }

    private static String dashboardServiceTile(String href, String iconType, String title, String desc) {
        String svg = switch (iconType) {
            case "fd-rd" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"23 6 13.5 15.5 8.5 10.5 1 18\"/><polyline points=\"17 6 23 6 23 12\"/></svg>";
            case "my-money" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21.21 15.89A10 10 0 1 1 8 2.83\"/><path d=\"M22 12A10 10 0 0 0 12 2v10z\"/></svg>";
            case "credit-cards" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg>";
            case "loans" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>";
            case "insurance" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg>";
            case "bill-pay" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 2v20l2-1 2 1 2-1 2 1 2-1 2 1 2-1 2 1V2l-2 1-2-1-2 1-2-1-2 1-2-1-2 1Z\"/><path d=\"M16 8h-6a2 2 0 1 0 0 4h4a2 2 0 1 1 0 4H8\"/></svg>";
            case "cards-forex" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"2\" y1=\"12\" x2=\"22\" y2=\"12\"/><path d=\"M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z\"/></svg>";
            case "upi" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"14\" height=\"20\" x=\"5\" y=\"2\" rx=\"2\" ry=\"2\"/><line x1=\"12\" y1=\"18\" x2=\"12.01\" y2=\"18\"/></svg>";
            case "mutual-funds" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"18\" y1=\"20\" x2=\"18\" y2=\"10\"/><line x1=\"12\" y1=\"20\" x2=\"12\" y2=\"4\"/><line x1=\"6\" y1=\"20\" x2=\"6\" y2=\"14\"/></svg>";
            case "tax-reports" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><path d=\"M8 13h2\"/><path d=\"M8 17h2\"/><path d=\"M14 13h2\"/><path d=\"M14 17h2\"/></svg>";
            case "safety-centre" -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg>";
            default -> "<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><path d=\"M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3\"/><line x1=\"12\" y1=\"17\" x2=\"12.01\" y2=\"17\"/></svg>";
        };
        return "<a class=\"quick-tile\" href=\"" + href + "\"><div class=\"quick-tile-icon\" aria-hidden=\"true\">" + svg +
                "</div><strong>" + esc(title) + "</strong><small>" + desc + "</small></a>";
    }

    private static String quickTile(String href, String icon, String title, String desc) {
        return "<a class=\"quick-tile\" href=\"" + href + "\"><span class=\"q-icon\" aria-hidden=\"true\">" + icon +
                "</span><strong>" + esc(title) + "</strong><small>" + esc(desc) + "</small></a>";
    }
}
