package com.example.bank.web;

import com.example.bank.model.Role;
import com.example.bank.service.UserPrincipal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Shared HTML layout, navigation, security escaping, and UI components for the AVENOR BANK interface. */
public final class WebUi {
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm")
            .withZone(ZoneId.systemDefault());

    private WebUi() { }

    public static String page(String title, String activePath, UserPrincipal user, String displayName,
                              int unreadNotifs, String csrfToken, String notice, String error, String contentHtml) {
        StringBuilder out = new StringBuilder();
        out.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(esc(title)).append(" · AVENOR BANK</title>")
                .append("<link rel=\"icon\" type=\"image/png\" href=\"/assets/avenor-symbol.png\">")
                .append("<link rel=\"stylesheet\" href=\"/assets/app.css?v=").append(com.example.bank.WebBankingApp.ASSET_VERSION).append("\">")
                .append("<script defer src=\"/assets/app.js?v=").append(com.example.bank.WebBankingApp.ASSET_VERSION).append("\"></script>")
                .append("</head><body>");

        if (user != null) {
            out.append("<div class=\"app-layout dashboard-layout\">");
            out.append(sidebar(activePath, user));
            out.append("<div class=\"sidebar-backdrop\" id=\"sidebar-backdrop\"></div>");
            out.append("<div class=\"main-shell\">");
            out.append(topbar(user, displayName, unreadNotifs, csrfToken, title, activePath));
            out.append("<main class=\"dashboard-content main-scroll-body\" id=\"main-content\">");
            if (notice != null && !notice.isBlank()) {
                out.append("<div class=\"alert toast\" role=\"status\" aria-live=\"polite\">").append(esc(notice)).append("</div>");
            }
            if (error != null && !error.isBlank()) {
                out.append("<div class=\"alert error toast\" role=\"alert\" aria-live=\"assertive\">").append(esc(error)).append("</div>");
            }
            out.append(breadcrumb(activePath, title));
            out.append(contentHtml);
            out.append(footerHtml());
            out.append("</main>");
            out.append("</div>"); // .main-shell
            out.append("</div>"); // .app-layout
            out.append(bottomNav(activePath));
        } else {
            out.append("<div class=\"auth-wrapper\">");
            if (notice != null && !notice.isBlank()) {
                out.append("<div class=\"alert\" role=\"status\">").append(esc(notice)).append("</div>");
            }
            if (error != null && !error.isBlank()) {
                out.append("<div class=\"alert error\" role=\"alert\">").append(esc(error)).append("</div>");
            }
            out.append(contentHtml);
            out.append("</div>");
        }

        out.append("<dialog id=\"confirm-dialog\" class=\"confirm-dialog\" aria-labelledby=\"confirm-title\">")
                .append("<p class=\"eyebrow\">SECURITY VERIFICATION</p>")
                .append("<h2 id=\"confirm-title\">Confirm action</h2>")
                .append("<p id=\"confirm-message\"></p>")
                .append("<div class=\"dialog-actions\">")
                .append("<button type=\"button\" class=\"button secondary\" data-confirm-cancel>Cancel</button>")
                .append("<button type=\"button\" class=\"button\" data-confirm-accept>Confirm</button>")
                .append("</div></dialog>");
        out.append("<script src=\"/assets/app.js\"></script></body></html>");
        return out.toString();
    }

