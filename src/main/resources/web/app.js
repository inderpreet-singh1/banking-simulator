"use strict";

const themeToggle = document.querySelector("#theme-toggle");
let savedTheme = "light";
try { savedTheme = localStorage.getItem("banking-theme") === "dark" ? "dark" : "light"; } catch (_) { /* Storage may be disabled by browser policy. */ }
document.documentElement.dataset.theme = savedTheme;
if (themeToggle) {
  const updateThemeButton = () => {
    const dark = document.documentElement.dataset.theme === "dark";
    themeToggle.textContent = dark ? "Light mode" : "Dark mode";
    themeToggle.setAttribute("aria-pressed", String(dark));
  };
  updateThemeButton();
  themeToggle.addEventListener("click", () => {
    document.documentElement.dataset.theme = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
    try { localStorage.setItem("banking-theme", document.documentElement.dataset.theme); } catch (_) { /* Theme still applies for this page. */ }
    updateThemeButton();
  });
}
document.querySelectorAll(".toast").forEach((toast) => {
  window.setTimeout(() => toast.classList.add("toast-hiding"), 4800);
  window.setTimeout(() => toast.remove(), 5400);
});

document.querySelectorAll("form[data-once]").forEach((form) => {
  form.addEventListener("submit", () => {
    if (form.matches("[data-confirm-transfer], [data-confirm-reversal], [data-confirm-deposit], [data-confirm-withdraw]") && form.dataset.confirmed !== "true") return;
    const button = form.querySelector("button[type=submit],button:not([type])");
    if (button) {
      button.disabled = true;
      button.textContent = "Processing…";
    }
  });
});

