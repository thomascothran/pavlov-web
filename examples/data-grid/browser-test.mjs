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
