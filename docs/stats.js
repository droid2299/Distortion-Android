import { githubMetrics, monthlyChange } from "./release-metrics.js";
import { addUtcDays, validateSnapshot, monthMetrics, rollingAverage } from "./stats-model.js";

(() => {
  "use strict";

  const ENDPOINT = "https://count.distortion-music.workers.dev/public-stats";
  const AUTO_REFRESH_MS = 60_000;

  const state = {
    raw: null,
    selectedMonth: null,
    rangeDays: 7,
    sortKey: "date",
    sortDir: "desc",
    activeIndex: -1,
    series: [],
  };

  const els = {
    body: document.body,
    themeToggle: document.getElementById("themeToggle"),
    liveDot: document.getElementById("liveDot"),
    statusChip: document.getElementById("statusChip"),
    refreshBtn: document.getElementById("refreshBtn"),
    retryBtn: document.getElementById("retryBtn"),
    errorBanner: document.getElementById("errorBanner"),
    errorMessage: document.getElementById("errorMessage"),
    mauValue: document.getElementById("mauValue"),
    mauCaption: document.getElementById("mauCaption"),
    monthSelect: document.getElementById("monthSelect"),
    dauTodayValue: document.getElementById("dauTodayValue"),
    dauTodayDate: document.getElementById("dauTodayDate"),
    stickinessValue: document.getElementById("stickinessValue"),
    peakDaySub: document.getElementById("peakDaySub"),
    latestShareValue: document.getElementById("latestShareValue"),
    latestShareSub: document.getElementById("latestShareSub"),
    rangeGroup: document.getElementById("rangeGroup"),
    readoutDate: document.getElementById("readoutDate"),
    readoutVal: document.getElementById("readoutVal"),
    readoutShare: document.getElementById("readoutShare"),
    windowSummary: document.getElementById("windowSummary"),
    chartSvg: document.getElementById("dauChart"),
    chartGrid: document.getElementById("chartGrid"),
    chartArea: document.getElementById("chartArea"),
    chartLine: document.getElementById("chartLine"),
    chartCrosshair: document.getElementById("chartCrosshair"),
    chartPoints: document.getElementById("chartPoints"),
    chartAxes: document.getElementById("chartAxes"),
    versionTitle: document.getElementById("versionTitle"),
    versionTotalLabel: document.getElementById("versionTotalLabel"),
    adoptionBar: document.getElementById("adoptionBar"),
    versionList: document.getElementById("versionList"),
    monthCountLabel: document.getElementById("monthCountLabel"),
    monthList: document.getElementById("monthList"),
    ledgerTable: document.getElementById("ledgerTable"),
    ledgerBody: document.getElementById("ledgerBody"),
    rawJson: document.getElementById("rawJson"),
    copyJsonBtn: document.getElementById("copyJsonBtn"),
    copyStatus: document.getElementById("copyStatus"),
  };

  const numFmt = new Intl.NumberFormat(undefined);
  const pctFmt = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
  const decFmt = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });

  /* ---------------- Theme Toggle (Two-State Modern Web Guidance) ---------------- */
  const metaScheme = document.querySelector('meta[name="color-scheme"]');
  const osDarkMq = window.matchMedia("(prefers-color-scheme: dark)");

  function getStoredScheme() {
    try {
      const val = localStorage.getItem("color-scheme");
      return val === "light" || val === "dark" ? val : null;
    } catch {
      return null;
    }
  }

  function applySchemeMeta(stored) {
    if (metaScheme) {
      metaScheme.content = stored || "light dark";
    }
  }

  function toggleTheme() {
    const osScheme = osDarkMq.matches ? "dark" : "light";
    const rendered = getStoredScheme() || osScheme;
    const target = rendered === "dark" ? "light" : "dark";

    if (target === osScheme) {
      try { localStorage.removeItem("color-scheme"); } catch {}
      applySchemeMeta(null);
    } else {
      try { localStorage.setItem("color-scheme", target); } catch {}
      applySchemeMeta(target);
    }
  }

  if (els.themeToggle) {
    els.themeToggle.addEventListener("click", toggleTheme);
  }
  window.addEventListener("storage", (event) => {
    if (event.key === "color-scheme") {
      applySchemeMeta(getStoredScheme());
    }
  });

  /* ---------------- UTC Date Helpers (No local TZ drift) ---------------- */
  function formatShortUtcDate(isoDay) {
    const [y, m, d] = isoDay.split("-").map(Number);
    const dt = new Date(Date.UTC(y, m - 1, d));
    return new Intl.DateTimeFormat(undefined, {
      month: "short",
      day: "numeric",
      timeZone: "UTC",
    }).format(dt);
  }

  function formatMonthLabel(isoMonth) {
    const [y, m] = isoMonth.split("-").map(Number);
    const dt = new Date(Date.UTC(y, m - 1, 1));
    return new Intl.DateTimeFormat(undefined, {
      month: "long",
      year: "numeric",
      timeZone: "UTC",
    }).format(dt);
  }

  function compareVersionsDesc(a, b) {
    const pa = a.split(".").map(Number);
    const pb = b.split(".").map(Number);
    for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
      const diff = (pb[i] || 0) - (pa[i] || 0);
      if (diff !== 0) return diff;
    }
    return b.localeCompare(a);
  }

  function svgEl(tag, attrs = {}) {
    const el = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [k, v] of Object.entries(attrs)) {
      el.setAttribute(k, String(v));
    }
    return el;
  }

  /* ---------------- Data Fetching ---------------- */
  async function loadStats() {
    if (els.refreshBtn.disabled) return;
    els.refreshBtn.disabled = true;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    els.liveDot.dataset.state = "loading";
    els.statusChip.textContent = "Syncing…";

    try {
      const response = await fetch(ENDPOINT, {
        headers: { Accept: "application/json" },
        cache: "no-cache",
        signal: controller.signal,
      });
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
      }
      const data = validateSnapshot(await response.json());
      const followLatest = !state.raw || state.selectedMonth === getSortedMonths()[0];
      state.raw = data;
      const months = getSortedMonths();
      if (followLatest || !months.includes(state.selectedMonth)) {
        state.selectedMonth = months[0];
      }

      els.errorBanner.hidden = true;
      els.body.classList.remove("is-loading");
      els.liveDot.dataset.state = "live";
      const timeUtc = state.raw.generated_at.slice(11, 16);
      els.statusChip.textContent = `Live · ${timeUtc} UTC`;

      renderAll();
    } catch (err) {
      els.liveDot.dataset.state = "error";
      els.body.classList.remove("is-loading");
      els.statusChip.textContent = state.raw ? "Stale · " + state.raw.generated_at.slice(0, 16).replace("T", " ") + " UTC" : "Unavailable";
      els.errorMessage.textContent = `Unable to fetch live counts (${err.message}).`;
      els.errorBanner.hidden = false;
    } finally {
      clearTimeout(timeout);
      els.refreshBtn.disabled = false;
    }
  }

  function getSortedMonths() {
    const set = new Set(Object.keys(state.raw?.mau || {}));
    for (const key of Object.keys(state.raw?.versions || {})) {
      const m = key.split(":")[0];
      if (m) set.add(m);
    }
    for (const day of Object.keys(state.raw.dau)) set.add(day.slice(0, 7));
    return Array.from(set).sort((a, b) => b.localeCompare(a));
  }

  function getVersionsForMonth(month) {
    const entries = [];
    for (const [k, count] of Object.entries(state.raw.versions)) {
      const [m, ver] = k.split(":");
      if (m === month && ver && Number.isFinite(count) && count > 0) {
        entries.push({ version: ver, count });
      }
    }
    entries.sort((a, b) => compareVersionsDesc(a.version, b.version));
    return entries;
  }

  /* ---------------- Rendering ---------------- */
  function renderAll() {
    if (!state.raw) return;
    renderMonthSelector();
    renderHeroMetrics();
    renderChart();
    renderVersions();
    renderMonthlyHistory();
    renderLedger();
    renderRawJson();
  }

  function renderMonthSelector() {
    const months = getSortedMonths();
    els.monthSelect.replaceChildren();
    for (const m of months) {
      const opt = document.createElement("option");
      opt.value = m;
      opt.textContent = `${m} (${formatMonthLabel(m)})`;
      opt.selected = m === state.selectedMonth;
      els.monthSelect.appendChild(opt);
    }
  }

  function renderHeroMetrics() {
    const month = state.selectedMonth;
    const { day, daily, monthly, peak, ratio } = monthMetrics(state.raw, month);
    els.mauValue.textContent = monthly == null ? "—" : numFmt.format(monthly);
    els.mauCaption.textContent = `Estimated active installs in ${formatMonthLabel(month)} (UTC)`;
    els.dauTodayValue.textContent = day ? numFmt.format(daily) : "—";
    els.dauTodayDate.textContent = day ? `${day} UTC` : "No retained daily reports";
    els.stickinessValue.textContent = ratio == null ? "—" : `${pctFmt.format(ratio)}%`;
    els.peakDaySub.textContent = peak
      ? `Peak: ${numFmt.format(state.raw.dau[peak])} on ${formatShortUtcDate(peak)}`
      : "Peak unavailable";

    const versions = getVersionsForMonth(month);
    const verTotal = versions.reduce((acc, item) => acc + item.count, 0);
    if (versions.length > 0 && verTotal > 0) {
      const newest = versions[0];
      const share = (newest.count / verTotal) * 100;
      els.latestShareValue.textContent = `${pctFmt.format(share)}%`;
      els.latestShareSub.textContent = `v${newest.version} (${numFmt.format(newest.count)} of ${numFmt.format(verTotal)})`;
    } else {
      els.latestShareValue.textContent = "—";
      els.latestShareSub.textContent = "No version pings yet";
    }
  }

  function renderChart() {
    const days = state.rangeDays;
    const snapshotDay = state.raw.generated_at.slice(0, 10);
    const [year, month] = state.selectedMonth.split("-").map(Number);
    const endDay = snapshotDay.startsWith(state.selectedMonth)
      ? snapshotDay : new Date(Date.UTC(year, month, 0)).toISOString().slice(0, 10);
    const dauMap = state.raw.dau;
    const series = [];

    for (let i = days - 1; i >= 0; i--) {
      const date = addUtcDays(endDay, -i);
      const val = Number(dauMap[date] || 0);
      series.push({ date, value: val, recorded: Object.prototype.hasOwnProperty.call(dauMap, date) });
    }
    state.series = series;

    const width = 680;
    const height = 280;
    const pad = { top: 20, right: 16, bottom: 34, left: 40 };
    const plotW = width - pad.left - pad.right;
    const plotH = height - pad.top - pad.bottom;

    const maxVal = Math.max(...series.map((d) => d.value), 0);
    // Clean integer Y-axis ceiling (never fractional users!)
    const yMax = maxVal <= 4 ? Math.max(4, maxVal) : Math.ceil(maxVal * 1.15);
    const tickCount = yMax <= 4 ? yMax : 4;
    const yTicks = [];
    for (let i = 0; i <= tickCount; i++) {
      yTicks.push(Math.round((yMax / tickCount) * i));
    }
    const uniqueTicks = Array.from(new Set(yTicks));

    const xFor = (i) =>
      series.length <= 1 ? pad.left + plotW / 2 : pad.left + (i / (series.length - 1)) * plotW;
    const yFor = (v) => pad.top + plotH - (v / yMax) * plotH;

    // 1) Gridlines + Y labels
    els.chartGrid.replaceChildren();
    for (const tick of uniqueTicks) {
      const y = yFor(tick);
      els.chartGrid.appendChild(
        svgEl("line", {
          x1: pad.left,
          y1: y,
          x2: width - pad.right,
          y2: y,
          class: tick === 0 ? "chart-axis-line" : "chart-grid-line",
        })
      );
      const label = svgEl("text", {
        x: pad.left - 10,
        y: y + 4,
        "text-anchor": "end",
        class: "chart-tick-label",
      });
      label.textContent = numFmt.format(tick);
      els.chartGrid.appendChild(label);
    }

    // 2) Line & Area Path
    const coords = series.map((d, i) => ({ x: xFor(i), y: yFor(d.value), ...d }));
    const segments = [];
    coords.forEach((point, i) => {
      if (!point.recorded) return;
      if (!coords[i - 1]?.recorded) segments.push([]);
      segments.at(-1).push(point);
    });
    const line = points => points.map(({x, y}, i) => `${i ? "L" : "M"}${x},${y}`).join(" ");
    const bottom = pad.top + plotH;
    els.chartLine.setAttribute("d", segments.map(line).join(" "));
    els.chartArea.setAttribute("d", segments.map(points =>
      `${line(points)} L${points.at(-1).x},${bottom} L${points[0].x},${bottom} Z`
    ).join(" "));

    // 3) X-axis labels (evenly spaced, never colliding)
    els.chartAxes.replaceChildren();
    const maxLabels = days <= 7 ? 7 : 6;
    const step = Math.max(1, Math.ceil((series.length - 1) / (maxLabels - 1)));
    const labelIndices = new Set([0, series.length - 1]);
    for (let i = 0; i < series.length; i += step) {
      labelIndices.add(i);
    }
    for (const idx of Array.from(labelIndices).sort((a, b) => a - b)) {
      // Avoid crowding near final label
      if (idx !== series.length - 1 && series.length - 1 - idx < step * 0.45) continue;
      const pt = coords[idx];
      const anchor = idx === 0 ? "start" : idx === series.length - 1 ? "end" : "middle";
      const t = svgEl("text", {
        x: pt.x,
        y: height - 8,
        "text-anchor": anchor,
        class: "chart-tick-label",
      });
      t.textContent = formatShortUtcDate(pt.date);
      els.chartAxes.appendChild(t);
    }

    // 4) Interactive data points
    els.chartPoints.replaceChildren();
    coords.forEach((pt, idx) => {
      if (!pt.recorded) return;
      const showBold = pt.value > 0 || days <= 14;
      const circle = svgEl("circle", {
        cx: pt.x,
        cy: pt.y,
        r: showBold ? (pt.value > 0 ? 4.5 : 3) : 2.5,
        class: pt.value > 0 ? "chart-dot" : "chart-dot-muted",
        tabindex: "0",
        role: "button",
        "aria-label": `${pt.date} UTC: ${numFmt.format(pt.value)} active installs`,
        "data-index": idx,
      });

      const activate = () => setActiveChartPoint(idx, coords, pad, plotH);
      circle.addEventListener("mouseenter", activate);
      circle.addEventListener("focus", activate);
      circle.addEventListener("click", activate);
      els.chartPoints.appendChild(circle);
    });

    // Default readout to latest reported point, including an explicit zero
    let defaultIdx = coords.length - 1;
    for (let i = coords.length - 1; i >= 0; i--) {
      if (coords[i].recorded) {
        defaultIdx = i;
        break;
      }
    }
    els.chartCrosshair.style.display = segments.length ? "" : "none";
    if (segments.length) setActiveChartPoint(defaultIdx, coords, pad, plotH);
    else {
      els.readoutDate.textContent = "No reports in this window";
      els.readoutVal.textContent = els.readoutShare.textContent = "";
    }

    const activeDaysCount = series.filter((d) => d.value > 0).length;
    els.windowSummary.textContent = `${days}D UTC through ${endDay} · ${activeDaysCount} active ${activeDaysCount === 1 ? "day" : "days"}`;
  }

  function setActiveChartPoint(idx, coords, pad, plotH) {
    const pt = coords[idx];
    if (!pt) return;
    state.activeIndex = idx;

    els.chartCrosshair.setAttribute("x1", pt.x);
    els.chartCrosshair.setAttribute("x2", pt.x);
    els.chartCrosshair.setAttribute("y1", pad.top);
    els.chartCrosshair.setAttribute("y2", pad.top + plotH);
    els.chartCrosshair.removeAttribute("hidden");

    els.chartPoints.querySelectorAll("circle").forEach((c, i) => {
      c.dataset.active = Number(c.dataset.index) === idx ? "true" : "false";
    });

    const monthKey = pt.date.slice(0, 7);
    const monthMau = Number(state.raw.mau[monthKey] || 0);
    const share = monthMau > 0 ? (pt.value / monthMau) * 100 : null;

    els.readoutDate.textContent = `${pt.date} UTC`;
    els.readoutVal.textContent = `${numFmt.format(pt.value)} ${pt.value === 1 ? "install" : "installs"}`;
    els.readoutShare.textContent = share !== null && pt.value > 0 ? `${pctFmt.format(share)}% of ${monthKey} MAU` : "";
  }

  function renderVersions() {
    const month = state.selectedMonth;
    const versions = getVersionsForMonth(month);
    const total = versions.reduce((sum, item) => sum + item.count, 0);
    const palette = ["var(--signal)", "var(--series-2)", "var(--series-3)", "var(--series-4)"];

    els.versionTitle.textContent = `Versions in ${month}`;
    els.versionTotalLabel.textContent = `${numFmt.format(total)} reported`;
    els.adoptionBar.replaceChildren();
    els.versionList.replaceChildren();

    if (versions.length === 0) {
      const li = document.createElement("li");
      li.style.color = "var(--muted)";
      li.style.fontSize = "0.875rem";
      li.textContent = "No version pings recorded for this month yet.";
      els.versionList.appendChild(li);
      return;
    }

    versions.forEach((item, idx) => {
      const color = palette[Math.min(idx, palette.length - 1)];
      const pct = total > 0 ? (item.count / total) * 100 : 0;

      const seg = document.createElement("div");
      seg.className = "adoption-seg";
      seg.style.flexGrow = String(item.count);
      seg.style.background = color;
      seg.title = `v${item.version}: ${numFmt.format(item.count)} (${pctFmt.format(pct)}%)`;
      els.adoptionBar.appendChild(seg);

      const li = document.createElement("li");
      li.className = "version-row";

      const swatch = document.createElement("span");
      swatch.className = "swatch";
      swatch.style.background = color;
      swatch.setAttribute("aria-hidden", "true");

      const tag = document.createElement("span");
      tag.className = "ver-tag";
      tag.textContent = `v${item.version}`;
      if (idx === 0) {
        const badge = document.createElement("span");
        badge.className = "ver-badge";
        badge.textContent = "Latest";
        tag.appendChild(badge);
      }

      const countEl = document.createElement("span");
      countEl.className = "ver-count num";
      countEl.textContent = numFmt.format(item.count);

      const pctEl = document.createElement("span");
      pctEl.className = "ver-pct num";
      pctEl.textContent = `${pctFmt.format(pct)}%`;

      li.append(swatch, tag, countEl, pctEl);
      els.versionList.appendChild(li);
    });
  }

  function renderMonthlyHistory() {
    const {mau, dau, generated_at} = state.raw;
    const change = monthlyChange(mau, state.selectedMonth, generated_at);
    document.getElementById("growth").textContent = change == null
      ? "Growth needs two consecutive closed months with a nonzero baseline."
      : `${state.selectedMonth} vs previous month: ${change > 0 ? "+" : ""}${pctFmt.format(change)}%`;
    const peak = Object.keys(dau).sort().reduce((best, day) => !best || dau[day] > dau[best] ? day : best, null);
    document.getElementById("historicPeak").textContent = peak
      ? `Highest retained day: ${numFmt.format(dau[peak])} on ${peak} UTC` : "No retained daily history.";
    const months = getSortedMonths();
    const maxMau = Math.max(...months.map((m) => Number(state.raw.mau[m] || 0)), 1);
    els.monthCountLabel.textContent = `${months.length} ${months.length === 1 ? "month" : "months"}`;
    els.monthList.replaceChildren();

    for (const m of months) {
      const count = state.raw.mau[m];
      const pct = Math.max(4, Math.round((count / maxMau) * 100));

      const li = document.createElement("li");
      li.className = "month-row";

      const meta = document.createElement("div");
      meta.className = "month-meta";

      const label = document.createElement("span");
      label.className = "mono";
      label.style.fontSize = "0.8125rem";
      label.textContent = `${m} · ${formatMonthLabel(m)}`;

      const val = document.createElement("strong");
      val.className = "num";
      val.textContent = count == null ? "—" : `${numFmt.format(count)} MAU`;

      meta.append(label, val);

      const track = document.createElement("div");
      track.className = "month-track";
      const fill = document.createElement("div");
      fill.className = "month-fill";
      fill.style.inlineSize = `${count > 0 ? pct : 0}%`;
      if (m !== state.selectedMonth) {
        fill.style.background = "var(--series-3)";
      }
      track.appendChild(fill);

      li.append(meta, track);
      els.monthList.appendChild(li);
    }
  }

  function buildLedgerRows() {
    const dauMap = state.raw.dau;
    const allDates = Object.keys(dauMap).sort();

    return allDates.map((date) => {
      const dau = Number(dauMap[date] || 0);
      const monthMau = Number(state.raw.mau[date.slice(0, 7)] || 0);
      const share = monthMau > 0 ? (dau / monthMau) * 100 : null;
      const avg7 = rollingAverage(dauMap, date);
      return { date, dau, share, avg7 };
    });
  }

  function renderLedger() {
    const rows = buildLedgerRows();
    const maxDau = Math.max(...rows.map((r) => r.dau), 1);

    const dir = state.sortDir === "asc" ? 1 : -1;
    rows.sort((a, b) => {
      if (state.sortKey === "date") return a.date.localeCompare(b.date) * dir;
      if (a[state.sortKey] == null || b[state.sortKey] == null) return Number(a[state.sortKey] == null) - Number(b[state.sortKey] == null);
      return (a[state.sortKey] - b[state.sortKey]) * dir;
    });

    // Update aria-sort indicators
    els.ledgerTable.querySelectorAll("thead th").forEach((th) => {
      const btn = th.querySelector(".sort-btn");
      const ind = th.querySelector(".sort-ind");
      if (!btn || !ind) return;
      if (btn.dataset.sort === state.sortKey) {
        th.setAttribute("aria-sort", state.sortDir === "asc" ? "ascending" : "descending");
        ind.textContent = state.sortDir === "asc" ? "↑" : "↓";
      } else {
        th.setAttribute("aria-sort", "none");
        ind.textContent = "";
      }
    });

    els.ledgerBody.replaceChildren();
    if (rows.length === 0) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 4;
      td.style.color = "var(--muted)";
      td.textContent = "No daily counts recorded yet.";
      tr.appendChild(td);
      els.ledgerBody.appendChild(tr);
      return;
    }

    for (const row of rows) {
      const tr = document.createElement("tr");

      const th = document.createElement("th");
      th.scope = "row";
      th.textContent = row.date;

      const tdDau = document.createElement("td");
      tdDau.className = "is-num num";
      const barWrap = document.createElement("span");
      barWrap.className = "bar-cell";
      const miniBar = document.createElement("span");
      miniBar.className = "mini-bar";
      miniBar.setAttribute("aria-hidden", "true");
      const miniFill = document.createElement("span");
      miniFill.style.inlineSize = `${Math.max(0, Math.round((row.dau / maxDau) * 100))}%`;
      miniBar.appendChild(miniFill);
      const dauTxt = document.createElement("strong");
      dauTxt.textContent = numFmt.format(row.dau);
      barWrap.append(miniBar, dauTxt);
      tdDau.appendChild(barWrap);

      const tdShare = document.createElement("td");
      tdShare.className = "is-num num mono";
      tdShare.textContent = row.share == null ? "—" : `${pctFmt.format(row.share)}%`;

      const tdAvg = document.createElement("td");
      tdAvg.className = "is-num num mono";
      tdAvg.textContent = row.avg7 == null ? "—" : decFmt.format(row.avg7);

      tr.append(th, tdDau, tdShare, tdAvg);
      els.ledgerBody.appendChild(tr);
    }
  }

  function renderRawJson() {
    els.rawJson.textContent = JSON.stringify(state.raw, null, 2);
  }

  /* ---------------- Event Wiring ---------------- */
  els.monthSelect.addEventListener("change", (e) => {
    if (!state.raw) return;
    state.selectedMonth = e.target.value;
    renderChart();
    renderHeroMetrics();
    renderVersions();
    renderMonthlyHistory();
  });

  els.rangeGroup.addEventListener("change", (e) => {
    const val = Number(e.target.value);
    if (val === 7 || val === 30 || val === 90) {
      state.rangeDays = val;
      if (state.raw) renderChart();
    }
  });

  els.ledgerTable.querySelectorAll(".sort-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      const key = btn.dataset.sort;
      if (state.sortKey === key) {
        state.sortDir = state.sortDir === "desc" ? "asc" : "desc";
      } else {
        state.sortKey = key;
        state.sortDir = "desc";
      }
      if (state.raw) renderLedger();
    });
  });

  let repoLoading = false;
  let lastUpdate = "";
  async function loadReleases() {
    if (repoLoading) return;
    repoLoading = true;
    const status = document.getElementById("repoStatus");
    try {
      const { downloads, stars, forks, timeline } = await githubMetrics();
      const rows = timeline.map(item => {
        const row = document.createElement("li");
        row.className = "month-meta";
        const link = document.createElement("a");
        link.className = "text-link";
        link.href = item.url;
        link.textContent = item.tag + " · " + item.published.slice(0, 10);
        const total = document.createElement("strong");
        total.textContent = numFmt.format(item.downloads);
        row.append(link, total);
        return row;
      });
      document.getElementById("timeline").replaceChildren(...rows);
      for (const [id, value] of Object.entries({apkCount: downloads, stars, forks})) {
        document.getElementById(id).textContent = numFmt.format(value);
      }
      lastUpdate = new Date().toISOString().slice(0, 16).replace("T", " ") + " UTC";
      status.textContent = "Downloads by release · Updated " + lastUpdate;
    } catch {
      status.textContent = lastUpdate ? "GitHub unavailable · Last updated " + lastUpdate
        : "GitHub unavailable. Use Refresh to try again.";
    } finally {
      repoLoading = false;
    }
  }

  // Release totals change more slowly than daily reports. Avoid exhausting public API quotas.
  loadReleases();
  els.refreshBtn.addEventListener("click", () => {
    loadStats();
    loadReleases();
  });
  els.retryBtn.addEventListener("click", loadStats);

  els.copyJsonBtn.addEventListener("click", async () => {
    if (!state.raw) return;
    try {
      await navigator.clipboard.writeText(JSON.stringify(state.raw, null, 2));
      els.copyStatus.textContent = "Copied";
      setTimeout(() => { els.copyStatus.textContent = ""; }, 1800);
    } catch {
      els.copyStatus.textContent = "Clipboard blocked";
    }
  });

  // Boot + quiet background refresh when tab is visible
  loadStats();
  setInterval(() => {
    if (document.visibilityState === "visible") {
      loadStats();
    }
  }, AUTO_REFRESH_MS);
})();