    private static String topbar(UserPrincipal user, String displayName, int unreadNotifs, String csrfToken, String title, String activePath) {
        String name = (displayName == null || displayName.isBlank()) ? user.username() : displayName;
        String initials = initials(name);
        return "<header class=\"page-head app-topbar\">" +
                "<div class=\"topbar-left\">" +
                "<button type=\"button\" id=\"mobile-sidebar-toggle\" class=\"mobile-toggle-btn\" aria-label=\"Open navigation menu\" title=\"Menu\">" +
                "<svg class=\"btn-icon-svg\" viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\"><line x1=\"3\" y1=\"12\" x2=\"21\" y2=\"12\"/><line x1=\"3\" y1=\"6\" x2=\"21\" y2=\"6\"/><line x1=\"3\" y1=\"18\" x2=\"21\" y2=\"18\"/></svg>" +
                "</button>" +
                "<a href=\"/dashboard\" class=\"mobile-topbar-brand\" aria-label=\"AVENOR BANK Home\" title=\"AVENOR BANK\">" +
                "<img src=\"/assets/avenor-symbol.png\" alt=\"AVENOR BANK\" class=\"mobile-topbar-logo\">" +
                "</a>" +
                "<div class=\"topbar-title-wrap\">" +
                "<h1 class=\"topbar-page-label\">" + esc(title) + "</h1>" +
                "</div>" +
                "</div>" +
                "<div class=\"topbar-actions\">" +
                "<button type=\"button\" id=\"balance-eye-toggle\" class=\"button secondary topbar-btn\" aria-pressed=\"false\" title=\"Show or hide balances\" aria-label=\"Toggle balance visibility\">" +
                "<svg class=\"btn-icon-svg eye-open\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\"><path d=\"M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg>" +
                "<svg class=\"btn-icon-svg eye-closed\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\" style=\"display:none;\"><path d=\"M9.88 9.88a3 3 0 1 0 4.24 4.24\"/><path d=\"M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68\"/><path d=\"M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61\"/><line x1=\"2\" y1=\"2\" x2=\"22\" y2=\"22\"/></svg>" +
                "<span class=\"btn-txt\">Hide balances</span>" +
                "</button>" +
                "<a href=\"/notifications\" class=\"button secondary topbar-btn notif-btn\" title=\"Notifications\" aria-label=\"Notifications\">" +
                "<svg class=\"btn-icon-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\"><path d=\"M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9\"/><path d=\"M10.3 21a1.94 1.94 0 0 0 3.4 0\"/></svg>" +
                "<span class=\"btn-txt\">Alerts</span>" +
                (unreadNotifs > 0 ? "<span class=\"notif-pill\">" + unreadNotifs + "</span>" : "") +
                "</a>" +
                "<button type=\"button\" id=\"theme-toggle\" class=\"button secondary topbar-btn\" aria-pressed=\"false\" title=\"Toggle dark mode\" aria-label=\"Toggle dark mode\">" +
                "<svg class=\"btn-icon-svg theme-icon theme-moon\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\"><path d=\"M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z\"/></svg>" +
                "<svg class=\"btn-icon-svg theme-icon theme-sun\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\" style=\"display:none;\"><circle cx=\"12\" cy=\"12\" r=\"5\"/><line x1=\"12\" y1=\"1\" x2=\"12\" y2=\"3\"/><line x1=\"12\" y1=\"21\" x2=\"12\" y2=\"23\"/><line x1=\"4.22\" y1=\"4.22\" x2=\"5.64\" y2=\"5.64\"/><line x1=\"18.36\" y1=\"18.36\" x2=\"19.78\" y2=\"19.78\"/><line x1=\"1\" y1=\"12\" x2=\"3\" y2=\"12\"/><line x1=\"21\" y1=\"12\" x2=\"23\" y2=\"12\"/><line x1=\"4.22\" y1=\"19.78\" x2=\"5.64\" y2=\"18.36\"/><line x1=\"18.36\" y1=\"5.64\" x2=\"19.78\" y2=\"4.22\"/></svg>" +
                "<span class=\"btn-txt theme-label\">Dark mode</span>" +
                "</button>" +
                "<a href=\"/profile\" class=\"topbar-user-badge\" title=\"View Profile (" + esc(name) + ")\" aria-label=\"View Profile\">" +
                "<div class=\"avatar avatar-sm\" aria-hidden=\"true\">" + esc(initials) + "</div>" +
                "<div class=\"user-badge-text\"><span class=\"user-name\">" + esc(name) + "</span><span class=\"badge neutral badge-xs\">" + user.role() + "</span></div>" +
                "</a>" +
                "<form method=\"post\" action=\"/logout\" class=\"topbar-signout-form\" style=\"margin:0;display:inline-flex;\">" + csrf(csrfToken) +
                "<button type=\"submit\" class=\"button secondary topbar-btn signout-btn\" title=\"Sign out of your account\" aria-label=\"Sign out\">" +
                "<svg class=\"btn-icon-svg\" viewBox=\"0 0 24 24\" width=\"18\" height=\"18\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" aria-hidden=\"true\"><path d=\"M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4\"/><polyline points=\"16 17 21 12 16 7\"/><line x1=\"21\" y1=\"12\" x2=\"9\" y2=\"12\"/></svg>" +
                "<span class=\"btn-txt\">Sign out</span></button></form>" +
                "</div></header>";
    }

