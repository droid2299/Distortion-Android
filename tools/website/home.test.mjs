import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { fileURLToPath } from "node:url";

test("previews, motion, theme and APK selection work across screen sizes", async (t) => {
  const browser = await chromium.launch({ channel: "chrome" });
  t.after(() => browser.close());
  const page = await browser.newPage({
    colorScheme: "light",
    reducedMotion: "reduce",
  });
  page.setDefaultTimeout(8000);
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  const site = "https://site.test";
  const repo = "https://github.com/droid2299/Distortion-Android";
  const builds = ["ARMv8", "universal", "ARMv7", "TV"];
  let offline = false;
  await page.route("**/*", (route) => {
    const url = new URL(route.request().url());
    if (url.origin === site)
      return route.fulfill({
        path: fileURLToPath(
          new URL("../../docs" + url.pathname, import.meta.url),
        ),
      });
    if (
      offline ||
      url.hostname !== "api.github.com" ||
      !url.pathname.endsWith("/releases/latest")
    )
      return route.abort();
    return route.fulfill({
      headers: { "access-control-allow-origin": "*" },
      json: {
        tag_name: "v1.3.1",
        assets: builds.map((abi) => ({
          name: "Distortion-1.3.1-" + abi + ".apk",
        })),
      },
    });
  });
  await page.goto(site + "/index.html");
  await page.evaluate(() => document.fonts.ready);
  for (const width of [320, 390, 768, 801, 1024, 1440]) {
    await page.setViewportSize({ width, height: 840 });
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth),
      width,
    );
    assert.equal(
      await page.locator('header a[href="stats.html"]:visible').count(),
      1,
    );
  }
  for (const abi of builds)
    assert.equal(
      await page.getAttribute('[data-build="' + abi + '"]', "href"),
      repo + "/releases/download/v1.3.1/Distortion-1.3.1-" + abi + ".apk",
    );
  assert.equal(await page.isVisible("#spin"), false);
  await page.press("#prev", "Enter");
  assert.equal(await page.textContent("#caption"), "Anonymous activity");
  for (let i = 0; i < 10; i++) {
    await page.click("#next");
    await page
      .locator('.screen img[aria-hidden="false"]')
      .evaluate((img) => img.decode());
  }
  await page.click("#theme");
  assert.equal(await page.getAttribute("#theme", "aria-pressed"), "true");
  await page.emulateMedia({ reducedMotion: "no-preference" });
  await page.click("#spin");
  assert.equal(
    await page
      .locator(".spin")
      .evaluate((el) => getComputedStyle(el).animationPlayState),
    "paused",
  );
  offline = true;
  await page.goto(site + "/index.html?offline#ai");
  assert.equal(await page.locator("#ai").evaluate((el) => el.open), true);
  await page.press("#ai summary", "Enter");
  assert.equal(await page.locator("details[open]").count(), 0);
  await page.click("#privacy summary");
  assert.equal(await page.locator("details[open]").count(), 1);
  assert.match(
    await page.getAttribute(".preview img", "src"),
    /privacy-counter.jpg$/,
  );
  assert.equal(await page.getAttribute("#theme", "aria-pressed"), "true");
  for (const href of await page
    .locator("[data-build]")
    .evaluateAll((links) => links.map((a) => a.href)))
    assert.equal(href, repo + "/releases/latest");
  assert.deepEqual(errors, []);
});
