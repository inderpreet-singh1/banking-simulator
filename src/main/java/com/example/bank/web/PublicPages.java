package com.example.bank.web;

import com.example.bank.BankingContext;
import com.example.bank.service.MutualFundService;

import java.math.BigDecimal;
import java.util.List;

import static com.example.bank.web.WebUi.esc;

/** Server-rendered public navigation header, dropdown menus, and destination pages (Personal, Business, Wealth, About Us). */
public final class PublicPages {
    private PublicPages() { }

    private record NavMenuItem(String label, String description, String href, String badge) { }

    public static String authTopbar(String activeNav, boolean authenticated) {
        List<NavMenuItem> personalItems = List.of(
                new NavMenuItem("Savings Accounts", "3.50% p.a. indicative interest · Min ₹500", authenticated ? "/open-account?type=SAVINGS" : "/personal#savings", null),
                new NavMenuItem("Current Accounts", "Zero minimum balance for daily banking", authenticated ? "/open-account?type=CURRENT" : "/personal#current", null),
                new NavMenuItem("Deposits (FD & RD)", "Fixed & Recurring Deposits up to 7.50% p.a.", authenticated ? "/fd-rd" : "/personal#deposits", null),
                new NavMenuItem("Loans & EMI", "Personal, Home, Education & Vehicle loans", authenticated ? "/loans" : "/personal#loans", null),
                new NavMenuItem("Cards & Forex", "Credit cards, debit controls & FX rates", authenticated ? "/credit-cards" : "/personal#cards", null),
                new NavMenuItem("Payments & UPI", "Transfers, BHIM UPI @simbank & bill pay", authenticated ? "/pay" : "/personal#payments", null),
                new NavMenuItem("Personal Banking Services", "Explore all 20+ personal banking tools", authenticated ? "/services" : "/personal", null)
        );

        List<NavMenuItem> businessItems = List.of(
                new NavMenuItem("Business Accounts", "Zero-balance Current Accounts & statements", authenticated ? "/open-account?type=CURRENT" : "/business#accounts", null),
                new NavMenuItem("Corporate Banking", "Multi-entity treasury & ledger controls", "/business#corporate", "Coming Soon"),
                new NavMenuItem("Business Loans", "Credit facilities & EMI planning", "/business#loans", "Coming Soon"),
                new NavMenuItem("Payments", "Scheduled payouts, transfers & bill settlements", authenticated ? "/pay" : "/business#payments", null),
                new NavMenuItem("Collections", "UPI collect & automated receivables", "/business#collections", "Coming Soon"),
                new NavMenuItem("Merchant Services", "QR acquiring, POS & gateway settlements", "/business#merchant", "Coming Soon")
        );

        List<NavMenuItem> wealthItems = List.of(
                new NavMenuItem("Fixed Deposits", "Guaranteed-return FDs & maturity planner", authenticated ? "/fd-rd" : "/wealth#fixed-deposits", null),
                new NavMenuItem("Mutual Funds", "Equity, Debt & Hybrid funds + Monthly SIP", authenticated ? "/mutual-funds" : "/wealth#mutual-funds", null),
                new NavMenuItem("Investments", "Diversified wealth & upcoming bond desk", authenticated ? "/mutual-funds" : "/wealth#investments", null),
                new NavMenuItem("Portfolio Overview", "My Money cashflow & holdings analytics", authenticated ? "/my-money" : "/wealth#portfolio", null),
                new NavMenuItem("Financial Planning", "Tax interest estimates & goal projections", authenticated ? "/tax-reports" : "/wealth#planning", null)
        );

        StringBuilder out = new StringBuilder();
        out.append("<header class=\"auth-topbar\"><div class=\"auth-topbar-inner\">");
        out.append("<div class=\"auth-nav-left\">");
        out.append("<a href=\"/login\" class=\"auth-brand\" aria-label=\"AVENOR BANK\">");
        out.append("<img src=\"/assets/avenor-symbol.png\" alt=\"AVENOR\" class=\"auth-brand-symbol\">");
        out.append("<span class=\"brand-title\">AVENOR BANK</span>");
        out.append("</a>");
        out.append("<span class=\"nav-divider\"></span>");
        out.append("<nav class=\"auth-nav-links\" aria-label=\"Primary sections\">");
        appendDropdown(out, "personal", "Personal", "Personal Banking", "/personal", "personal".equals(activeNav), personalItems);
        appendDropdown(out, "business", "Business", "Business Banking", "/business", "business".equals(activeNav), businessItems);
        appendDropdown(out, "wealth", "Wealth", "Wealth Management", "/wealth", "wealth".equals(activeNav), wealthItems);
        out.append("<a href=\"/about\" class=\"nav-link").append("about".equals(activeNav) ? " active" : "").append("\"")
                .append("about".equals(activeNav) ? " aria-current=\"page\"" : "").append(">About Us</a>");
        out.append("</nav>");
        out.append("</div>");

        out.append("<div class=\"auth-nav-right\">");
        out.append("<a href=\"/services\" class=\"nav-pill-btn\">");
        out.append("<svg viewBox=\"0 0 24 24\" width=\"14\" height=\"14\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z\"/><circle cx=\"12\" cy=\"10\" r=\"3\"/></svg>");
        out.append("<span>Locate Us</span></a>");
        out.append("<a href=\"/support\" class=\"nav-link nav-help\">");
        out.append("<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><path d=\"M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3\"/><line x1=\"12\" y1=\"17\" x2=\"12.01\" y2=\"17\"/></svg>");
        out.append("<span>Help</span></a>");
        out.append("<button type=\"button\" class=\"auth-mobile-menu-btn\" id=\"auth-mobile-menu-btn\" aria-expanded=\"false\" aria-controls=\"auth-mobile-drawer\" aria-label=\"Open navigation menu\">");
        out.append("<svg viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\"><line x1=\"3\" y1=\"6\" x2=\"21\" y2=\"6\"/><line x1=\"3\" y1=\"12\" x2=\"21\" y2=\"12\"/><line x1=\"3\" y1=\"18\" x2=\"21\" y2=\"18\"/></svg>");
        out.append("</button>");
        out.append("</div>");
        out.append("</div>");

        // Mobile Drawer (only displayed below 860px when toggled)
        out.append("<div class=\"auth-mobile-drawer\" id=\"auth-mobile-drawer\" aria-hidden=\"true\">");
        out.append("<nav class=\"auth-mobile-nav\" aria-label=\"Mobile navigation\">");
        appendMobileGroup(out, "personal", "Personal", "/personal", "personal".equals(activeNav), personalItems);
        appendMobileGroup(out, "business", "Business", "/business", "business".equals(activeNav), businessItems);
        appendMobileGroup(out, "wealth", "Wealth", "/wealth", "wealth".equals(activeNav), wealthItems);
        out.append("<a href=\"/about\" class=\"auth-mobile-direct").append("about".equals(activeNav) ? " active" : "").append("\">")
                .append("<span>About Us</span><span class=\"mobile-chevron\">→</span></a>");
        out.append("</nav></div>");
        out.append("</header>");
        return out.toString();
    }