    private static String sidebar(String activePath, UserPrincipal user) {
        StringBuilder sb = new StringBuilder();
        sb.append("<aside class=\"sidebar\" id=\"app-sidebar\" aria-label=\"Primary navigation\">")
                .append("<div class=\"sidebar-header\">")
                .append("<a href=\"/dashboard\" class=\"sidebar-brand-box\">")
                .append("<img src=\"/assets/avenor-symbol.png\" alt=\"AVENOR\" class=\"sidebar-brand-symbol\">")
                .append("<div class=\"sidebar-brand-words\">")
                .append("<strong class=\"brand-title\">AVENOR BANK</strong>")
                .append("<small class=\"brand-motto\">BANKING BEYOND BOUNDARIES</small>")
                .append("</div></a>")
                .append("<button type=\"button\" id=\"sidebar-close-btn\" class=\"sidebar-close-btn\" aria-label=\"Close navigation\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\"><line x1=\"18\" y1=\"6\" x2=\"6\" y2=\"18\"/><line x1=\"6\" y1=\"6\" x2=\"18\" y2=\"18\"/></svg></button>")
                .append("</div>")
                .append("<div class=\"sidebar-scroll-container\">");

        // OVERVIEW
        sb.append("<p class=\"sidebar-label\">OVERVIEW</p><nav class=\"sidebar-nav\">");
        sb.append(navItem("/dashboard", "Dashboard", "dashboard", activePath));
        sb.append("</nav>");

        // BANKING
        sb.append("<p class=\"sidebar-label\">BANKING</p><nav class=\"sidebar-nav\">");
        sb.append(navItem("/accounts", "My Accounts", "accounts", activePath));
        sb.append(navItem("/open-account", "Open Account", "open-account", activePath));
        sb.append(navItem("/send-money", "Send Money", "send-money", activePath));
        sb.append(navItem("/deposit", "Deposit Money", "deposit", activePath));
        sb.append(navItem("/withdraw", "Withdraw Money", "withdraw", activePath));
        sb.append(navItem("/transactions", "Transaction Search", "transactions", activePath));
        sb.append(navItem("/statement", "Statements", "statement", activePath));
        sb.append(navItem("/beneficiaries", "Beneficiaries", "beneficiaries", activePath));
        sb.append(navItem("/scheduled-transfers", "Scheduled Transfers", "scheduled", activePath));
        sb.append("</nav>");

        // SERVICES
        sb.append("<p class=\"sidebar-label\">SERVICES</p><nav class=\"sidebar-nav\">");
        sb.append(navItem("/fd-rd", "FD / RD", "fd-rd", activePath));
        sb.append(navItem("/my-money", "My Money", "my-money", activePath));
        sb.append(navItem("/credit-cards", "Credit Cards", "credit-cards", activePath));
        sb.append(navItem("/loans", "Loans", "loans", activePath));
        sb.append(navItem("/insurance", "Insurance", "insurance", activePath));
        sb.append(navItem("/bill-pay", "Bill Pay & Recharge", "bill-pay", activePath));
        sb.append(navItem("/cards-forex", "Debit Card & Forex", "cards-forex", activePath));
        sb.append(navItem("/upi", "BHIM UPI Simulator", "upi", activePath));
        sb.append(navItem("/mutual-funds", "Mutual Funds & SIP", "mutual-funds", activePath));
        sb.append(navItem("/tax-reports", "Tax & Reports", "tax-reports", activePath));
        sb.append("</nav>");

        // SECURITY AND SUPPORT
        sb.append("<p class=\"sidebar-label\">SECURITY AND SUPPORT</p><nav class=\"sidebar-nav\">");
        sb.append(navItem("/safety-centre", "Safety Centre", "safety-centre", activePath));
        sb.append(navItem("/notifications", "Notifications", "notifications", activePath));
        sb.append(navItem("/profile", "My Profile", "profile", activePath));
        sb.append(navItem("/support", "Customer Support", "support", activePath));
        sb.append(navItem("/services", "All Services", "services", activePath));
        sb.append("</nav>");

        // ADMINISTRATION
        if (user.role() == Role.ADMIN) {
            sb.append("<p class=\"sidebar-label\">ADMINISTRATION</p><nav class=\"sidebar-nav\">");
            sb.append(navItem("/admin", "Admin Dashboard", "admin", activePath));
            sb.append(navItem("/admin/customers", "Customer Management", "admin-customers", activePath));
            sb.append(navItem("/admin/approvals", "Approvals Queue", "admin-approvals", activePath));
            sb.append(navItem("/reports", "Activity Reports", "reports", activePath));
            sb.append(navItem("/reconciliation", "Ledger Reconciliation", "reconciliation", activePath));
            sb.append(navItem("/admin/audit", "Audit & Settings", "audit", activePath));
            sb.append("</nav>");
        }

        sb.append("</div>"); // .sidebar-scroll-container
        sb.append("<div class=\"sidebar-footer\">")
                .append("<div class=\"sidebar-footer-brand\">")
                .append("<span class=\"badge sidebar-role\">").append(user.role()).append("</span>")
                .append("<small>AVENOR BANK Platform</small>")
                .append("</div></div></aside>");
        return sb.toString();
    }

