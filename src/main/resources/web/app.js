(() => {
"use strict";

/* ==========================================================================
   AVENOR BANK — CORE WEB CLIENT APPLICATION SCRIPT
   ========================================================================== */

// --- 1. Theme Toggle & Persistence ---
const themeToggle = document.querySelector("#theme-toggle");
let savedTheme = "light";
try {
  savedTheme = localStorage.getItem("banking-theme") === "dark" ? "dark" : "light";
} catch (_) { /* Storage access may be restricted. */ }

document.documentElement.dataset.theme = savedTheme;

if (themeToggle) {
  const updateThemeButton = () => {
    const isDark = document.documentElement.dataset.theme === "dark";
    const labelSpan = themeToggle.querySelector(".theme-label") || themeToggle.querySelector(".btn-txt") || themeToggle;
    if (labelSpan) labelSpan.textContent = isDark ? "Light mode" : "Dark mode";
    themeToggle.setAttribute("aria-pressed", String(isDark));
    themeToggle.setAttribute("title", isDark ? "Switch to light mode" : "Switch to dark mode");
  };
  updateThemeButton();
  themeToggle.addEventListener("click", () => {
    const nextTheme = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
    document.documentElement.dataset.theme = nextTheme;
    try { localStorage.setItem("banking-theme", nextTheme); } catch (_) {}
    updateThemeButton();
  });
}

// --- 2. Mobile Sidebar Drawer Toggle & Accessible Overlay ---
const sidebarToggleBtn = document.querySelector("#mobile-sidebar-toggle");
const sidebarCloseBtn = document.querySelector("#sidebar-close-btn");
const sidebarBackdrop = document.querySelector("#sidebar-backdrop");
const appSidebar = document.querySelector("#app-sidebar");

const openSidebar = () => {
  if (appSidebar) appSidebar.classList.add("open");
  if (sidebarBackdrop) sidebarBackdrop.classList.add("active");
  if (sidebarToggleBtn) sidebarToggleBtn.setAttribute("aria-expanded", "true");
  document.body.classList.add("drawer-open");
};

const closeSidebar = () => {
  if (appSidebar) appSidebar.classList.remove("open");
  if (sidebarBackdrop) sidebarBackdrop.classList.remove("active");
  if (sidebarToggleBtn) sidebarToggleBtn.setAttribute("aria-expanded", "false");
  document.body.classList.remove("drawer-open");
};

if (sidebarToggleBtn) {
  sidebarToggleBtn.setAttribute("aria-expanded", "false");
  sidebarToggleBtn.addEventListener("click", () => {
    if (appSidebar && appSidebar.classList.contains("open")) {
      closeSidebar();
    } else {
      openSidebar();
    }
  });
}

if (sidebarCloseBtn) sidebarCloseBtn.addEventListener("click", closeSidebar);
if (sidebarBackdrop) sidebarBackdrop.addEventListener("click", closeSidebar);

// Close drawer on Escape key
window.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && appSidebar && appSidebar.classList.contains("open")) {
    closeSidebar();
  }
});

// Close drawer when clicking any link inside sidebar on mobile
if (appSidebar) {
  appSidebar.querySelectorAll("a").forEach((link) => {
    link.addEventListener("click", () => {
      if (window.innerWidth <= 900) {
        closeSidebar();
      }
    });
  });
}

// --- 3. Password Visibility Toggle ---
document.querySelectorAll("[data-toggle-password]").forEach((btn) => {
  btn.addEventListener("click", () => {
    const container = btn.closest(".input-container");
    if (!container) return;
    const input = container.querySelector("input");
    if (!input) return;
    const isPassword = input.getAttribute("type") === "password";
    input.setAttribute("type", isPassword ? "text" : "password");
    btn.setAttribute("aria-label", isPassword ? "Hide password" : "Show password");
    btn.innerHTML = isPassword
      ? `<svg class="eye-icon" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2"><path d="M9.88 9.88a3 3 0 1 0 4.24 4.24"/><path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68"/><path d="M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61"/><line x1="2" y1="2" x2="22" y2="22"/></svg>`
      : `<svg class="eye-icon" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2"><path d="M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z"/><circle cx="12" cy="12" r="3"/></svg>`;
  });
});

// --- 4. Login Tabs Switcher (Customer vs Admin) ---
const authTabBtns = document.querySelectorAll(".auth-tab-btn");
if (authTabBtns.length > 0) {
  authTabBtns.forEach((tab) => {
    tab.addEventListener("click", () => {
      authTabBtns.forEach((t) => t.classList.remove("active"));
      tab.classList.add("active");
      const role = tab.dataset.tabRole || "customer";
      const roleInput = document.querySelector("#login-role-input");
      if (roleInput) roleInput.value = role;
      const userInput = document.querySelector("#login-user");
      const subhead = document.querySelector(".auth-subhead");
      const submitBtnSpan = document.querySelector("#login-submit-btn span:first-child");
      if (role === "admin") {
        if (userInput && !userInput.value) userInput.placeholder = "Enter administrator username (e.g. admin)";
        if (subhead) subhead.textContent = "Sign in with administrator credentials for executive controls.";
        if (submitBtnSpan) submitBtnSpan.textContent = "Sign In as Admin";
      } else {
        if (userInput && !userInput.value) userInput.placeholder = "Enter username";
        if (subhead) subhead.textContent = "Sign in to access your AVENOR BANK account.";
        if (submitBtnSpan) submitBtnSpan.textContent = "Sign In";
      }
    });
  });
}