    private static void appendDropdown(StringBuilder out, String key, String label, String heading, String overviewHref,
                                       boolean active, List<NavMenuItem> items) {
        out.append("<div class=\"auth-nav-item\" data-nav-dropdown=\"").append(key).append("\">");
        out.append("<a href=\"").append(overviewHref).append("\" class=\"nav-link nav-dropdown-trigger").append(active ? " active" : "")
                .append("\"").append(active ? " aria-current=\"page\"" : "").append(">")
                .append(esc(label)).append("</a>");
        out.append("<div class=\"nav-dropdown-menu\" id=\"nav-menu-").append(key)
                .append("\" role=\"region\" aria-label=\"").append(esc(heading)).append("\" aria-hidden=\"true\">");
        out.append("<div class=\"nav-dropdown-header\">")
                .append("<span class=\"nav-dropdown-title\">").append(esc(heading)).append("</span>")
                .append("<a href=\"").append(overviewHref).append("\" class=\"nav-dropdown-overview\">Overview →</a>")
                .append("</div>");
        out.append("<div class=\"nav-dropdown-list\">");
        for (NavMenuItem item : items) {
            out.append("<a href=\"").append(item.href()).append("\" class=\"nav-dropdown-item\">")
                    .append("<div class=\"nav-item-top\"><strong>").append(esc(item.label())).append("</strong>");
            if (item.badge() != null) {
                out.append("<span class=\"nav-soon-badge\">").append(esc(item.badge())).append("</span>");
            }
            out.append("</div><small>").append(esc(item.description())).append("</small></a>");
        }
        out.append("</div></div></div>");
    }

    private static void appendMobileGroup(StringBuilder out, String key, String label, String overviewHref,
                                          boolean active, List<NavMenuItem> items) {
        out.append("<div class=\"auth-mobile-group\" data-mobile-group=\"").append(key).append("\">");
        out.append("<button type=\"button\" class=\"auth-mobile-trigger").append(active ? " active" : "")
                .append("\" aria-expanded=\"false\" aria-controls=\"mobile-panel-").append(key).append("\">")
                .append("<span>").append(esc(label)).append("</span>")
                .append("<svg class=\"mobile-chevron-svg\" viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><polyline points=\"6 9 12 15 18 9\"/></svg>")
                .append("</button>");
        out.append("<div class=\"auth-mobile-panel\" id=\"mobile-panel-").append(key).append("\" aria-hidden=\"true\">");
        out.append("<a href=\"").append(overviewHref).append("\" class=\"auth-mobile-link auth-mobile-overview\">")
                .append("<strong>").append(esc(label)).append(" Overview →</strong></a>");
        for (NavMenuItem item : items) {
            out.append("<a href=\"").append(item.href()).append("\" class=\"auth-mobile-link\">")
                    .append("<div class=\"nav-item-top\"><span>").append(esc(item.label())).append("</span>");
            if (item.badge() != null) {
                out.append("<span class=\"nav-soon-badge\">").append(esc(item.badge())).append("</span>");
            }
            out.append("</div><small>").append(esc(item.description())).append("</small></a>");
        }
        out.append("</div></div>");
    }