    private static String navItem(String href, String label, String iconName, String activePath) {
        boolean active = href.equals(activePath) || ("/dashboard".equals(href) && "/".equals(activePath));
        return "<a href=\"" + href + "\"" + (active ? " class=\"active\" aria-current=\"page\"" : "") + ">" +
                "<span class=\"nav-icon-span\">" + svgIcon(iconName) + "</span>" +
                "<span class=\"nav-label-span\">" + esc(label) + "</span></a>";
    }

    private static String svgIcon(String name) {
        return switch (name) {
            case "dashboard" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"7\" height=\"9\" x=\"3\" y=\"3\" rx=\"1\"/><rect width=\"7\" height=\"5\" x=\"14\" y=\"3\" rx=\"1\"/><rect width=\"7\" height=\"9\" x=\"14\" y=\"12\" rx=\"1\"/><rect width=\"7\" height=\"5\" x=\"3\" y=\"16\" rx=\"1\"/></svg>";
            case "accounts" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 7V4a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v4h-3a2 2 0 0 0 0 4h3a1 1 0 0 0 1-1v-2a1 1 0 0 0-1-1\"/><path d=\"M3 5v14a2 2 0 0 0 2 2h15a1 1 0 0 0 1-1v-4\"/></svg>";
            case "open-account" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/><line x1=\"8\" y1=\"12\" x2=\"16\" y2=\"12\"/></svg>";
            case "send-money" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"22\" y1=\"2\" x2=\"11\" y2=\"13\"/><polygon points=\"22 2 15 22 11 13 2 9 22 2\"/></svg>";
            case "deposit" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"8 12 12 16 16 12\"/><line x1=\"12\" y1=\"8\" x2=\"12\" y2=\"16\"/></svg>";
            case "withdraw" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><polyline points=\"16 12 12 8 8 12\"/><line x1=\"12\" y1=\"16\" x2=\"12\" y2=\"8\"/></svg>";
            case "transactions" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"11\" cy=\"11\" r=\"8\"/><line x1=\"21\" y1=\"21\" x2=\"16.65\" y2=\"16.65\"/></svg>";
            case "statement" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><line x1=\"16\" y1=\"13\" x2=\"8\" y2=\"13\"/><line x1=\"16\" y1=\"17\" x2=\"8\" y2=\"17\"/></svg>";
            case "beneficiaries" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M22 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>";
            case "scheduled" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect x=\"3\" y=\"4\" width=\"18\" height=\"18\" rx=\"2\" ry=\"2\"/><line x1=\"16\" y1=\"2\" x2=\"16\" y2=\"6\"/><line x1=\"8\" y1=\"2\" x2=\"8\" y2=\"6\"/><line x1=\"3\" y1=\"10\" x2=\"21\" y2=\"10\"/></svg>";
            case "fd-rd" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"23 6 13.5 15.5 8.5 10.5 1 18\"/><polyline points=\"17 6 23 6 23 12\"/></svg>";
            case "my-money" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21.21 15.89A10 10 0 1 1 8 2.83\"/><path d=\"M22 12A10 10 0 0 0 12 2v10z\"/></svg>";
            case "credit-cards" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"20\" height=\"14\" x=\"2\" y=\"5\" rx=\"2\"/><line x1=\"2\" y1=\"10\" x2=\"22\" y2=\"10\"/></svg>";
            case "loans" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"3\" y1=\"22\" x2=\"21\" y2=\"22\"/><line x1=\"6\" y1=\"18\" x2=\"6\" y2=\"11\"/><line x1=\"10\" y1=\"18\" x2=\"10\" y2=\"11\"/><line x1=\"14\" y1=\"18\" x2=\"14\" y2=\"11\"/><line x1=\"18\" y1=\"18\" x2=\"18\" y2=\"11\"/><polygon points=\"12 2 20 7 4 7\"/></svg>";
            case "insurance" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z\"/><path d=\"m9 12 2 2 4-4\"/></svg>";
            case "bill-pay" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 2v20l2-1 2 1 2-1 2 1 2-1 2 1 2-1 2 1V2l-2 1-2-1-2 1-2-1-2 1-2-1-2 1Z\"/><path d=\"M16 8h-6a2 2 0 1 0 0 4h4a2 2 0 1 1 0 4H8\"/></svg>";
            case "cards-forex" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"2\" y1=\"12\" x2=\"22\" y2=\"12\"/><path d=\"M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z\"/></svg>";
            case "upi" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"14\" height=\"20\" x=\"5\" y=\"2\" rx=\"2\" ry=\"2\"/><line x1=\"12\" y1=\"18\" x2=\"12.01\" y2=\"18\"/></svg>";
            case "mutual-funds" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"18\" y1=\"20\" x2=\"18\" y2=\"10\"/><line x1=\"12\" y1=\"20\" x2=\"12\" y2=\"4\"/><line x1=\"6\" y1=\"20\" x2=\"6\" y2=\"14\"/></svg>";
            case "tax-reports" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z\"/><polyline points=\"14 2 14 8 20 8\"/><path d=\"M8 13h2\"/><path d=\"M8 17h2\"/><path d=\"M14 13h2\"/><path d=\"M14 17h2\"/></svg>";
            case "safety-centre" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"18\" height=\"11\" x=\"3\" y=\"11\" rx=\"2\" ry=\"2\"/><path d=\"M7 11V7a5 5 0 0 1 10 0v4\"/></svg>";
            case "notifications" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9\"/><path d=\"M10.3 21a1.94 1.94 0 0 0 3.4 0\"/></svg>";
            case "profile" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2\"/><circle cx=\"12\" cy=\"7\" r=\"4\"/></svg>";
            case "support" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><path d=\"m4.93 4.93 4.24 4.24\"/><path d=\"m14.83 9.17 4.24-4.24\"/><circle cx=\"12\" cy=\"12\" r=\"4\"/></svg>";
            case "services" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"7\" height=\"7\" x=\"3\" y=\"3\" rx=\"1\"/><rect width=\"7\" height=\"7\" x=\"14\" y=\"3\" rx=\"1\"/><rect width=\"7\" height=\"7\" x=\"14\" y=\"14\" rx=\"1\"/><rect width=\"7\" height=\"7\" x=\"3\" y=\"14\" rx=\"1\"/></svg>";
            case "admin" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect width=\"18\" height=\"18\" x=\"3\" y=\"3\" rx=\"2\"/><path d=\"M3 9h18\"/><path d=\"M9 21V9\"/></svg>";
            case "admin-customers" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M23 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>";
            case "admin-approvals" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"9 11 12 14 22 4\"/><path d=\"M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11\"/></svg>";
            case "reports" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"22 12 18 12 15 21 9 3 6 12 2 12\"/></svg>";
            case "reconciliation" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"m16 16 3-8 3 8c-.87.65-1.92 1-3 1s-2.13-.35-3-1Z\"/><path d=\"m2 16 3-8 3 8c-.87.65-1.92 1-3 1s-2.13-.35-3-1Z\"/><path d=\"M7 21h10\"/><path d=\"M12 3v18\"/><path d=\"M3 7h2c2 0 5-1 7-2 2 1 5 2 7 2h2\"/></svg>";
            case "audit" -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"3\"/><path d=\"M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1 0 2.83 2 2 0 0 1-2.83 0l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-2 2 2 2 0 0 1-2-2v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83 0 2 2 0 0 1 0-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1-2-2 2 2 0 0 1 2-2h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 0-2.83 2 2 0 0 1 2.83 0l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 2-2 2 2 0 0 1 2 2v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 0 2 2 0 0 1 0 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 2 2 2 2 0 0 1-2 2h-.09a1.65 1.65 0 0 0-1.51 1z\"/></svg>";
            default -> "<svg viewBox=\"0 0 24 24\" width=\"17\" height=\"17\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"><circle cx=\"12\" cy=\"12\" r=\"10\"/></svg>";
        };
    }