// --- 5. Auto-Dismiss Toast Notifications (3.2s - 3.6s) ---
document.querySelectorAll(".toast").forEach((toast) => {
  window.setTimeout(() => toast.classList.add("toast-hiding"), 3200);
  window.setTimeout(() => toast.remove(), 3600);
});

// --- 6. Form Submission Once (Double-Submit Prevention) ---
document.querySelectorAll("form[data-once]").forEach((form) => {
  form.addEventListener("submit", () => {
    if (form.matches("[data-confirm-transfer], [data-confirm-reversal], [data-confirm-deposit], [data-confirm-withdraw]") && form.dataset.confirmed !== "true") return;
    const button = form.querySelector("button[type=submit], button:not([type])");
    if (button) {
      button.disabled = true;
      button.dataset.originalText = button.textContent;
      button.textContent = "Processing…";
    }
  });
});

// --- 7. Transaction Confirmation Dialogs ---
const confirmation = document.querySelector("#confirm-dialog");
if (confirmation) {
  const message = confirmation.querySelector("#confirm-message");
  const accept = confirmation.querySelector("[data-confirm-accept]");
  let pendingForm = null;
  document.querySelectorAll("form[data-confirm-transfer], form[data-confirm-reversal], form[data-confirm-deposit], form[data-confirm-withdraw], form[data-confirm-close]").forEach((form) => {
    form.addEventListener("submit", (event) => {
      if (form.dataset.confirmed === "true") {
        delete form.dataset.confirmed;
        return;
      }
      event.preventDefault();
      pendingForm = form;
      if (form.matches("[data-confirm-transfer]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm Transfer";
        message.textContent = `Authorize transfer of ₹${form.elements.amount.value} from account ${form.elements.source.value} to recipient ${form.elements.destination.value}?`;
      } else if (form.matches("[data-confirm-deposit]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm Deposit";
        message.textContent = `Credit ₹${form.elements.amount.value} into account ${form.elements.account.value}?`;
      } else if (form.matches("[data-confirm-withdraw]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm Withdrawal";
        message.textContent = `Withdraw ₹${form.elements.amount.value} from account ${form.elements.account.value}?`;
      } else if (form.matches("[data-confirm-close]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm Account Closure";
        message.textContent = `Permanently close account ${form.dataset.account || form.elements.account.value}? This action cannot be undone.`;
      } else {
        confirmation.querySelector("#confirm-title").textContent = "Confirm Transaction Reversal";
        message.textContent = `Reverse successful transaction ${form.elements.transactionId.value.trim()}? This creates a permanent audit record and cannot be undone.`;
      }
      confirmation.showModal();
    });
  });
  accept.addEventListener("click", () => {
    if (!pendingForm) return;
    const form = pendingForm;
    pendingForm = null;
    confirmation.close();
    form.dataset.confirmed = "true";
    form.requestSubmit();
  });
  confirmation.querySelector("[data-confirm-cancel]").addEventListener("click", () => {
    pendingForm = null;
    confirmation.close();
  });
  confirmation.addEventListener("close", () => { pendingForm = null; });
}

// --- 8. Financial Analytics Chart ---
const chart = document.querySelector("#activity-chart");
const range = document.querySelector("#analytics-days");
if (chart && range) {
  let chartState = null;
  const tooltip = document.querySelector("#chart-tooltip");
  const summary = document.querySelector("#analytics-summary");
  const accounts = document.querySelector("#account-statistics");
  const palette = { DEPOSIT: "#15966B", WITHDRAW: "#DC4545", TRANSFER: "#4169E1" };

  function draw(data) {
    const rect = chart.getBoundingClientRect();
    const scale = window.devicePixelRatio || 1;
    const width = Math.max(320, rect.width);
    const height = 320;
    chart.width = Math.round(width * scale);
    chart.height = Math.round(height * scale);
    const ctx = chart.getContext("2d");
    ctx.scale(scale, scale);
    ctx.clearRect(0, 0, width, height);

    const days = [];
    const cursor = new Date(`${data.from}T00:00:00Z`);
    const end = new Date(`${data.through}T00:00:00Z`);
    while (cursor <= end) {
      days.push(cursor.toISOString().slice(0, 10));
      cursor.setUTCDate(cursor.getUTCDate() + 1);
    }
    const series = Object.fromEntries(Object.keys(palette).map((type) => [type, days.map(() => 0)]));
    for (const item of data.dailyTransactions) {
      if (series[item.type]) {
        const index = days.indexOf(item.date);
        if (index >= 0) series[item.type][index] = Number(item.amount);
      }
    }

    const plot = { left: 64, right: width - 24, top: 32, bottom: height - 46 };
    const max = Math.max(100, ...Object.values(series).flat());
    const isDark = document.documentElement.dataset.theme === "dark";

    ctx.font = "11px Inter, sans-serif";
    ctx.strokeStyle = isDark ? "#223752" : "#E2E8F0";
    ctx.fillStyle = isDark ? "#94A3B8" : "#718096";
    ctx.lineWidth = 1;

    for (let i = 0; i <= 4; i += 1) {
      const y = plot.bottom - ((plot.bottom - plot.top) * i) / 4;
      ctx.beginPath(); ctx.moveTo(plot.left, y); ctx.lineTo(plot.right, y); ctx.stroke();
      ctx.fillText("₹" + (max * i / 4).toFixed(0), 10, y + 4);
    }

    const xAt = (index) => plot.left + (days.length < 2 ? 0 : index * (plot.right - plot.left) / (days.length - 1));

    for (const [type, values] of Object.entries(series)) {
      // Subtle area fill under curve
      const grad = ctx.createLinearGradient(0, plot.top, 0, plot.bottom);
      if (type === "DEPOSIT") {
        grad.addColorStop(0, "rgba(21, 150, 107, 0.16)");
        grad.addColorStop(1, "rgba(21, 150, 107, 0.0)");
      } else if (type === "WITHDRAW") {
        grad.addColorStop(0, "rgba(220, 69, 69, 0.12)");
        grad.addColorStop(1, "rgba(220, 69, 69, 0.0)");
      } else {
        grad.addColorStop(0, "rgba(65, 105, 225, 0.14)");
        grad.addColorStop(1, "rgba(65, 105, 225, 0.0)");
      }
      ctx.beginPath();
      values.forEach((value, index) => {
        const x = xAt(index);
        const y = plot.bottom - value / max * (plot.bottom - plot.top);
        if (index === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      });
      ctx.lineTo(xAt(values.length - 1), plot.bottom);
      ctx.lineTo(xAt(0), plot.bottom);
      ctx.closePath();
      ctx.fillStyle = grad;
      ctx.fill();

      // Main line stroke
      ctx.beginPath();
      ctx.strokeStyle = palette[type];
      ctx.lineWidth = 2.5;
      values.forEach((value, index) => {
        const x = xAt(index);
        const y = plot.bottom - value / max * (plot.bottom - plot.top);
        if (index === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      });
      ctx.stroke();

      // Subtle point dots
      ctx.fillStyle = palette[type];
      values.forEach((value, index) => {
        if (value > 0) {
          const x = xAt(index);
          const y = plot.bottom - value / max * (plot.bottom - plot.top);
          ctx.beginPath(); ctx.arc(x, y, 3, 0, Math.PI * 2); ctx.fill();
        }
      });
    }

    const tick = Math.max(1, Math.ceil(days.length / 7));
    days.forEach((day, index) => {
      if (index % tick === 0 || index === days.length - 1) {
        ctx.fillStyle = isDark ? "#94A3B8" : "#718096";
        ctx.fillText(day.slice(5), xAt(index) - 14, height - 16);
      }
    });

    // Legend
    ctx.font = "12px Inter, sans-serif";
    let legendX = plot.left;
    const labels = { DEPOSIT: "Deposits (Income)", WITHDRAW: "Withdrawals", TRANSFER: "Transfers" };
    for (const [type, color] of Object.entries(palette)) {
      ctx.fillStyle = color;
      ctx.beginPath(); ctx.arc(legendX + 5, 14, 5, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = isDark ? "#CBD5E1" : "#334155";
      ctx.fillText(labels[type] || type, legendX + 16, 18);
      legendX += 140;
    }

    chartState = { days, series, plot, xAt };
    const successes = data.statusCounts.SUCCESS || 0;
    const failures = data.statusCounts.FAILED || 0;
    summary.textContent = `${data.from} through ${data.through} · ${successes} successful operations · ${failures} rejected/failed`;
    summary.classList.remove("skeleton-loading");
    summary.setAttribute("aria-busy", "false");
    chart.classList.remove("canvas-loading");

    accounts.replaceChildren();
    accounts.setAttribute("aria-busy", "false");
    for (const item of data.accounts) {
      const tile = document.createElement("div");
      tile.className = "stat account-stat";
      const label = document.createElement("span");
      label.textContent = `${item.type} · ${item.status} (${item.count})`;
      const balance = document.createElement("strong");
      balance.className = "sensitive-amt";
      balance.dataset.raw = "₹" + item.balance;
      let hideAnalytics = false;
      try { hideAnalytics = localStorage.getItem("banking-hide-balances") === "true"; } catch (_) {}
      balance.textContent = hideAnalytics ? "₹••••••" : balance.dataset.raw;
      tile.append(label, balance);
      accounts.append(tile);
    }
    if (!data.accounts.length) accounts.textContent = "No accounts registered yet.";
  }

  async function loadAnalytics() {
    summary.textContent = "Analyzing real-time financial metrics…";
    summary.classList.add("skeleton-loading");
    summary.setAttribute("aria-busy", "true");
    chart.classList.add("canvas-loading");
    accounts.setAttribute("aria-busy", "true");
    try {
      const response = await fetch(`/api/analytics?days=${encodeURIComponent(range.value)}`, { cache: "no-store" });
      if (!response.ok) throw new Error("Analytics service is temporarily unavailable.");
      draw(await response.json());
    } catch (error) {
      summary.textContent = error.message;
      summary.classList.remove("skeleton-loading");
      summary.setAttribute("aria-busy", "false");
      chart.classList.remove("canvas-loading");
      accounts.setAttribute("aria-busy", "false");
      accounts.textContent = "Account metrics unavailable.";
    }
  }

  range.addEventListener("change", loadAnalytics);
  chart.addEventListener("pointermove", (event) => {
    if (!chartState) return;
    const rect = chart.getBoundingClientRect();
    const x = event.clientX - rect.left;
    const clamped = Math.max(chartState.plot.left, Math.min(chartState.plot.right, x));
    const index = Math.round((clamped - chartState.plot.left) / Math.max(1, chartState.plot.right - chartState.plot.left) * (chartState.days.length - 1));
    const day = chartState.days[index];
    tooltip.textContent = `${day} · Deposits: ₹${chartState.series.DEPOSIT[index].toFixed(2)} · Withdrawals: ₹${chartState.series.WITHDRAW[index].toFixed(2)} · Transfers: ₹${chartState.series.TRANSFER[index].toFixed(2)}`;
  });
  chart.addEventListener("pointerleave", () => {
    tooltip.textContent = "Hover over chart dates to inspect daily inflow and outflow totals.";
  });
  window.addEventListener("resize", loadAnalytics);
  loadAnalytics();
}

// --- 9. Live Monitor & Admin Dashboard Controls ---
const monitor = document.querySelector("#live-monitor");
if (monitor) {
  const performanceSamples = [];
  const chartCanvases = {
    execution: document.querySelector("#performance-execution"),
    database: document.querySelector("#performance-database"),
    tps: document.querySelector("#performance-tps")
  };
  function drawPerformance(canvas, series) {
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || performanceSamples.length === 0) return;
    const scale = window.devicePixelRatio || 1;
    const width = rect.width;
    const height = 140;
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    const ctx = canvas.getContext("2d");
    ctx.scale(scale, scale);
    ctx.clearRect(0, 0, width, height);
    const values = series.flatMap((item) => performanceSamples.map(item.value));
    const maximum = Math.max(1, ...values);
    ctx.strokeStyle = document.documentElement.dataset.theme === "dark" ? "#223752" : "#E2E8F0";
    ctx.lineWidth = 1;
    for (let row = 0; row < 4; row++) {
      const y = 12 + row * 35;
      ctx.beginPath(); ctx.moveTo(28, y); ctx.lineTo(width - 8, y); ctx.stroke();
    }
    for (const item of series) {
      ctx.strokeStyle = item.color;
      ctx.lineWidth = 2.5;
      ctx.beginPath();
      performanceSamples.forEach((sample, index) => {
        const x = 30 + index * (width - 42) / Math.max(1, performanceSamples.length - 1);
        const y = height - 18 - sample[item.key] / maximum * (height - 42);
        if (index === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      });
      ctx.stroke();
    }
  }
  function drawPerformanceCharts() {
    drawPerformance(chartCanvases.execution, [
      { key: "averageExecution", value: (sample) => sample.averageExecution, color: "#4169E1" },
      { key: "maximumExecution", value: (sample) => sample.maximumExecution, color: "#D97706" }
    ]);
    drawPerformance(chartCanvases.database, [
      { key: "averageDatabase", value: (sample) => sample.averageDatabase, color: "#15966B" },
      { key: "maximumDatabase", value: (sample) => sample.maximumDatabase, color: "#DC4545" }
    ]);
    drawPerformance(chartCanvases.tps, [
      { key: "tps", value: (sample) => sample.tps, color: "#4169E1" }
    ]);
  }
  window.addEventListener("resize", drawPerformanceCharts);
  const renderList = (node, items, render) => {
    if (!node) return;
    node.replaceChildren();
    if (!items.length) {
      const empty = document.createElement("p");
      empty.className = "muted";
      empty.textContent = "No current records.";
      node.append(empty);
      return;
    }
    for (const item of items) node.append(render(item));
  };
  const row = (title, detail, className = "monitor-row") => {
    const article = document.createElement("article");
    article.className = className;
    const strong = document.createElement("strong");
    strong.textContent = title;
    const small = document.createElement("span");
    small.textContent = detail;
    article.append(strong, small);
    return article;
  };
  const fraudRow = (alert) => {
    const article = row(`${alert.severity} · ${alert.rule} · risk ${alert.riskScore}/100`, `${alert.actor} · ${alert.description} · ${alert.createdAt}${alert.reviewedBy ? ` · reviewed by ${alert.reviewedBy}` : ""}`, `monitor-row alert-${alert.severity.toLowerCase()}`);
    const reviewClass = ({ NEW: "pending", REVIEWED: "reviewed", DISMISSED: "dismissed", ESCALATED: "escalated" })[alert.reviewStatus] || "neutral";
    const reviewStatus = document.createElement("span");
    reviewStatus.className = `badge review-status ${reviewClass}`;
    reviewStatus.textContent = alert.reviewStatus === "NEW" ? "PENDING REVIEW" : alert.reviewStatus;
    article.append(reviewStatus);
    const form = document.createElement("form");
    form.method = "post";
    form.action = "/fraud-alert";
    form.className = "fraud-review";
    const addHidden = (name, value) => {
      const input = document.createElement("input");
      input.type = "hidden";
      input.name = name;
      input.value = value;
      form.append(input);
    };
    addHidden("csrf", monitor.dataset.csrf);
    addHidden("alertId", alert.id);
    const status = document.createElement("select");
    status.name = "status";
    status.setAttribute("aria-label", "Fraud alert review status");
    for (const value of ["REVIEWED", "DISMISSED", "ESCALATED"]) {
      const option = document.createElement("option");
      option.value = value;
      option.textContent = value;
      if (alert.reviewStatus === value) option.selected = true;
      status.append(option);
    }
    const notes = document.createElement("input");
    notes.type = "text";
    notes.name = "notes";
    notes.maxLength = 500;
    notes.placeholder = "Review note (optional)";
    const save = document.createElement("button");
    save.type = "submit";
    save.className = "button secondary";
    save.textContent = "Save review";
    form.append(status, notes, save);
    article.append(form);
    return article;
  };

  async function refreshMonitor() {
    try {
      const params = new URLSearchParams();
      const filters = {
        fraudRule: "#fraud-rule-filter",
        fraudStatus: "#fraud-status-filter",
        fraudSearch: "#fraud-search-filter",
        fraudFrom: "#fraud-from-filter",
        fraudThrough: "#fraud-through-filter"
      };
      for (const [name, selector] of Object.entries(filters)) {
        const val = document.querySelector(selector)?.value.trim();
        if (val) params.set(name, val);
      }
      const encodedFilters = params.toString();
      const suffix = encodedFilters ? `?${encodedFilters}` : "";
      const response = await fetch(`/api/monitor${suffix}`, { cache: "no-store" });
      if (!response.ok) throw new Error("Monitor temporarily unavailable.");
      const data = await response.json();
      for (const id of ["monitor-thread-names", "monitor-performance"]) {
        const el = document.getElementById(id);
        if (el) { el.classList.remove("skeleton-loading"); el.setAttribute("aria-busy", "false"); }
      }
      for (const id of ["monitor-active-list", "monitor-recent", "fraud-alerts"]) {
        const el = document.getElementById(id);
        if (el) el.setAttribute("aria-busy", "false");
      }
      const mActive = document.querySelector("#monitor-active");
      if (mActive) mActive.textContent = data.activeCount;
      const mSuccess = document.querySelector("#monitor-success");
      if (mSuccess) mSuccess.textContent = data.statusCounts.SUCCESS || 0;
      const mFailed = document.querySelector("#monitor-failed");
      if (mFailed) mFailed.textContent = data.statusCounts.FAILED || 0;
      const mThreads = document.querySelector("#monitor-threads");
      if (mThreads) mThreads.textContent = data.activeThreads.length;
      const fraud = data.fraudAnalytics;
      const ruleCounts = Object.entries(fraud.byRule).map(([rule, count]) => `${rule.replaceAll("_", " ")}: ${count}`).join(" · ") || "No alerts yet";
      const fSummary = document.querySelector("#fraud-analytics-summary");
      if (fSummary) fSummary.textContent = `${fraud.total} alerts · ${fraud.open} awaiting review · ${fraud.highRisk} high risk · avg risk score ${fraud.averageRiskScore}/100 · ${ruleCounts}`;
      const tNames = document.querySelector("#monitor-thread-names");
      if (tNames) tNames.textContent = data.activeThreads.length ? `Workers: ${data.activeThreads.join(", ")}` : "No transaction worker is active right now.";
      const performance = data.performance;
      const pSummary = document.querySelector("#monitor-performance");
      if (pSummary) pSummary.textContent = `Completed: ${performance.completed} · Avg: ${performance.averageExecutionMillis.toFixed(2)} ms · Max: ${performance.maximumExecutionMillis.toFixed(2)} ms · Concurrency: ${performance.maximumConcurrent} · Throughput: ${performance.transactionsPerSecond.toFixed(2)} TPS · DB: ${performance.averageDatabaseMillis.toFixed(2)} ms`;
      performanceSamples.push({
        averageExecution: performance.averageExecutionMillis,
        maximumExecution: performance.maximumExecutionMillis,
        averageDatabase: performance.averageDatabaseMillis,
        maximumDatabase: performance.maximumDatabaseMillis,
        tps: performance.transactionsPerSecond
      });
      if (performanceSamples.length > 30) performanceSamples.shift();
      drawPerformanceCharts();
      renderList(document.querySelector("#monitor-active-list"), data.activeOperations,
        (op) => row(`${op.type} · ${op.status}`, `${op.amount} · ${op.thread} · ${op.startedAt}`));
      renderList(document.querySelector("#monitor-recent"), data.recentTransactions,
        (tx) => row(`${tx.type} · ${tx.status} · ₹${tx.amount}`, `${tx.actor} · ${tx.createdAt} · ${tx.id}`));
      const fraudList = document.querySelector("#fraud-alerts");
      if (fraudList && !fraudList.querySelector("form:focus-within")) renderList(fraudList, data.fraudAlerts, fraudRow);
    } catch (error) {
      const threadNames = document.querySelector("#monitor-thread-names");
      if (threadNames) { threadNames.textContent = error.message; threadNames.classList.remove("skeleton-loading"); }
    }
  }
  document.querySelector("#fraud-alert-filters")?.addEventListener("submit", (event) => {
    event.preventDefault(); refreshMonitor();
  });
  refreshMonitor();
  window.setInterval(refreshMonitor, 2000);
}

// --- 10. Balance Visibility Eye Toggle ---
const eyeToggle = document.querySelector("#balance-eye-toggle");
const applyBalanceVisibility = (hidden) => {
  document.querySelectorAll(".sensitive-amt").forEach((el) => {
    if (!el.dataset.raw) el.dataset.raw = el.textContent;
    el.textContent = hidden ? "₹••••••" : el.dataset.raw;
  });
  if (eyeToggle) {
    const txtSpan = eyeToggle.querySelector(".btn-txt") || eyeToggle;
    txtSpan.textContent = hidden ? "Show balances" : "Hide balances";
    eyeToggle.setAttribute("aria-pressed", String(hidden));
    eyeToggle.setAttribute("title", hidden ? "Show balances" : "Hide balances");
    const openIcon = eyeToggle.querySelector(".eye-open");
    const closedIcon = eyeToggle.querySelector(".eye-closed");
    if (openIcon) openIcon.style.display = hidden ? "none" : "";
    if (closedIcon) closedIcon.style.display = hidden ? "" : "none";
  }
};
let balancesHidden = false;
try { balancesHidden = localStorage.getItem("banking-hide-balances") === "true"; } catch (_) {}
applyBalanceVisibility(balancesHidden);
if (eyeToggle) {
  eyeToggle.addEventListener("click", () => {
    balancesHidden = !balancesHidden;
    try { localStorage.setItem("banking-hide-balances", String(balancesHidden)); } catch (_) {}
    applyBalanceVisibility(balancesHidden);
  });
}

// --- 11. Services Directory Filter Search ---
const serviceSearch = document.querySelector("#service-search");
if (serviceSearch) {
  serviceSearch.addEventListener("input", () => {
    const q = serviceSearch.value.trim().toLowerCase();
    document.querySelectorAll(".service-item").forEach((tile) => {
      const hay = tile.dataset.serviceText || "";
      tile.style.display = !q || hay.includes(q) ? "" : "none";
    });
  });
}

// --- 12. Beneficiary Picker & Recipient Verification ---
const benPicker = document.querySelector("#beneficiary-picker");
const transferDest = document.querySelector("#transfer-dest");
const verifyBtn = document.querySelector("#verify-recipient-btn");
const verifyStatus = document.querySelector("#recipient-verify-status");
if (benPicker && transferDest) {
  benPicker.addEventListener("change", () => {
    if (benPicker.value) {
      transferDest.value = benPicker.value;
      if (verifyBtn) verifyBtn.click();
    }
  });
}
if (verifyBtn && transferDest && verifyStatus) {
  verifyBtn.addEventListener("click", async () => {
    const acct = transferDest.value.trim();
    if (!acct) { verifyStatus.textContent = "Enter an account number first."; return; }
    verifyStatus.textContent = "Verifying recipient with AVENOR Core…";
    try {
      const res = await fetch(`/api/verify-recipient?account=${encodeURIComponent(acct)}`);
      if (!res.ok) {
        verifyStatus.textContent = "Recipient account not found or inactive.";
        verifyStatus.style.color = "var(--error)";
        return;
      }
      const data = await res.json();
      verifyStatus.textContent = `✓ Verified Recipient: ${data.displayName} (${data.accountType} · ${data.status})`;
      verifyStatus.style.color = "var(--success)";
    } catch (_) {
      verifyStatus.textContent = "Could not verify recipient.";
      verifyStatus.style.color = "var(--error)";
    }
  });
}

// --- 13. Interactive Reducing-Balance EMI Calculator ---
const calcEmiBtn = document.querySelector("#calc-emi-btn");
if (calcEmiBtn) {
  calcEmiBtn.addEventListener("click", () => {
    const p = Number(document.querySelector("#emi-p").value);
    const annual = Number(document.querySelector("#emi-r").value);
    const n = Number(document.querySelector("#emi-n").value);
    const out = document.querySelector("#emi-result");
    if (!(p >= 10000 && annual > 0 && n >= 3)) {
      out.textContent = "Enter valid principal (≥ 10,000), rate (> 0), and tenure (≥ 3 months).";
      out.style.color = "var(--error)";
      return;
    }
    const r = annual / 1200;
    const factor = Math.pow(1 + r, n);
    const emi = (p * r * factor) / (factor - 1);
    const total = emi * n;
    const interest = total - p;
    out.textContent = `Estimated EMI: ₹${emi.toFixed(2)}/mo · Total Interest: ₹${interest.toFixed(2)} · Total Repayment: ₹${total.toFixed(2)}`;
    out.style.color = "var(--success)";
  });
}

// --- 14. Top-Left Public Navbar Dropdowns & Mobile Navigation Drawer ---
const authTopbar = document.querySelector(".auth-topbar");
if (authTopbar && !authTopbar.dataset.navInit) {
  authTopbar.dataset.navInit = "true";
  const dropdownItems = Array.from(authTopbar.querySelectorAll(".auth-nav-item[data-nav-dropdown]"));

  const closeAllDropdowns = (restoreFocusFor) => {
    dropdownItems.forEach((item) => {
      const wasOpen = item.classList.contains("is-open");
      item.classList.remove("is-open");
      const trigger = item.querySelector(".nav-dropdown-trigger");
      const menu = item.querySelector(".nav-dropdown-menu");
      if (trigger) trigger.setAttribute("aria-expanded", "false");
      if (menu) menu.setAttribute("aria-hidden", "true");
      if (wasOpen && restoreFocusFor && trigger) trigger.focus();
    });
  };

  dropdownItems.forEach((item) => {
    const trigger = item.querySelector(".nav-dropdown-trigger");
    const menu = item.querySelector(".nav-dropdown-menu");
    if (!trigger || !menu) return;

    const setOpen = (open) => {
      item.classList.toggle("is-open", open);
      menu.setAttribute("aria-hidden", String(!open));
    };

    item.addEventListener("mouseenter", () => {
      closeAllDropdowns(false);
      setOpen(true);
    });
    item.addEventListener("mouseleave", () => setOpen(false));
    item.addEventListener("focusin", () => {
      closeAllDropdowns(false);
      setOpen(true);
    });
    item.addEventListener("focusout", (event) => {
      if (!item.contains(event.relatedTarget)) setOpen(false);
    });

    menu.querySelectorAll("a").forEach((link) => {
      link.addEventListener("click", () => closeAllDropdowns(false));
    });
  });

  // Mobile drawer & accordion groups
  const mobileBtn = authTopbar.querySelector("#auth-mobile-menu-btn");
  const mobileDrawer = authTopbar.querySelector("#auth-mobile-drawer");
  const closeMobileDrawer = () => {
    if (!mobileDrawer) return;
    mobileDrawer.classList.remove("is-open");
    mobileDrawer.setAttribute("aria-hidden", "true");
    if (mobileBtn) mobileBtn.setAttribute("aria-expanded", "false");
  };

  if (mobileBtn && mobileDrawer) {
    mobileBtn.addEventListener("click", (event) => {
      event.stopPropagation();
      const willOpen = !mobileDrawer.classList.contains("is-open");
      mobileDrawer.classList.toggle("is-open", willOpen);
      mobileDrawer.setAttribute("aria-hidden", String(!willOpen));
      mobileBtn.setAttribute("aria-expanded", String(willOpen));
    });

    mobileDrawer.querySelectorAll(".auth-mobile-group").forEach((group) => {
      const btn = group.querySelector(".auth-mobile-trigger");
      const panel = group.querySelector(".auth-mobile-panel");
      if (!btn || !panel) return;
      btn.addEventListener("click", () => {
        const willOpen = !group.classList.contains("is-open");
        group.classList.toggle("is-open", willOpen);
        btn.setAttribute("aria-expanded", String(willOpen));
        panel.setAttribute("aria-hidden", String(!willOpen));
      });
    });

    mobileDrawer.querySelectorAll("a").forEach((link) => {
      link.addEventListener("click", closeMobileDrawer);
    });
  }

  document.addEventListener("click", (event) => {
    if (!authTopbar.contains(event.target)) {
      closeAllDropdowns(false);
      closeMobileDrawer();
    } else if (!event.target.closest(".auth-nav-item")) {
      closeAllDropdowns(false);
    }
  });

  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
      closeAllDropdowns(true);
      closeMobileDrawer();
    }
  });
}

// --- 15. Interactive FD Maturity Preview Calculator (/wealth) ---
const calcFdBtn = document.querySelector("#calc-fd-btn");
if (calcFdBtn) {
  calcFdBtn.addEventListener("click", () => {
    const p = Number(document.querySelector("#fd-calc-p")?.value);
    const annual = Number(document.querySelector("#fd-calc-r")?.value);
    const months = Number(document.querySelector("#fd-calc-m")?.value);
    const out = document.querySelector("#fd-calc-result");
    if (!out) return;
    if (!(p >= 1000 && annual > 0 && months >= 6)) {
      out.textContent = "Enter a valid deposit (≥ ₹1,000), rate (> 0%), and tenure.";
      out.style.color = "var(--error)";
      return;
    }
    const quarters = Math.max(1, Math.floor((months * 4) / 12));
    const maturity = p * Math.pow(1 + annual / 400, quarters);
    const interest = maturity - p;
    out.textContent = `Est. Maturity: ₹${maturity.toFixed(2)} · Interest Earned: ₹${interest.toFixed(2)}`;
    out.style.color = "var(--success)";
  });
}

// --- 16. Open Account Live Rules & Confirmation Summary ---
const openAcctForm = document.querySelector("#open-account-form");
if (openAcctForm) {
  const typeSelect = openAcctForm.querySelector("#open-acct-type");
  const openingInput = openAcctForm.querySelector("#open-acct-opening");
  const minHint = openAcctForm.querySelector("#open-acct-min-hint");
  const sumType = openAcctForm.querySelector("#sum-acct-type");
  const sumMin = openAcctForm.querySelector("#sum-acct-min");
  const sumDep = openAcctForm.querySelector("#sum-acct-dep");

  const syncOpenAccountSummary = (typeChanged) => {
    if (!typeSelect || !openingInput) return;
    const isSavings = typeSelect.value === "SAVINGS";
    if (typeChanged) {
      const currentVal = openingInput.value.trim();
      if (isSavings && (currentVal === "" || Number(currentVal) < 500)) {
        openingInput.value = "500.00";
      } else if (!isSavings && currentVal === "500.00") {
        openingInput.value = "0.00";
      }
    }
    openingInput.min = isSavings ? "500.00" : "0";
    const typeHint = openAcctForm.querySelector("#open-acct-type-hint");
    if (typeHint && typeSelect.options.length > 1) {
      typeHint.textContent = isSavings
        ? "Personal interest-bearing account"
        : "Operational zero-balance account";
    }
    if (minHint) {
      minHint.textContent = isSavings
        ? "Minimum opening deposit: ₹500.00"
        : "Minimum opening deposit: ₹0.00 (Zero Min)";
    }
    if (sumType) sumType.textContent = isSavings ? "Savings Account" : "Current Account";
    if (sumMin) sumMin.textContent = isSavings ? "₹500.00" : "₹0.00";
    if (sumDep) {
      const num = Number(openingInput.value);
      sumDep.textContent = Number.isFinite(num) && num >= 0 ? `₹${num.toFixed(2)}` : "₹0.00";
    }
    const policyMinOpen = document.querySelector("#policy-min-open");
    const policyMinOngoing = document.querySelector("#policy-min-ongoing");
    const policyInterestTerm = document.querySelector("#policy-interest-term");
    if (policyMinOpen) policyMinOpen.textContent = isSavings ? "₹500.00" : "₹0.00";
    if (policyMinOngoing) policyMinOngoing.textContent = isSavings ? "₹500.00" : "₹0.00";
    if (policyInterestTerm) {
      policyInterestTerm.textContent = isSavings
        ? "Earns 3.50% p.a. indicative interest on Savings balances"
        : "Zero minimum balance requirement for flexible cashflow";
    }
  };

  if (typeSelect) typeSelect.addEventListener("change", () => syncOpenAccountSummary(true));
  if (openingInput) openingInput.addEventListener("input", () => syncOpenAccountSummary(false));

  const resetBtn = openAcctForm.querySelector("#open-acct-reset-btn");
  if (resetBtn) {
    resetBtn.addEventListener("click", () => {
      const defType = openAcctForm.getAttribute("data-default-type") || "SAVINGS";
      const defDep = openAcctForm.getAttribute("data-default-deposit") || "500.00";
      if (typeSelect) {
        const hasDefOpt = Array.from(typeSelect.options).some((opt) => opt.value === defType);
        if (hasDefOpt) typeSelect.value = defType;
      }
      if (openingInput) openingInput.value = defDep;
      openAcctForm.querySelectorAll('input[type="password"], input[name="owner"]').forEach((inp) => {
        inp.value = "";
      });
      syncOpenAccountSummary(false);
    });
  }

  const submitBtn = openAcctForm.querySelector("#open-acct-submit-btn");
  openAcctForm.addEventListener("submit", () => {
    if (submitBtn && openAcctForm.checkValidity()) {
      const span = submitBtn.querySelector("span");
      if (span) span.textContent = "Opening Account...";
    }
  });

  syncOpenAccountSummary(false);
}

// --- 16b. My Accounts Quick Actions Target Switcher ---
const qaPanel = document.querySelector("#accounts-quick-actions");
if (qaPanel) {
  const qaSelect = qaPanel.querySelector("#qa-account-select");
  const btnStmt = qaPanel.querySelector("#qa-btn-statement");
  const btnPdf = qaPanel.querySelector("#qa-btn-pdf");
  const btnDep = qaPanel.querySelector("#qa-btn-deposit");
  const btnWd = qaPanel.querySelector("#qa-btn-withdraw");
  const acctCards = document.querySelectorAll("[data-acct-card]");

  const applyQuickTarget = (acctNo, isActive) => {
    if (!acctNo) return;
    if (btnStmt) btnStmt.setAttribute("href", `/statement?account=${acctNo}`);
    if (btnPdf) btnPdf.setAttribute("href", `/statement.pdf?account=${acctNo}`);
    if (btnDep) {
      btnDep.setAttribute("href", `/deposit?account=${acctNo}`);
      btnDep.classList.toggle("is-disabled", !isActive);
    }
    if (btnWd) {
      btnWd.setAttribute("href", `/withdraw?account=${acctNo}`);
      btnWd.classList.toggle("is-disabled", !isActive);
    }
    acctCards.forEach((card) => {
      card.classList.toggle("is-selected", card.getAttribute("data-acct-card") === String(acctNo));
    });
  };

  if (qaSelect) {
    qaSelect.addEventListener("change", () => {
      const opt = qaSelect.options[qaSelect.selectedIndex];
      const active = opt ? opt.getAttribute("data-active") === "1" : true;
      applyQuickTarget(qaSelect.value, active);
    });
  }

  acctCards.forEach((card) => {
    card.addEventListener("click", (event) => {
      if (event.target.closest("a, button, form, select, input")) return;
      const acctNo = card.getAttribute("data-acct-card");
      if (qaSelect) {
        qaSelect.value = acctNo;
        const opt = qaSelect.options[qaSelect.selectedIndex];
        const active = opt ? opt.getAttribute("data-active") === "1" : true;
        applyQuickTarget(acctNo, active);
      }
    });
  });
}

// --- 17. My Profile Edit Toggle & Save Loading State ---
const profileFormEl = document.querySelector("#profile-form");
if (profileFormEl) {
  const personalPanel = profileFormEl.querySelector("#profile-personal-panel");
  const editToggle = profileFormEl.querySelector("#profile-edit-toggle");
  const editStatus = profileFormEl.querySelector("#profile-edit-status");
  const firstInput = profileFormEl.querySelector("#profile-displayName");
  const saveBtn = profileFormEl.querySelector("#profile-save-btn");
  const inlineInputs = profileFormEl.querySelectorAll(".profile-inline-input");

  const setEditing = (active, focusField) => {
    if (!personalPanel) return;
    personalPanel.classList.toggle("is-editing", active);
    if (editToggle) {
      const labelSpan = editToggle.querySelector("span");
      if (labelSpan) labelSpan.textContent = active ? "Editing Active" : "Edit Profile";
      editToggle.setAttribute("aria-pressed", active ? "true" : "false");
    }
    if (editStatus) {
      editStatus.textContent = active
        ? "Editing enabled — click Save Profile when finished"
        : "Click fields or Edit Profile to update";
    }
    if (active && focusField && firstInput) {
      firstInput.focus();
      const len = firstInput.value.length;
      firstInput.setSelectionRange(len, len);
    }
  };

  if (editToggle) {
    editToggle.addEventListener("click", (event) => {
      event.preventDefault();
      const next = !(personalPanel && personalPanel.classList.contains("is-editing"));
      setEditing(next, next);
    });
  }

  inlineInputs.forEach((input) => {
    input.addEventListener("focus", () => {
      if (personalPanel && !personalPanel.classList.contains("is-editing")) {
        setEditing(true, false);
      }
    });
  });

  profileFormEl.addEventListener("submit", () => {
    if (saveBtn) {
      saveBtn.classList.add("is-saving");
      const labelSpan = saveBtn.querySelector("span");
      if (labelSpan) labelSpan.textContent = "Saving...";
    }
  });
}
})();