    public static String personalPage(BankingContext ctx, boolean authenticated) {
        BigDecimal fd6 = ctx.deposits().fdRateForTenure(6);
        BigDecimal fd12 = ctx.deposits().fdRateForTenure(12);
        BigDecimal fd36 = ctx.deposits().fdRateForTenure(36);
        BigDecimal fd60 = ctx.deposits().fdRateForTenure(60);
        BigDecimal rdRate = ctx.deposits().rdDefaultRate();

        StringBuilder out = new StringBuilder("<div class=\"auth-viewport\">");
        out.append(authTopbar("personal", authenticated));
        out.append("<main class=\"info-page-stage\">");

        out.append("<section class=\"info-hero-card\">")
                .append("<div class=\"hero-accent-bar\"></div>")
                .append("<p class=\"info-eyebrow\">PERSONAL BANKING · AVENOR BANK</p>")
                .append("<h1 class=\"info-headline\">Everyday banking built for <span class=\"cyan-highlight\">simplicity.</span></h1>")
                .append("<p class=\"info-lead\">Open high-clarity Savings and Current accounts, grow balances with Fixed &amp; Recurring Deposits, access flexible loans, and move money seamlessly with PIN-verified security.</p>")
                .append("<div class=\"info-cta-row\">")
                .append(authenticated
                        ? "<a href=\"/dashboard\" class=\"button auth-royal-btn\"><span>Go to Dashboard</span> <span class=\"btn-arrow\">→</span></a><a href=\"/services\" class=\"nav-pill-btn\">All Banking Services</a>"
                        : "<a href=\"/register\" class=\"button auth-royal-btn\"><span>Open a Personal Account</span> <span class=\"btn-arrow\">→</span></a><a href=\"/login\" class=\"nav-pill-btn\">Sign In to Internet Banking</a>")
                .append("</div></section>");

        out.append("<section class=\"info-section-grid\">");

        // Savings Accounts
        out.append("<article id=\"savings\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ACCOUNTS</span><span class=\"info-badge-live\">Available Now</span></div>")
                .append("<h2>Savings Accounts</h2>")
                .append("<p>Earn an indicative <strong>3.50% p.a.</strong> interest on your daily balances with instant digital onboarding, ₹500.00 minimum balance, and full Transaction PIN protection.</p>")
                .append("<ul class=\"info-list\"><li>Instant account number &amp; Customer ID generation</li><li>Downloadable PDF, CSV, and Excel statements</li><li>Integrated with UPI, Bill Pay, and FD/RD booking</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/open-account?type=SAVINGS\" class=\"button\">Open Savings Account →</a>"
                        : "<a href=\"/register\" class=\"button\">Open Savings Account →</a><a href=\"/login\" class=\"button secondary\">Sign In</a>")
                .append("</div></article>");

        // Current Accounts
        out.append("<article id=\"current\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ACCOUNTS</span><span class=\"info-badge-live\">Zero Minimum</span></div>")
                .append("<h2>Current Accounts</h2>")
                .append("<p>Designed for frequent personal or professional cashflows with <strong>₹0.00 minimum balance</strong>, unlimited deposits/withdrawals within daily limits, and real-time ledger tracking.</p>")
                .append("<ul class=\"info-list\"><li>Zero minimum balance requirement</li><li>Supports high-volume transfers &amp; scheduled payouts</li><li>Pair 1 Savings + 1 Current account per Customer ID</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/open-account?type=CURRENT\" class=\"button\">Open Current Account →</a>"
                        : "<a href=\"/register\" class=\"button\">Open Current Account →</a><a href=\"/login\" class=\"button secondary\">Sign In</a>")
                .append("</div></article>");

        // Deposits
        out.append("<article id=\"deposits\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">DEPOSITS</span><span class=\"info-badge-live\">Up to ").append(fd60).append("% p.a.</span></div>")
                .append("<h2>Fixed &amp; Recurring Deposits</h2>")
                .append("<p>Lock in guaranteed returns with quarterly-compounded Fixed Deposits or build disciplined monthly savings with Recurring Deposits (").append(rdRate).append("% p.a.).</p>")
                .append("<div class=\"info-rate-strip\">")
                .append("<div><span>6 Months</span><strong>").append(fd6).append("%</strong></div>")
                .append("<div><span>12 Months</span><strong>").append(fd12).append("%</strong></div>")
                .append("<div><span>36 Months</span><strong>").append(fd36).append("%</strong></div>")
                .append("<div><span>60 Months</span><strong>").append(fd60).append("%</strong></div>")
                .append("</div>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/fd-rd\" class=\"button\">Book FD / RD →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Book FD / RD →</a>")
                .append("</div></article>");

        // Loans with interactive EMI estimator
        out.append("<article id=\"loans\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">CREDIT</span><span class=\"info-badge-live\">From 8.50% p.a.</span></div>")
                .append("<h2>Personal, Home &amp; Education Loans</h2>")
                .append("<p>Transparent reducing-balance interest rates: Home Loans (8.50%), Education (9.25%), Vehicle (9.75%), and Personal Loans (12.50%) with instant EMI calculation.</p>")
                .append("<div class=\"info-calc-box\">")
                .append("<div class=\"info-calc-grid\">")
                .append("<label>Principal (₹)<input id=\"emi-p\" type=\"number\" min=\"10000\" value=\"300000\"></label>")
                .append("<label>Rate (% p.a.)<input id=\"emi-r\" type=\"number\" min=\"1\" max=\"36\" step=\"0.05\" value=\"12.50\"></label>")
                .append("<label>Months<input id=\"emi-n\" type=\"number\" min=\"3\" max=\"360\" value=\"24\"></label>")
                .append("</div>")
                .append("<div class=\"info-calc-row\"><button type=\"button\" id=\"calc-emi-btn\" class=\"button secondary\">Calculate EMI</button>")
                .append("<span id=\"emi-result\" class=\"info-calc-out\">Adjust values to estimate monthly EMI.</span></div>")
                .append("</div>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/loans\" class=\"button\">Apply for a Loan →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Apply →</a>")
                .append("</div></article>");

        // Cards
        out.append("<article id=\"cards\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">CARDS &amp; FX</span><span class=\"info-badge-live\">Instant Controls</span></div>")
                .append("<h2>Credit, Debit Cards &amp; Forex</h2>")
                .append("<p>Choose from Classic, Gold, and Platinum Credit Cards or manage Debit Card daily limits, online/international toggles, and multi-currency Forex conversions.</p>")
                .append("<ul class=\"info-list\"><li>Real-time card freeze &amp; per-transaction spending caps</li><li>Instant bill settlement from your active account</li><li>Live INR ↔ USD / EUR / GBP / AED forex simulation</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/credit-cards\" class=\"button\">Credit Cards →</a><a href=\"/cards-forex\" class=\"button secondary\">Debit &amp; Forex</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Manage Cards →</a>")
                .append("</div></article>");

        // Payments
        out.append("<article id=\"payments\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">PAYMENTS</span><span class=\"info-badge-live\">24×7 Instant</span></div>")
                .append("<h2>Payments, UPI &amp; Transfers</h2>")
                .append("<p>Send money across accounts with recipient verification, create <code>@simbank</code> UPI IDs with QR payloads, pay utility bills, or automate recurring transfers.</p>")
                .append("<ul class=\"info-list\"><li>PIN-authorized internal transfers &amp; beneficiary directory</li><li>Scheduled recurring transfers (Daily / Weekly / Monthly)</li><li>Electricity, mobile, broadband, gas &amp; DTH billers</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/pay\" class=\"button\">Open Payments Hub →</a><a href=\"/upi\" class=\"button secondary\">BHIM UPI</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Pay →</a>")
                .append("</div></article>");

        out.append("</section></main></div>");
        return out.toString();
    }