    private static String bottomNav(String activePath) {
        return "<nav class=\"bottom-nav\" aria-label=\"Mobile bottom navigation\">" +
                bottomLink("/accounts", svgIcon("accounts"), "Accounts", activePath) +
                bottomLink("/send-money", svgIcon("send-money"), "Send", activePath) +
                bottomLink("/deposit", svgIcon("deposit"), "Deposit", activePath) +
                bottomLink("/fd-rd", svgIcon("fd-rd"), "Deposits", activePath) +
                bottomLink("/services", svgIcon("services"), "Services", activePath) +
                "</nav>";
    }

    private static String bottomLink(String href, String svg, String label, String activePath) {
        boolean active = href.equals(activePath);
        return "<a href=\"" + href + "\"" + (active ? " class=\"active\" aria-current=\"page\"" : "") + ">" +
                "<span class=\"bnav-icon\" aria-hidden=\"true\">" + svg + "</span><span>" + esc(label) + "</span></a>";
    }

    private static String breadcrumb(String activePath, String title) {
        if ("/dashboard".equals(activePath) || "/".equals(activePath)) return "";
        return "<nav class=\"breadcrumb\" aria-label=\"Breadcrumb\"><a href=\"/dashboard\">Dashboard</a> <span class=\"sep\" aria-hidden=\"true\">›</span> <span class=\"crumb-current\">" + esc(title) + "</span></nav>";
    }

