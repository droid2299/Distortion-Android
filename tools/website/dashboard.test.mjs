import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { fileURLToPath } from "node:url";

const snapshot = {
  dau: { "2026-12-18": 8, "2026-12-31": 7, "2027-01-01": 5 },
  mau: { "2026-12": 29, "2027-01": 5 },
  versions: { "2026-12:1.3": 28, "2027-01:1.3": 5 },
  generated_at: "2027-01-01T21:55:10.702Z",
};
const release = {
  tag_name: "v1.3.1", published_at: "2026-12-19T17:30:13Z",
  assets: [{ name: "phone.apk", download_count: 57 }, { name: "SHA256SUMS", download_count: 8 }],
};

test("dashboard isolates outages and keeps UTC reporting periods consistent", async t => {
  const browser = await chromium.launch({channel: "chrome"});
  t.after(() => browser.close());
  const page = await browser.newPage({viewport: {width: 390, height: 844}, locale: "en-US"});
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  page.setDefaultTimeout(8000);
  await page.clock.setFixedTime(new Date(snapshot.generated_at));
  let counter = {};
  let github = true;
  const headers = {"access-control-allow-origin":"*"};
  await page.route("**/*", route => {
    const url = new URL(route.request().url());
    if (url.origin === "https://site.test") {
      return route.fulfill({path: fileURLToPath(new URL("../../docs" + url.pathname, import.meta.url))});
    }
    if (url.pathname === "/public-stats") return route.fulfill({headers, json: counter});
    if (url.hostname !== "api.github.com") return route.abort();
    if (!github) return route.fulfill({headers, status:403, body:""});
    const json = url.pathname.endsWith("/releases") ? [release] : {stargazers_count:12, forks_count:4};
    return route.fulfill({headers, json});
  });

  await page.goto("https://site.test/stats.html");
  await page.waitForSelector("#errorBanner");
  assert.equal(await page.innerText("#statusChip"), "Unavailable");
  await page.waitForFunction(() => document.querySelector("#apkCount").textContent === "57");
  await page.locator('input[value="90"]').evaluate(el => el.click());
  await page.locator(".sort-btn").first().evaluate(el => el.click());
  counter = snapshot;
  await page.click("#retryBtn");
  await page.waitForSelector("#ledgerBody tr");
  assert.equal(await page.locator("#chartPoints circle").count(),3);
  assert.equal(await page.innerText("#stickinessValue"), "100%");
  await page.selectOption("#monthSelect","2026-12");
  assert.equal(await page.innerText("#stickinessValue"), "24.1%");
  assert.equal(await page.innerText("#dauTodayDate"), "2026-12-31 UTC");
  assert.match(await page.innerText("#peakDaySub"), /8 on Dec 18/);
  assert.equal(await page.locator("#chartPoints circle").count(),2);
  assert.equal(await page.locator("#ledgerBody tr").first().locator("td").last().innerText(),"—");
  await page.click("#themeToggle");
  for (const width of [390, 768, 1440]) {
    await page.setViewportSize({width, height:900});
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width);
  }
  counter = {};
  github = false;
  await page.click("#refreshBtn");
  await page.waitForSelector("#errorBanner");
  await page.waitForFunction(() => document.querySelector("#repoStatus").textContent.includes("unavailable"));
  assert.match(await page.innerText("#statusChip"), /^Stale/);
  assert.equal(await page.innerText("#mauValue"), "29");
  assert.equal(await page.innerText("#apkCount"), "57");
  assert.deepEqual(errors, []);
});