    public static String businessPage(BankingContext ctx, boolean authenticated) {
        StringBuilder out = new StringBuilder("<div class=\"auth-viewport\">");
        out.append(authTopbar("business", authenticated));
        out.append("<main class=\"info-page-stage\">");

        out.append("<section class=\"info-hero-card\">")
                .append("<div class=\"hero-accent-bar\"></div>")
                .append("<p class=\"info-eyebrow\">BUSINESS BANKING · AVENOR BANK</p>")
                .append("<h1 class=\"info-headline\">Built for growing <span class=\"cyan-highlight\">enterprises.</span></h1>")
                .append("<p class=\"info-lead\">Streamline commercial cashflows with Zero-Minimum Current Accounts, scheduled vendor payouts, UPI collections, and upcoming institutional treasury tools.</p>")
                .append("<div class=\"info-cta-row\">")
                .append(authenticated
                        ? "<a href=\"/open-account?type=CURRENT\" class=\"button auth-royal-btn\"><span>Open Business Current Account</span> <span class=\"btn-arrow\">→</span></a><a href=\"/pay\" class=\"nav-pill-btn\">Payments Hub</a>"
                        : "<a href=\"/register\" class=\"button auth-royal-btn\"><span>Get Started</span> <span class=\"btn-arrow\">→</span></a><a href=\"/login\" class=\"nav-pill-btn\">Business Sign In</a>")
                .append("</div></section>");

        out.append("<section class=\"info-section-grid\">");

        // Business Accounts
        out.append("<article id=\"accounts\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ACCOUNTS</span><span class=\"info-badge-live\">Available Now</span></div>")
                .append("<h2>Business Current Accounts</h2>")
                .append("<p>Zero-minimum-balance Current Accounts engineered for daily receivables, vendor disbursements, and transparent audit-ready accounting.</p>")
                .append("<ul class=\"info-list\"><li>₹0.00 minimum balance with full statement exports (PDF / CSV / XLSX)</li><li>Instant recipient name verification before disbursement</li><li>Transaction alerts &amp; real-time fraud rule screening</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/open-account?type=CURRENT\" class=\"button\">Open Current Account →</a>"
                        : "<a href=\"/register\" class=\"button\">Open Current Account →</a>")
                .append("</div></article>");

        // Corporate Banking
        out.append("<article id=\"corporate\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">CORPORATE</span><span class=\"info-badge-soon\">Coming Soon</span></div>")
                .append("<h2>Corporate Banking &amp; Treasury</h2>")
                .append("<p>Multi-entity liquidity sweeps, maker-checker approval workflows, and FX hedging desks for mid-market and enterprise treasuries.</p>")
                .append("<ul class=\"info-list\"><li>Live today: Double-entry ledger reconciliation &amp; audit trails</li><li>Live today: Multi-currency Forex simulation (USD, EUR, GBP, AED)</li><li>Coming soon: Multi-signatory corporate approval matrix</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/cards-forex\" class=\"button secondary\">Explore Forex Desk →</a>"
                        : "<a href=\"/about#security\" class=\"button secondary\">View Security &amp; Audit →</a>")
                .append("</div></article>");

        // Business Loans
        out.append("<article id=\"loans\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">FINANCING</span><span class=\"info-badge-soon\">MSME Line Coming Soon</span></div>")
                .append("<h2>Business Loans &amp; Working Capital</h2>")
                .append("<p>Plan expansion capital and term repayments with our reducing-balance EMI engine. Dedicated MSME overdraft &amp; invoice discounting lines are launching soon.</p>")
                .append("<div class=\"info-calc-box\">")
                .append("<div class=\"info-calc-grid\">")
                .append("<label>Loan Amount (₹)<input id=\"emi-p\" type=\"number\" min=\"10000\" value=\"1000000\"></label>")
                .append("<label>Indicative Rate (%)<input id=\"emi-r\" type=\"number\" min=\"1\" max=\"36\" step=\"0.05\" value=\"11.25\"></label>")
                .append("<label>Tenure (Months)<input id=\"emi-n\" type=\"number\" min=\"3\" max=\"360\" value=\"36\"></label>")
                .append("</div>")
                .append("<div class=\"info-calc-row\"><button type=\"button\" id=\"calc-emi-btn\" class=\"button secondary\">Estimate Business EMI</button>")
                .append("<span id=\"emi-result\" class=\"info-calc-out\">Estimate monthly commercial repayment.</span></div>")
                .append("</div>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/loans\" class=\"button\">View Loan Portal →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In for Credit Portal →</a>")
                .append("</div></article>");

        // Payments
        out.append("<article id=\"payments\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">DISBURSEMENTS</span><span class=\"info-badge-live\">Available Now</span></div>")
                .append("<h2>Business Payments &amp; Payouts</h2>")
                .append("<p>Pay suppliers, utilities, and recurring vendors reliably using beneficiary management, scheduled recurring transfers, and idempotent payment execution.</p>")
                .append("<ul class=\"info-list\"><li>Saved &amp; verified vendor beneficiaries with daily caps</li><li>Automated recurring schedules (Daily / Weekly / Monthly)</li><li>Instant PDF payment receipts for bookkeeping</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/scheduled-transfers\" class=\"button\">Scheduled Payouts →</a><a href=\"/send-money\" class=\"button secondary\">Send Money</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In for Payments →</a>")
                .append("</div></article>");

        // Collections
        out.append("<article id=\"collections\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">RECEIVABLES</span><span class=\"info-badge-soon\">e-NACH Coming Soon</span></div>")
                .append("<h2>Collections &amp; Receivables</h2>")
                .append("<p>Issue instant collect requests via <code>@simbank</code> UPI IDs today. Automated Virtual Account Numbers (VAN) and e-NACH recurring mandates are coming soon.</p>")
                .append("<ul class=\"info-list\"><li>Live today: Instant UPI Collect Requests &amp; transaction tracking</li><li>Coming soon: Client-specific Virtual Accounts for reconciliation</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/upi\" class=\"button\">Open UPI Collections →</a>"
                        : "<a href=\"/login\" class=\"button secondary\">Sign In to Use UPI Collect →</a>")
                .append("</div></article>");

        // Merchant Services
        out.append("<article id=\"merchant\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ACQUIRING</span><span class=\"info-badge-soon\">Coming Soon</span></div>")
                .append("<h2>Merchant Services &amp; QR</h2>")
                .append("<p>Unified QR payments, smart POS terminals, and API checkout webhooks designed for seamless retail and online settlements.</p>")
                .append("<ul class=\"info-list\"><li>Live today: Generate <code>@simbank</code> UPI QR payment payloads</li><li>Coming soon: T+1 automated merchant settlement ledger &amp; webhooks</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/upi\" class=\"button secondary\">Generate UPI QR →</a>"
                        : "<a href=\"/support\" class=\"button secondary\">Request Merchant Onboarding →</a>")
                .append("</div></article>");

        out.append("</section></main></div>");
        return out.toString();
    }