    private static String footerHtml() {
        return "<footer class=\"app-page-footer\"><div class=\"footer-brand-row\">" +
                "<img src=\"/assets/avenor-symbol.png\" alt=\"\" class=\"footer-mini-symbol\">" +
                "<span><strong>AVENOR BANK</strong> · Banking Beyond Boundaries</span></div>" +
                "<div class=\"footer-meta-row\"><span>Simulated Banking Platform · Multi-Layer Risk Scoring · 256-Bit Financial Encryption</span></div></footer>";
    }

    public static String csrf(String token) {
        return "<input type=\"hidden\" name=\"csrf\" value=\"" + esc(token) + "\">";
    }

    public static String keyField() {
        return "<input type=\"hidden\" name=\"idempotencyKey\" value=\"" + UUID.randomUUID() + "\">";
    }

    public static String money(BigDecimal amount) {
        BigDecimal val = amount == null ? BigDecimal.ZERO : amount.setScale(2, RoundingMode.HALF_EVEN);
        return "<span class=\"money sensitive-amt\" data-raw=\"₹" + esc(val.toPlainString()) + "\">₹" + esc(val.toPlainString()) + "</span>";
    }

    public static String moneyPlain(BigDecimal amount) {
        BigDecimal val = amount == null ? BigDecimal.ZERO : amount.setScale(2, RoundingMode.HALF_EVEN);
        return "₹" + val.toPlainString();
    }

    public static String fmtTime(Instant instant) {
        return instant == null ? "—" : TS_FMT.format(instant);
    }

    public static String initials(String name) {
        if (name == null || name.isBlank()) return "A";
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        return ("" + parts[0].charAt(0) + parts[parts.length - 1].charAt(0)).toUpperCase();
    }

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}