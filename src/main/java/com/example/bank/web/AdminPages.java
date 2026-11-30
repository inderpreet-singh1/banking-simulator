package com.example.bank.web;

import com.example.bank.BankingContext;
import com.example.bank.dao.UserDao;
import com.example.bank.model.*;
import com.example.bank.service.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.example.bank.web.WebUi.*;

/** Server-rendered Administrator pages with strict Role.ADMIN access control. */
public final class AdminPages {
    private AdminPages() { }

    public static String adminDashboard(BankingContext ctx, UserPrincipal admin, String csrf) {
        List<UserDao.CustomerSummary> customers = ctx.auth().listCustomers(admin, null);
        List<BankAccount> accounts = ctx.banking().accounts(admin);
        Map<TransactionType, BigDecimal> totals = ctx.banking().totalsByType(admin);
        Map<TransactionStatus, Long> todayCounts = ctx.banking().transactionCounts(LocalDate.now(), admin);
        MonitoringSnapshot monitor = ctx.banking().monitoring(admin);
        FraudAnalyticsSnapshot fraudStats = ctx.banking().fraudAnalytics(admin);

        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">ADMINISTRATION</p><h2>Executive Banking Overview</h2></div>")
                .append("<div class=\"inline-actions\"><a class=\"button secondary\" href=\"/admin/customers\">Customers</a>")
                .append("<a class=\"button secondary\" href=\"/admin/approvals\">Approvals Queue</a>")
                .append("<a class=\"button secondary\" href=\"/reconciliation\">Reconciliation</a>")
                .append("<a class=\"button secondary\" href=\"/admin/audit\">Audit &amp; Settings</a></div></div>")
                .append("<div class=\"kpi-grid\">")
                .append("<div class=\"stat\"><span class=\"muted\">Total Users</span><strong>").append(customers.size()).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Accounts</span><strong>").append(accounts.size()).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Deposits</span><strong class=\"credit\">").append(money(totals.getOrDefault(TransactionType.DEPOSIT, BigDecimal.ZERO))).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Withdrawals</span><strong class=\"debit\">").append(money(totals.getOrDefault(TransactionType.WITHDRAW, BigDecimal.ZERO))).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Total Transfers</span><strong>").append(money(totals.getOrDefault(TransactionType.TRANSFER, BigDecimal.ZERO))).append("</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Today's Transactions</span><strong>").append(todayCounts.getOrDefault(TransactionStatus.SUCCESS, 0L)).append(" ok / ").append(todayCounts.getOrDefault(TransactionStatus.FAILED, 0L)).append(" fail</strong></div>")
                .append("<div class=\"stat\"><span class=\"muted\">Open Fraud Alerts</span><strong class=\"debit\">").append(fraudStats.openAlerts()).append("</strong></div>")
                .append("</div></section>");

        // Preserved Live Monitor section for existing JS & tests
        out.append("<section id=\"live-monitor\" class=\"panel\" data-csrf=\"").append(esc(csrf)).append("\">")
                .append("<div class=\"section-head\"><div><p class=\"eyebrow\">LIVE OPERATIONS</p><h2>Transaction Monitor</h2></div>")
                .append("<span class=\"live-indicator\">LIVE · refreshes every 2 seconds</span></div>")
                .append("<div class=\"monitor-stats\"><div class=\"stat\"><span>Processing</span><strong id=\"monitor-active\">—</strong></div>")
                .append("<div class=\"stat\"><span>Successful</span><strong id=\"monitor-success\">—</strong></div>")
                .append("<div class=\"stat\"><span>Failed</span><strong id=\"monitor-failed\">—</strong></div>")
                .append("<div class=\"stat\"><span>Active threads</span><strong id=\"monitor-threads\">—</strong></div></div>")
                .append("<p id=\"monitor-thread-names\" class=\"muted skeleton-loading\" aria-busy=\"true\">Loading live monitor…</p>")
                .append("<div id=\"monitor-performance\" class=\"performance-strip skeleton-loading\" aria-live=\"polite\" aria-busy=\"true\">Loading metrics…</div>")
                .append("<div class=\"performance-charts\">")
                .append("<article class=\"performance-chart\"><h3>Execution time (ms)</h3><canvas id=\"performance-execution\" role=\"img\"></canvas></article>")
                .append("<article class=\"performance-chart\"><h3>Database response (ms)</h3><canvas id=\"performance-database\" role=\"img\"></canvas></article>")
                .append("<article class=\"performance-chart\"><h3>Throughput (TPS)</h3><canvas id=\"performance-tps\" role=\"img\"></canvas></article></div>")
                .append("<div class=\"grid two\"><div><h3>In progress</h3><div id=\"monitor-active-list\" class=\"monitor-list\" aria-busy=\"true\"></div></div>")
                .append("<div><h3>Recent transactions</h3><div id=\"monitor-recent\" class=\"monitor-list\" aria-busy=\"true\"></div></div></div>")
                .append("<h3>Fraud Alerts</h3><p id=\"fraud-analytics-summary\" class=\"muted\">Loading fraud alert analytics…</p>")
                .append("<form id=\"fraud-alert-filters\" class=\"fraud-alert-filters\">")
                .append("<label>Rule<select id=\"fraud-rule-filter\"><option value=\"\">All rules</option><option>LARGE_AMOUNT</option><option>RAPID_ACTIVITY</option><option>REPEATED_FAILURES</option><option>WITHDRAWAL_PATTERN</option></select></label>")
                .append("<label>Status<select id=\"fraud-status-filter\"><option value=\"\">All statuses</option><option>NEW</option><option>REVIEWED</option><option>DISMISSED</option><option>ESCALATED</option></select></label>")
                .append("<label>Search<input id=\"fraud-search-filter\" type=\"search\" maxlength=\"80\" placeholder=\"Actor, account, tx ID\"></label>")
                .append("<label>From<input id=\"fraud-from-filter\" type=\"date\"></label><label>Through<input id=\"fraud-through-filter\" type=\"date\"></label>")
                .append("<button class=\"button secondary\">Filter alerts</button></form>")
                .append("<div id=\"fraud-alerts\" class=\"monitor-list\" aria-busy=\"true\"></div></section>");

        // Preserved Admin Controls (Account status, Reversal, Password Reset, Fraud Rules)
        out.append("<section id=\"admin-settings\" class=\"grid two\">")
                .append("<article class=\"panel\"><p class=\"eyebrow\">ACCOUNT CONTROL</p><h2>Change Account Status</h2>")
                .append("<form method=\"post\" action=\"/status\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Account Number<input name=\"account\" type=\"number\" required></label>")
                .append("<label>Status<select name=\"status\" required><option>ACTIVE</option><option>INACTIVE</option><option>FROZEN</option><option>CLOSED</option></select></label>")
                .append("<div><button class=\"button\">Save Status</button></div></form></article>")
                .append("<article class=\"panel\"><p class=\"eyebrow\">REVERSAL</p><h2>Reverse a Transaction</h2>")
                .append("<form method=\"post\" action=\"/reverse\" class=\"form-grid\" data-confirm-reversal>").append(csrf(csrf))
                .append("<label>Original Transaction ID<input name=\"transactionId\" type=\"text\" required maxlength=\"36\"></label>")
                .append("<div><button class=\"button debit\">Review &amp; Reverse</button></div></form></article>")
                .append("<article class=\"panel\"><p class=\"eyebrow\">PASSWORD RECOVERY</p><h2>Issue Password Reset Code</h2>")
                .append("<form method=\"post\" action=\"/password-reset/issue\" class=\"form-grid\">").append(csrf(csrf))
                .append("<label>Customer Username<input name=\"username\" type=\"text\" required maxlength=\"64\"></label>")
                .append("<div><button class=\"button secondary\">Generate Reset Code</button></div></form></article>")
                .append("<article class=\"panel\"><p class=\"eyebrow\">FRAUD RULES</p><h2>Risk Scoring Rules</h2><div class=\"fraud-rule-list\">");
        for (FraudRuleConfig rule : ctx.banking().fraudRules(admin)) {
            out.append("<form method=\"post\" action=\"/fraud-rule\" class=\"fraud-rule-row\">").append(csrf(csrf))
                    .append("<input type=\"hidden\" name=\"ruleCode\" value=\"").append(esc(rule.ruleCode())).append("\"><strong>")
                    .append(esc(rule.ruleCode().replace('_', ' '))).append("</strong><label class=\"rule-toggle\"><input type=\"checkbox\" name=\"enabled\" value=\"true\"")
                    .append(rule.enabled() ? " checked" : "").append(" style=\"width:auto;height:auto\"> Enabled</label><label>Weight<input name=\"weight\" type=\"number\" min=\"1\" max=\"100\" required value=\"")
                    .append(rule.weight()).append("\"></label><button class=\"button secondary\">Save</button></form>");
        }
        out.append("</div></article></section>");
        return out.toString();
    }

    public static String customersPage(BankingContext ctx, UserPrincipal admin, String csrf, String query) {
        var customers = ctx.auth().listCustomers(admin, query);
        var accounts = ctx.banking().accounts(admin);
        StringBuilder out = new StringBuilder("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">CUSTOMER MANAGEMENT</p><h2>Customers</h2></div>")
                .append("<form method=\"get\" action=\"/admin/customers\" class=\"inline-actions\"><input name=\"q\" type=\"search\" value=\"")
                .append(esc(query == null ? "" : query)).append("\" placeholder=\"Search username, name, email\"><button class=\"button secondary\">Search</button></form></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>Username</th><th>Display Name</th><th>Email</th><th>Mobile</th><th>Role</th><th>Accounts</th><th>Total Balance</th></tr></thead><tbody>");
        for (var c : customers) {
            out.append("<tr><td><strong>").append(esc(c.username())).append("</strong></td><td>").append(esc(c.displayName())).append("</td>")
                    .append("<td>").append(esc(c.email() == null ? "—" : c.email())).append("</td><td>").append(esc(c.mobile() == null ? "—" : c.mobile())).append("</td>")
                    .append("<td>").append(c.role()).append("</td><td>").append(c.accountCount()).append("</td><td>").append(money(c.totalBalance())).append("</td></tr>");
        }
        out.append("</tbody></table></div></section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">ALL ACCOUNTS</p><h2>Freeze / Unfreeze Accounts</h2><div class=\"table-wrap\"><table><thead><tr><th>Account</th><th>Owner</th><th>Type</th><th>Balance</th><th>Status</th><th>Action</th></tr></thead><tbody>");
        for (var a : accounts) {
            out.append("<tr><td>").append(a.accountNumber()).append("</td><td>").append(esc(a.ownerUsername())).append("</td><td>").append(a.type()).append("</td><td>").append(money(a.balance())).append("</td><td>").append(a.status()).append("</td><td>")
                    .append("<form method=\"post\" action=\"/status\" class=\"inline-actions\">").append(csrf(csrf))
                    .append("<input type=\"hidden\" name=\"account\" value=\"").append(a.accountNumber()).append("\">")
                    .append("<select name=\"status\"><option value=\"ACTIVE\"").append(a.status() == AccountStatus.ACTIVE ? " selected" : "").append(">ACTIVE</option>")
                    .append("<option value=\"FROZEN\"").append(a.status() == AccountStatus.FROZEN ? " selected" : "").append(">FROZEN</option>")
                    .append("<option value=\"INACTIVE\"").append(a.status() == AccountStatus.INACTIVE ? " selected" : "").append(">INACTIVE</option></select>")
                    .append("<button class=\"button secondary\">Update</button></form></td></tr>");
        }
        out.append("</tbody></table></div></section>");
        return out.toString();
    }

    public static String approvalsPage(BankingContext ctx, UserPrincipal admin, String csrf) {
        var loans = ctx.loans().listLoans(admin).stream().filter(l -> "PENDING".equals(l.status())).toList();
        var cards = ctx.creditCards().listCards(admin).stream().filter(c -> "PENDING".equals(c.status())).toList();
        var policies = ctx.insurance().listPolicies(admin).stream().filter(p -> "PENDING".equals(p.status())).toList();

        StringBuilder out = new StringBuilder("<section class=\"panel\"><p class=\"eyebrow\">LOAN APPROVALS</p><h2>Pending Loan Applications</h2>");
        if (loans.isEmpty()) out.append("<p class=\"muted\">No pending loan applications.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Applicant</th><th>Type</th><th>Principal</th><th>Tenure</th><th>EMI</th><th>Action</th></tr></thead><tbody>");
            for (var l : loans) {
                out.append("<tr><td>").append(esc(l.ownerUsername())).append("</td><td>").append(l.loanType()).append("</td><td>").append(money(l.principal())).append("</td><td>").append(l.tenureMonths()).append("m</td><td>").append(money(l.emiAmount())).append("</td><td>")
                        .append("<form method=\"post\" action=\"/admin/loans/review\" class=\"inline-actions\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"loanId\" value=\"").append(esc(l.id())).append("\">")
                        .append("<button name=\"approve\" value=\"true\" class=\"button credit\">Approve &amp; Disburse</button>")
                        .append("<button name=\"approve\" value=\"false\" class=\"button debit\">Reject</button></form></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">CREDIT CARD APPROVALS</p><h2>Pending Credit Card Applications</h2>");
        if (cards.isEmpty()) out.append("<p class=\"muted\">No pending credit card applications.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Applicant</th><th>Tier</th><th>Requested Limit</th><th>Action</th></tr></thead><tbody>");
            for (var c : cards) {
                out.append("<tr><td>").append(esc(c.ownerUsername())).append("</td><td>").append(c.tier()).append("</td><td>").append(money(c.creditLimit())).append("</td><td>")
                        .append("<form method=\"post\" action=\"/admin/cards/review\" class=\"inline-actions\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"cardId\" value=\"").append(esc(c.id())).append("\">")
                        .append("<button name=\"approve\" value=\"true\" class=\"button credit\">Approve</button>")
                        .append("<button name=\"approve\" value=\"false\" class=\"button debit\">Reject</button></form></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");

        out.append("<section class=\"panel\"><p class=\"eyebrow\">INSURANCE APPROVALS</p><h2>Pending High-Value Insurance Policies</h2>");
        if (policies.isEmpty()) out.append("<p class=\"muted\">No pending insurance applications.</p>");
        else {
            out.append("<div class=\"table-wrap\"><table><thead><tr><th>Applicant</th><th>Type</th><th>Coverage</th><th>Premium</th><th>Action</th></tr></thead><tbody>");
            for (var p : policies) {
                out.append("<tr><td>").append(esc(p.ownerUsername())).append("</td><td>").append(p.insuranceType()).append("</td><td>").append(money(p.coverageAmount())).append("</td><td>").append(money(p.annualPremium())).append("</td><td>")
                        .append("<form method=\"post\" action=\"/admin/insurance/review\" class=\"inline-actions\">").append(csrf(csrf))
                        .append("<input type=\"hidden\" name=\"policyId\" value=\"").append(esc(p.id())).append("\">")
                        .append("<button name=\"status\" value=\"ACTIVE\" class=\"button credit\">Approve</button>")
                        .append("<button name=\"status\" value=\"CANCELLED\" class=\"button debit\">Reject</button></form></td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("</section>");
        return out.toString();
    }

    public static String auditAndSettingsPage(BankingContext ctx, UserPrincipal admin, String csrf, String userFilter) {
        var events = ctx.auth().securityEvents(admin, userFilter, null, 100);
        var settings = ctx.taxReports().listSettings(admin);
        var rates = ctx.debitForex().listRates();

        StringBuilder out = new StringBuilder("<section class=\"grid two\">")
                .append("<article class=\"panel\"><p class=\"eyebrow\">SYSTEM SETTINGS</p><h2>Demonstration Interest Rates &amp; Penalties</h2>");
        for (var s : settings) {
            out.append("<form method=\"post\" action=\"/admin/settings\" class=\"inline-form\" style=\"margin-bottom:8px\">").append(csrf(csrf))
                    .append("<input type=\"hidden\" name=\"key\" value=\"").append(esc(s.key())).append("\">")
                    .append("<label>").append(esc(s.key())).append("<input name=\"value\" type=\"text\" value=\"").append(esc(s.value())).append("\" required></label>")
                    .append("<button class=\"button secondary\">Save</button></form>");
        }
        out.append("</article>");

        out.append("<article class=\"panel\"><p class=\"eyebrow\">FOREX RATES</p><h2>Configurable Exchange Rates (INR)</h2>");
        for (var r : rates) {
            out.append("<form method=\"post\" action=\"/admin/forex-rate\" class=\"inline-form\" style=\"margin-bottom:8px\">").append(csrf(csrf))
                    .append("<input type=\"hidden\" name=\"currency\" value=\"").append(esc(r.currencyCode())).append("\">")
                    .append("<label>").append(esc(r.currencyCode())).append(" (").append(esc(r.currencyName())).append(")<input name=\"rate\" type=\"number\" step=\"0.0001\" min=\"0.0001\" value=\"").append(r.rateToInr()).append("\" required></label>")
                    .append("<button class=\"button secondary\">Update</button></form>");
        }
        out.append("</article></section>");

        out.append("<section class=\"panel\"><div class=\"section-head\"><div><p class=\"eyebrow\">SECURITY AUDIT LOGS</p><h2>System Security Events</h2></div>")
                .append("<form method=\"get\" action=\"/admin/audit\" class=\"inline-actions\"><input name=\"user\" type=\"search\" value=\"")
                .append(esc(userFilter == null ? "" : userFilter)).append("\" placeholder=\"Filter by username\"><button class=\"button secondary\">Filter</button></form></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>ID</th><th>Event Type</th><th>Username</th><th>Timestamp</th></tr></thead><tbody>");
        for (var e : events) {
            out.append("<tr><td>").append(e.id()).append("</td><td><span class=\"badge neutral\">").append(esc(e.eventType())).append("</span></td><td>").append(esc(e.username())).append("</td><td>").append(fmtTime(e.createdAt())).append("</td></tr>");
        }
        out.append("</tbody></table></div></section>");
        return out.toString();
    }
}