    public static String wealthPage(BankingContext ctx, boolean authenticated) {
        BigDecimal fd6 = ctx.deposits().fdRateForTenure(6);
        BigDecimal fd12 = ctx.deposits().fdRateForTenure(12);
        BigDecimal fd24 = ctx.deposits().fdRateForTenure(24);
        BigDecimal fd36 = ctx.deposits().fdRateForTenure(36);
        BigDecimal fd60 = ctx.deposits().fdRateForTenure(60);
        BigDecimal rdRate = ctx.deposits().rdDefaultRate();
        List<MutualFundService.MutualFund> funds = ctx.mutualFunds().catalogue();

        StringBuilder out = new StringBuilder("<div class=\"auth-viewport\">");
        out.append(authTopbar("wealth", authenticated));
        out.append("<main class=\"info-page-stage\">");

        out.append("<section class=\"info-hero-card\">")
                .append("<div class=\"hero-accent-bar\"></div>")
                .append("<p class=\"info-eyebrow\">WEALTH MANAGEMENT · AVENOR BANK</p>")
                .append("<h1 class=\"info-headline\">Grow and preserve your <span class=\"cyan-highlight\">wealth.</span></h1>")
                .append("<p class=\"info-lead\">Combine stable Fixed Deposits with curated Mutual Funds, automated monthly SIPs, real-time portfolio cashflow intelligence, and tax-ready reporting.</p>")
                .append("<div class=\"info-cta-row\">")
                .append(authenticated
                        ? "<a href=\"/mutual-funds\" class=\"button auth-royal-btn\"><span>Open Mutual Funds &amp; SIP</span> <span class=\"btn-arrow\">→</span></a><a href=\"/my-money\" class=\"nav-pill-btn\">My Money Portfolio</a>"
                        : "<a href=\"/register\" class=\"button auth-royal-btn\"><span>Start Investing</span> <span class=\"btn-arrow\">→</span></a><a href=\"/login\" class=\"nav-pill-btn\">Sign In to Portfolio</a>")
                .append("</div></section>");

        out.append("<section class=\"info-section-grid\">");

        // Fixed Deposits
        out.append("<article id=\"fixed-deposits\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">TERM DEPOSITS</span><span class=\"info-badge-live\">Up to ").append(fd60).append("% p.a.</span></div>")
                .append("<h2>Fixed &amp; Recurring Deposits</h2>")
                .append("<p>Quarterly-compounded Fixed Deposits starting from ₹1,000 and Recurring Deposits at <strong>").append(rdRate).append("% p.a.</strong> with instant premature closure flexibility.</p>")
                .append("<div class=\"info-rate-strip five-col\">")
                .append("<div><span>6M</span><strong>").append(fd6).append("%</strong></div>")
                .append("<div><span>12M</span><strong>").append(fd12).append("%</strong></div>")
                .append("<div><span>24M</span><strong>").append(fd24).append("%</strong></div>")
                .append("<div><span>36M</span><strong>").append(fd36).append("%</strong></div>")
                .append("<div><span>60M</span><strong>").append(fd60).append("%</strong></div>")
                .append("</div>")
                .append("<div class=\"info-calc-box\">")
                .append("<div class=\"info-calc-grid\">")
                .append("<label>Deposit (₹)<input id=\"fd-calc-p\" type=\"number\" min=\"1000\" value=\"100000\"></label>")
                .append("<label>Rate (% p.a.)<input id=\"fd-calc-r\" type=\"number\" min=\"1\" max=\"20\" step=\"0.05\" value=\"").append(fd12).append("\"></label>")
                .append("<label>Months<select id=\"fd-calc-m\"><option value=\"6\">6 Months</option><option value=\"12\" selected>12 Months</option><option value=\"24\">24 Months</option><option value=\"36\">36 Months</option><option value=\"60\">60 Months</option></select></label>")
                .append("</div>")
                .append("<div class=\"info-calc-row\"><button type=\"button\" id=\"calc-fd-btn\" class=\"button secondary\">Preview Maturity</button>")
                .append("<span id=\"fd-calc-result\" class=\"info-calc-out\">Quarterly compounded maturity preview.</span></div>")
                .append("</div>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/fd-rd\" class=\"button\">Open Fixed Deposit →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Book FD →</a>")
                .append("</div></article>");

        // Mutual Funds
        out.append("<article id=\"mutual-funds\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">MUTUAL FUNDS</span><span class=\"info-badge-live\">").append(funds.size()).append(" Funds Live</span></div>")
                .append("<h2>Mutual Funds &amp; Monthly SIP</h2>")
                .append("<p>Invest lumpsum or start a Systematic Investment Plan (SIP) from ₹500 across Equity, Debt, and Hybrid funds with live unit accounting.</p>");
        if (!funds.isEmpty()) {
            out.append("<div class=\"info-mini-table\"><table><thead><tr><th>Fund</th><th>Category</th><th>NAV</th><th>1Y</th></tr></thead><tbody>");
            int count = Math.min(4, funds.size());
            for (int i = 0; i < count; i++) {
                var f = funds.get(i);
                out.append("<tr><td><strong>").append(esc(f.name())).append("</strong></td><td>").append(esc(f.category()))
                        .append("</td><td>₹").append(f.nav()).append("</td><td class=\"credit-txt\">+").append(f.oneYearReturn()).append("%</td></tr>");
            }
            out.append("</tbody></table></div>");
        }
        out.append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/mutual-funds\" class=\"button\">Explore Funds &amp; SIP →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to Invest →</a>")
                .append("</div></article>");