const confirmation = document.querySelector("#confirm-dialog");
if (confirmation) {
  const message = confirmation.querySelector("#confirm-message");
  const accept = confirmation.querySelector("[data-confirm-accept]");
  let pendingForm = null;
  document.querySelectorAll("form[data-confirm-transfer], form[data-confirm-reversal], form[data-confirm-deposit], form[data-confirm-withdraw]").forEach((form) => {
    form.addEventListener("submit", (event) => {
      if (form.dataset.confirmed === "true") {
        delete form.dataset.confirmed;
        return;
      }
      event.preventDefault();
      pendingForm = form;
      if (form.matches("[data-confirm-transfer]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm transfer";
        message.textContent = `Transfer ${form.elements.amount.value} from account ${form.elements.source.value} to account ${form.elements.destination.value}?`;
      } else if (form.matches("[data-confirm-deposit]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm deposit";
        message.textContent = `Deposit ${form.elements.amount.value} into account ${form.elements.account.value}?`;
      } else if (form.matches("[data-confirm-withdraw]")) {
        confirmation.querySelector("#confirm-title").textContent = "Confirm withdrawal";
        message.textContent = `Withdraw ${form.elements.amount.value} from account ${form.elements.account.value}?`;
      } else {
        confirmation.querySelector("#confirm-title").textContent = "Confirm transaction reversal";
        message.textContent = `Reverse successful transaction ${form.elements.transactionId.value.trim()}? This creates a permanent audit entry and cannot be undone.`;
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

const chart = document.querySelector("#activity-chart");
const range = document.querySelector("#analytics-days");
if (chart && range) {
  let chartState = null;
  const tooltip = document.querySelector("#chart-tooltip");
  const summary = document.querySelector("#analytics-summary");
  const accounts = document.querySelector("#account-statistics");
  const palette = { DEPOSIT: "#087a55", WITHDRAW: "#b42318", TRANSFER: "#4169e1" };

  function draw(data) {
    const rect = chart.getBoundingClientRect();
    const scale = window.devicePixelRatio || 1;
    const width = Math.max(320, rect.width);
    const height = 300;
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
    const plot = { left: 58, right: width - 18, top: 22, bottom: height - 43 };
    const max = Math.max(1, ...Object.values(series).flat());
    ctx.font = "11px Segoe UI, sans-serif";
    ctx.strokeStyle = "#e5eaf1";
    ctx.fillStyle = "#77869a";
    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i += 1) {
      const y = plot.bottom - ((plot.bottom - plot.top) * i) / 4;
      ctx.beginPath(); ctx.moveTo(plot.left, y); ctx.lineTo(plot.right, y); ctx.stroke();
      ctx.fillText((max * i / 4).toFixed(0), 8, y + 4);
    }
    const xAt = (index) => plot.left + (days.length < 2 ? 0 : index * (plot.right - plot.left) / (days.length - 1));
    for (const [type, values] of Object.entries(series)) {
      ctx.beginPath(); ctx.strokeStyle = palette[type]; ctx.lineWidth = 2;
      values.forEach((value, index) => {
        const x = xAt(index); const y = plot.bottom - value / max * (plot.bottom - plot.top);
        if (index === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      });
      ctx.stroke();
    }
    const tick = Math.max(1, Math.ceil(days.length / 7));
    days.forEach((day, index) => {
      if (index % tick === 0 || index === days.length - 1) {
        ctx.fillStyle = "#77869a";
        ctx.fillText(day.slice(5), xAt(index) - 16, height - 15);
      }
    });
    ctx.font = "12px Segoe UI, sans-serif";
    let legendX = plot.left;
    for (const [type, color] of Object.entries(palette)) {
      ctx.fillStyle = color; ctx.fillRect(legendX, 2, 10, 10);
      ctx.fillStyle = "#52647d"; ctx.fillText(type.toLowerCase(), legendX + 15, 11);
      legendX += 116;
    }
    chartState = { days, series, plot, xAt };
    const successes = data.statusCounts.SUCCESS || 0;
    const failures = data.statusCounts.FAILED || 0;
    summary.textContent = `${data.from} through ${data.through} · ${successes} successful · ${failures} failed`;
    summary.classList.remove("skeleton-loading"); summary.setAttribute("aria-busy", "false");
    chart.classList.remove("canvas-loading");
    accounts.replaceChildren();
    accounts.setAttribute("aria-busy", "false");
    for (const item of data.accounts) {
      const tile = document.createElement("div"); tile.className = "stat account-stat";
      const label = document.createElement("span"); label.textContent = `${item.type} · ${item.status} (${item.count})`;
      const balance = document.createElement("strong"); balance.textContent = item.balance;
      tile.append(label, balance); accounts.append(tile);
    }
    if (!data.accounts.length) accounts.textContent = "No account statistics available.";
  }

  async function loadAnalytics() {
    summary.textContent = "Loading analytics…";
    summary.classList.add("skeleton-loading"); summary.setAttribute("aria-busy", "true");
    chart.classList.add("canvas-loading"); accounts.setAttribute("aria-busy", "true");
    try {
      const response = await fetch(`/api/analytics?days=${encodeURIComponent(range.value)}`, { cache: "no-store" });
      if (!response.ok) throw new Error("Analytics are unavailable.");
      draw(await response.json());
    } catch (error) {
      summary.textContent = error.message;
      summary.classList.remove("skeleton-loading"); summary.setAttribute("aria-busy", "false");
      chart.classList.remove("canvas-loading"); accounts.setAttribute("aria-busy", "false");
      accounts.textContent = "Account statistics are temporarily unavailable.";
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
    tooltip.textContent = `${day} · ` + Object.entries(chartState.series).map(([type, values]) => `${type.toLowerCase()}: ${values[index].toFixed(2)}`).join(" · ");
  });
  chart.addEventListener("pointerleave", () => { tooltip.textContent = "Move over the chart to inspect daily totals."; });
  window.addEventListener("resize", loadAnalytics);
  loadAnalytics();
}

const monitor = document.querySelector("#live-monitor");
if (monitor) {
  const performanceSamples = [];
  const chartCanvases = {
    execution: document.querySelector("#performance-execution"),
    database: document.querySelector("#performance-database"),
    tps: document.querySelector("#performance-tps")
  };
  function drawPerformance(canvas, series) {
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || performanceSamples.length === 0) return;
    const scale = window.devicePixelRatio || 1;
    const width = rect.width;
    const height = 150;
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    const ctx = canvas.getContext("2d");
    ctx.scale(scale, scale);
    ctx.clearRect(0, 0, width, height);
    const values = series.flatMap((item) => performanceSamples.map(item.value));
    const maximum = Math.max(1, ...values);
    ctx.strokeStyle = "#e5eaf1";
    ctx.lineWidth = 1;
    for (let row = 0; row < 4; row++) {
      const y = 12 + row * 38;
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
      { key: "averageExecution", value: (sample) => sample.averageExecution, color: "#4169e1" },
      { key: "maximumExecution", value: (sample) => sample.maximumExecution, color: "#d69200" }
    ]);
    drawPerformance(chartCanvases.database, [
      { key: "averageDatabase", value: (sample) => sample.averageDatabase, color: "#087a55" },
      { key: "maximumDatabase", value: (sample) => sample.maximumDatabase, color: "#b42318" }
    ]);
    drawPerformance(chartCanvases.tps, [
      { key: "tps", value: (sample) => sample.tps, color: "#4169e1" }
    ]);
  }
  window.addEventListener("resize", drawPerformanceCharts);
  const renderList = (node, items, render) => {
    node.replaceChildren();
    if (!items.length) {
      const empty = document.createElement("p"); empty.className = "muted"; empty.textContent = "No current records."; node.append(empty); return;
    }
    for (const item of items) node.append(render(item));
  };
  const row = (title, detail, className = "monitor-row") => {
    const article = document.createElement("article"); article.className = className;
    const strong = document.createElement("strong"); strong.textContent = title;
    const small = document.createElement("span"); small.textContent = detail;
    article.append(strong, small); return article;
  };
  const fraudRow = (alert) => {
    const article = row(`${alert.severity} · ${alert.rule} · risk ${alert.riskScore}/100`, `${alert.actor} · ${alert.description} · ${alert.createdAt}${alert.reviewedBy ? ` · reviewed by ${alert.reviewedBy}` : ""}`, `monitor-row alert-${alert.severity.toLowerCase()}`);
    const reviewClass = ({ NEW: "pending", REVIEWED: "reviewed", DISMISSED: "dismissed", ESCALATED: "escalated" })[alert.reviewStatus] || "neutral";
    const reviewStatus = document.createElement("span");
    reviewStatus.className = `badge review-status ${reviewClass}`;
    reviewStatus.textContent = alert.reviewStatus === "NEW" ? "PENDING REVIEW" : alert.reviewStatus;
    article.append(reviewStatus);
    const form = document.createElement("form"); form.method = "post"; form.action = "/fraud-alert"; form.className = "fraud-review";
    const addHidden = (name, value) => { const input = document.createElement("input"); input.type = "hidden"; input.name = name; input.value = value; form.append(input); };
    addHidden("csrf", monitor.dataset.csrf); addHidden("alertId", alert.id);
    const status = document.createElement("select"); status.name = "status"; status.setAttribute("aria-label", "Fraud alert review status");
    for (const value of ["REVIEWED", "DISMISSED", "ESCALATED"]) {
      const option = document.createElement("option"); option.value = value; option.textContent = value;
      if (alert.reviewStatus === value) option.selected = true;
      status.append(option);
    }
    const notes = document.createElement("input"); notes.type = "text"; notes.name = "notes"; notes.maxLength = 500; notes.placeholder = "Review note (optional)";
    const save = document.createElement("button"); save.type = "submit"; save.className = "button secondary"; save.textContent = "Save review";
    form.append(status, notes, save); article.append(form); return article;
  };
  async function refreshMonitor() {
    try {
      const params = new URLSearchParams();
      const filters = { fraudRule: "#fraud-rule-filter", fraudStatus: "#fraud-status-filter", fraudSearch: "#fraud-search-filter",
        fraudFrom: "#fraud-from-filter", fraudThrough: "#fraud-through-filter" };
      for (const [name, selector] of Object.entries(filters)) {
        const value = document.querySelector(selector)?.value.trim();
        if (value) params.set(name, value);
      }
      const encodedFilters = params.toString();
      const suffix = encodedFilters ? `?${encodedFilters}` : "";
      const response = await fetch(`/api/monitor${suffix}`, { cache: "no-store" });
      if (!response.ok) throw new Error("Monitor temporarily unavailable.");
      const data = await response.json();
      for (const id of ["monitor-thread-names", "monitor-performance"]) {
        const element = document.getElementById(id);
        element.classList.remove("skeleton-loading"); element.setAttribute("aria-busy", "false");
      }
      for (const id of ["monitor-active-list", "monitor-recent", "fraud-alerts"]) {
        document.getElementById(id).setAttribute("aria-busy", "false");
      }
      document.querySelector("#monitor-active").textContent = data.activeCount;
      document.querySelector("#monitor-success").textContent = data.statusCounts.SUCCESS || 0;
      document.querySelector("#monitor-failed").textContent = data.statusCounts.FAILED || 0;
      document.querySelector("#monitor-threads").textContent = data.activeThreads.length;
      const fraud = data.fraudAnalytics;
      const ruleCounts = Object.entries(fraud.byRule).map(([rule, count]) => `${rule.replaceAll("_", " ")}: ${count}`).join(" · ") || "No alerts yet";
      document.querySelector("#fraud-analytics-summary").textContent = `${fraud.total} alerts · ${fraud.open} awaiting review · ${fraud.highRisk} high risk · average score ${fraud.averageRiskScore}/100 · ${ruleCounts}`;
      document.querySelector("#monitor-thread-names").textContent = data.activeThreads.length ? `Workers: ${data.activeThreads.join(", ")}` : "No transaction worker is active right now.";
      const performance = data.performance;
      document.querySelector("#monitor-performance").textContent = `Since app start: ${performance.completed} completed · average ${performance.averageExecutionMillis.toFixed(2)} ms · maximum ${performance.maximumExecutionMillis.toFixed(2)} ms · peak concurrency ${performance.maximumConcurrent} · ${performance.transactionsPerSecond.toFixed(2)} TPS · DB average ${performance.averageDatabaseMillis.toFixed(2)} ms · local lock contention ${performance.lockContentions} (${performance.averageLockWaitMillis.toFixed(2)} ms average wait) · account row-lock acquisition ${performance.averageAccountLockMillis.toFixed(2)} ms average`;
      performanceSamples.push({ averageExecution: performance.averageExecutionMillis, maximumExecution: performance.maximumExecutionMillis,
        averageDatabase: performance.averageDatabaseMillis, maximumDatabase: performance.maximumDatabaseMillis, tps: performance.transactionsPerSecond });
      if (performanceSamples.length > 30) performanceSamples.shift();
      drawPerformanceCharts();
      renderList(document.querySelector("#monitor-active-list"), data.activeOperations,
        (op) => row(`${op.type} · ${op.status}`, `${op.amount} · ${op.thread} · ${op.startedAt}`));
      renderList(document.querySelector("#monitor-recent"), data.recentTransactions,
        (tx) => row(`${tx.type} · ${tx.status} · ${tx.amount}`, `${tx.actor} · ${tx.createdAt} · ${tx.id}`));
      const fraudList = document.querySelector("#fraud-alerts");
      if (!fraudList.querySelector("form:focus-within")) renderList(fraudList, data.fraudAlerts, fraudRow);
    } catch (error) {
      const threadNames = document.querySelector("#monitor-thread-names");
      threadNames.textContent = error.message;
      threadNames.classList.remove("skeleton-loading"); threadNames.setAttribute("aria-busy", "false");
      const performanceSummary = document.querySelector("#monitor-performance");
      performanceSummary.textContent = "Performance metrics are temporarily unavailable.";
      performanceSummary.classList.remove("skeleton-loading"); performanceSummary.setAttribute("aria-busy", "false");
      for (const id of ["monitor-active-list", "monitor-recent", "fraud-alerts"]) {
        const list = document.getElementById(id); list.setAttribute("aria-busy", "false");
      }
    }
  }
  document.querySelector("#fraud-alert-filters")?.addEventListener("submit", (event) => {
    event.preventDefault(); refreshMonitor();
  });
  refreshMonitor();
  window.setInterval(refreshMonitor, 2000);
}
