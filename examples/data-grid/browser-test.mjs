// Runs the demo in Chrome. Build the bundle first, or use `npm run test:browser`.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { after, before, test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import puppeteer from "puppeteer-core";

const repoRoot = fileURLToPath(new URL("../..", import.meta.url));
const port = process.env.PAVLOV_DATA_GRID_TEST_PORT ?? "5182";
const baseUrl = `http://localhost:${port}`;

function chromePath() {
  const found = [
    process.env.CHROME_BIN,
    "/usr/bin/google-chrome",
    "/usr/bin/chromium",
    "/usr/bin/chromium-browser",
    "/etc/profiles/per-user/default/bin/chromium",
  ].find((candidate) => candidate && existsSync(candidate));
  if (!found) throw new Error("No Chrome found; set CHROME_BIN");
  return found;
}

let server;
let browser;

async function startServer() {
  server = spawn("clojure", ["-M:dev", "-m", "pavlov-data-grid-demo.app", port], {
    cwd: repoRoot,
    stdio: ["ignore", "ignore", "inherit"],
  });
  for (let attempt = 0; attempt < 600; attempt += 1) {
    if (server.exitCode !== null) throw new Error("The server exited");
    try {
      if ((await fetch(baseUrl)).ok) return;
    } catch {
      // Not listening yet.
    }
    await sleep(100);
  }
  throw new Error("The server did not start");
}

async function stopServer() {
  if (!server || server.exitCode !== null || server.signalCode !== null) return;
  const exited = new Promise((resolve) => server.once("exit", resolve));
  server.kill("SIGTERM");
  await exited;
}

function recordSockets() {
  window.appSockets = [];
  window.WebSocket = class extends WebSocket {
    constructor(...args) {
      super(...args);
      window.appSockets.push(this);
    }
  };
}

async function withPage(run) {
  const context = await browser.createBrowserContext();
  try {
    const page = await context.newPage();
    const pageErrors = [];
    page.on("pageerror", (error) => pageErrors.push(error.message));
    await page.evaluateOnNewDocument(recordSockets);
    await page.goto(baseUrl, { waitUntil: "domcontentloaded" });
    await run(page);
    assert.deepEqual(pageErrors, []);
  } finally {
    await context.close();
  }
}

const rows = (id) => `[data-grid-id="${id}"] .data-grid__body .data-grid__row`;

before(async () => {
  await startServer();
  browser = await puppeteer.launch({
    executablePath: chromePath(),
    headless: true,
    args: ["--no-sandbox", "--disable-dev-shm-usage"],
  });
});

after(async () => {
  await browser?.close();
  await stopServer();
});

test("two grids load over one WebSocket", () =>
  withPage(async (page) => {
    for (const id of ["telemetry", "critical-nodes"]) {
      await page.waitForSelector(rows(id), { timeout: 10_000 });
      assert.equal((await page.$$(rows(id))).length, 50);
    }
    assert.equal(
      await page.$eval(rows("telemetry"), (row) => row.firstChild.textContent),
      "SYNTH-0000001",
    );
    assert.equal(await page.evaluate(() => window.appSockets.length), 1);
  }));

test("a grid loads again after a lost connection", () =>
  withPage(async (page) => {
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await page.evaluate(() => {
      document.querySelector(".data-grid__body").replaceChildren();
      window.appSockets[0].close();
    });
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    assert.equal(await page.evaluate(() => window.appSockets.length), 2);
  }));

test("the pager moves one grid, and leaves the other alone", () =>
  withPage(async (page) => {
    const pagerOf = (id) => `[data-grid-id="${id}"] .data-grid__`;
    const pager = pagerOf("telemetry");
    const shows = (number, node) =>
      page.waitForFunction(
        (input, row, number, node) =>
          document.querySelector(input).value === number &&
          document.querySelector(row)?.firstChild.textContent === node,
        { timeout: 10_000 },
        `${pager}page-number`,
        rows("telemetry"),
        number,
        node,
      );
    const text = (selector) => page.$eval(selector, (e) => e.textContent);

    await page.waitForFunction(
      (total) => document.querySelector(total).textContent === "1,000,000 rows",
      { timeout: 10_000 },
      `${pager}total`,
    );
    await page.waitForSelector(rows("critical-nodes"), { timeout: 10_000 });
    await shows("1", "SYNTH-0000001");
    assert.equal(await text(`${pager}page-count`), "of 20,000");
    const other = await text(rows("critical-nodes"));

    // A button without a page to go to does nothing.
    await page.click(`${pager}previous-page`);
    await page.click(`${pager}next-page`);
    await shows("2", "SYNTH-0000051");
    await page.click(`${pager}last-page`);
    await shows("20000", "SYNTH-0999951");

    await page.click(`${pager}page-number`, { count: 3 });
    await page.keyboard.type("4");
    await page.keyboard.press("Enter");
    await shows("4", "SYNTH-0000151");
    await page.select(`${pager}page-size`, "25");
    await shows("7", "SYNTH-0000151");
    await page.waitForFunction(
      (row) => document.querySelectorAll(row).length === 25,
      { timeout: 10_000 },
      rows("telemetry"),
    );

    // The focus stays on a button that has no further page.
    await page.focus(`${pager}first-page`);
    await page.keyboard.press("Enter");
    await shows("1", "SYNTH-0000001");
    assert.ok(
      await page.evaluate(() =>
        document.activeElement.matches(".data-grid__first-page"),
      ),
    );

    assert.equal(await text(rows("critical-nodes")), other);
    assert.equal(
      await page.$eval(`${pagerOf("critical-nodes")}page-number`, (e) => e.value),
      "1",
    );
  }));

test("a click while offline is not sent later", () =>
  withPage(async (page) => {
    const pager = '[data-grid-id="telemetry"] .data-grid__';
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await page.evaluate((next) => {
      window.sent = [];
      const send = WebSocket.prototype.send;
      WebSocket.prototype.send = function (text) {
        window.sent.push(text);
        return send.call(this, text);
      };
      window.appSockets[0].addEventListener("close", () =>
        setTimeout(() => {
          document.querySelector(next).click();
          window.clickedOffline = true;
        }),
      );
      document.querySelector(".data-grid__body").replaceChildren();
      window.appSockets[0].close();
    }, `${pager}next-page`);
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    assert.ok(await page.evaluate(() => window.clickedOffline));
    assert.deepEqual(await page.evaluate(() => window.sent), []);
    assert.equal(await page.$eval(`${pager}page-number`, (e) => e.value), "1");

    // The same click is sent now.
    await page.click(`${pager}next-page`);
    await page.waitForFunction(() => window.sent.length === 1);
  }));