        // Investments
        out.append("<article id=\"investments\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">INVESTMENTS</span><span class=\"info-badge-live\">Multi-Asset</span></div>")
                .append("<h2>Investment Solutions</h2>")
                .append("<p>Build balanced portfolios blending guaranteed-yield term deposits with market-linked mutual funds. Sovereign Gold Bonds &amp; Corporate Bond desks are coming soon.</p>")
                .append("<ul class=\"info-list\"><li>Live today: Mutual Fund lumpsum &amp; automated SIP schedules</li><li>Live today: Fixed &amp; Recurring Deposits with transparent yields</li><li>Coming soon: Sovereign Bonds, ETFs &amp; Gold Savings</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/mutual-funds\" class=\"button\">Start Investing →</a><a href=\"/fd-rd\" class=\"button secondary\">Term Deposits</a>"
                        : "<a href=\"/register\" class=\"button\">Create Account to Invest →</a>")
                .append("</div></article>");

        // Portfolio Overview
        out.append("<article id=\"portfolio\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ANALYTICS</span><span class=\"info-badge-live\">Real-Time</span></div>")
                .append("<h2>Portfolio Overview (My Money)</h2>")
                .append("<p>Monitor net account balances, income vs. expenditure trends, bill spending, and mutual fund P&amp;L in a unified visual dashboard.</p>")
                .append("<ul class=\"info-list\"><li>7, 30, and 90-day interactive inflow/outflow charts</li><li>Account-wise balance breakdown &amp; privacy eye toggle</li><li>Real-time unit valuation &amp; P&amp;L tracking</li></ul>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/my-money\" class=\"button\">Open My Money →</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In to View Portfolio →</a>")
                .append("</div></article>");

        // Financial Planning
        out.append("<article id=\"planning\" class=\"info-card info-card-wide\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">PLANNING &amp; TAX</span><span class=\"info-badge-soon\">Advisor Desk Coming Soon</span></div>")
                .append("<h2>Financial Planning &amp; Tax Estimates</h2>")
                .append("<p>Estimate annual taxable interest across Savings, FD, and RD accounts, download annual PDF/CSV/XLSX statements, and plan long-term wealth goals. One-on-one Private Wealth Advisor consultations are coming soon.</p>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/tax-reports\" class=\"button\">View Tax &amp; Reports →</a><a href=\"/statement\" class=\"button secondary\">Statement Builder</a>"
                        : "<a href=\"/login\" class=\"button\">Sign In for Tax Summary →</a><a href=\"/about\" class=\"button secondary\">About AVENOR Wealth</a>")
                .append("</div></article>");

        out.append("</section></main></div>");
        return out.toString();
    }

    public static String aboutPage(boolean authenticated) {
        StringBuilder out = new StringBuilder("<div class=\"auth-viewport\">");
        out.append(authTopbar("about", authenticated));
        out.append("<main class=\"info-page-stage\">");

        out.append("<section class=\"info-hero-card\">")
                .append("<div class=\"hero-accent-bar\"></div>")
                .append("<p class=\"info-eyebrow\">ABOUT AVENOR BANK · BANKING BEYOND BOUNDARIES</p>")
                .append("<h1 class=\"info-headline\">Trustworthy digital banking, <span class=\"cyan-highlight\">reimagined.</span></h1>")
                .append("<p class=\"info-lead\">AVENOR BANK is a modern digital banking platform uniting personal accounts, commercial payments, wealth management, and institutional-grade risk controls in one unified experience.</p>")
                .append("<div class=\"about-metrics-row\">")
                .append("<div class=\"about-metric\"><strong>20+</strong><span>Integrated Banking Modules</span></div>")
                .append("<div class=\"about-metric\"><strong>24×7</strong><span>Real-Time Fraud Monitoring</span></div>")
                .append("<div class=\"about-metric\"><strong>100%</strong><span>Double-Entry Ledger Parity</span></div>")
                .append("<div class=\"about-metric\"><strong>256-Bit</strong><span>TLS &amp; Salted Cryptographic Auth</span></div>")
                .append("</div>")
                .append("<div class=\"info-cta-row\" style=\"margin-top:22px\">")
                .append(authenticated
                        ? "<a href=\"/dashboard\" class=\"button auth-royal-btn\"><span>Go to Dashboard</span> <span class=\"btn-arrow\">→</span></a><a href=\"/services\" class=\"nav-pill-btn\">All Services</a>"
                        : "<a href=\"/login\" class=\"button auth-royal-btn\"><span>← Back to Sign In</span></a><a href=\"/register\" class=\"nav-pill-btn\">Open an Account</a>")
                .append("</div></section>");

        out.append("<section class=\"info-section-grid\">");

        // Mission & Vision
        out.append("<article class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">PURPOSE</span></div>")
                .append("<h2>Our Mission</h2>")
                .append("<p>To make banking simpler, clearer, and safer for every customer—combining intuitive digital onboarding, instant account control, and transparent financial insights without friction.</p>")
                .append("</article>");

        out.append("<article class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">DIRECTION</span></div>")
                .append("<h2>Our Vision</h2>")
                .append("<p>To build the benchmark digital banking architecture where individuals, businesses, and wealth builders operate seamlessly across borders with uncompromising security and auditability.</p>")
                .append("</article>");

        // Core Services
        out.append("<article class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">ECOSYSTEM</span></div>")
                .append("<h2>Comprehensive Banking Services</h2>")
                .append("<p>Explore our full suite of personal accounts, deposits, loans, credit &amp; debit cards, UPI, bill payments, mutual funds, and business payment workflows.</p>")
                .append("<div class=\"info-card-actions\">")
                .append("<a href=\"/personal\" class=\"button secondary\">Personal</a>")
                .append("<a href=\"/business\" class=\"button secondary\">Business</a>")
                .append("<a href=\"/wealth\" class=\"button secondary\">Wealth</a>")
                .append("</div></article>");

        // Security Commitments
        out.append("<article id=\"security\" class=\"info-card\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">TRUST &amp; SAFETY</span><span class=\"info-badge-live\">Verified Architecture</span></div>")
                .append("<h2>Security Commitments</h2>")
                .append("<ul class=\"info-list\">")
                .append("<li><strong>Cryptographic Protection:</strong> Salted password &amp; Transaction PIN hashing with strict role separation and CSRF-protected forms.</li>")
                .append("<li><strong>Active Session Governance:</strong> Automatic session rotation on sign-in, 30-minute idle expiry, and instant revocation across devices on password change.</li>")
                .append("<li><strong>Real-Time Risk Scoring:</strong> Automated fraud rule engine screening large amounts, rapid velocity, and unusual activity with administrator audit logs.</li>")
                .append("<li><strong>Ledger Integrity:</strong> Double-entry accounting with automated reconciliation checks and RBI-compliant KYC verification.</li>")
                .append("</ul></article>");

        // Contact Details
        out.append("<article id=\"contact\" class=\"info-card info-card-wide\">")
                .append("<div class=\"info-card-head\"><span class=\"info-pill\">GET IN TOUCH</span><span class=\"info-badge-live\">24×7 Support</span></div>")
                .append("<h2>Contact AVENOR BANK</h2>")
                .append("<div class=\"about-contact-grid\">")
                .append("<div><strong>Corporate Headquarters</strong><p>AVENOR BANK Tower, Plot C-42, Bandra Kurla Complex, Mumbai 400051</p></div>")
                .append("<div><strong>Customer Care &amp; Support</strong><p>Toll-Free: +91 1800-209-2836<br>Email: support@avenorbank.example</p></div>")
                .append("<div><strong>Security &amp; Grievance Desk</strong><p>24×7 Fraud Reporting &amp; Dispute Resolution<br>grievance@avenorbank.example</p></div>")
                .append("</div>")
                .append("<div class=\"info-card-actions\">")
                .append(authenticated
                        ? "<a href=\"/support\" class=\"button\">Open Support Desk →</a><a href=\"/safety-centre\" class=\"button secondary\">Safety Centre</a>"
                        : "<a href=\"/register\" class=\"button\">Create Customer Account →</a><a href=\"/login\" class=\"button secondary\">Sign In</a>")
                .append("</div></article>");

        out.append("</section></main></div>");
        return out.toString();
    }
}
