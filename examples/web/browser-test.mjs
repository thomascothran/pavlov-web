// Runs the example app in Chrome, once for each compiler. Build both bundles
// first, or use `npm run test:browser`.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { after, before, describe, test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import puppeteer from "puppeteer-core";

const repoRoot = fileURLToPath(new URL("../..", import.meta.url));
const port = process.env.PAVLOV_WEB_TEST_PORT ?? "5181";
const baseUrl = `http://localhost:${port}`;
const compilers = [
  { name: "ClojureScript", suffix: "" },
  { name: "Squint", suffix: "-squint" },
];

const cell = (row, col) => `[data-game-of-life-cell][data-row="${row}"][data-col="${col}"]`;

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
  server = spawn("clojure", ["-M:dev", "-m", "pavlov-web-example.app", port], {
    cwd: repoRoot,
    stdio: ["ignore", "ignore", "inherit"],
  });
  for (let attempt = 0; attempt < 600; attempt += 1) {
    if (server.exitCode !== null) throw new Error("The server exited");
    try {
      if ((await fetch(`${baseUrl}/sign-up`)).ok) return;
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

// Records the app's sockets, so that tests can wait for a connection and
// deliver messages that the example server would never send.
function recordSockets() {
  window.appSockets = [];
  window.tailwind = {};
  window.WebSocket = class extends WebSocket {
    constructor(...args) {
      super(...args);
      if (new URL(this.url).pathname.endsWith("/ws/")) window.appSockets.push(this);
      this.addEventListener("message", ({ data }) => {
        this.boardReceived ||= data.includes("data-game-of-life-cell");
      });
    }
  };
  window.addEventListener("pageshow", (event) => {
    // A page left before it finished loading gets a second, ordinary pageshow
    // after it is restored.
    window.restoredFromCache ||= event.persisted;
  });
}

// The pages send a heartbeat every 20 seconds, too slow to wait for.
function speedUpHeartbeats() {
  const setRealInterval = window.setInterval.bind(window);
  window.setInterval = (callback, ms) => setRealInterval(callback, ms === 20_000 ? 500 : ms);
}

async function withPage(pathname, run, ...scripts) {
  const context = await browser.createBrowserContext();
  try {
    const page = await context.newPage();
    const pageErrors = [];
    page.on("pageerror", (error) => pageErrors.push(error.message));
    for (const script of [recordSockets, ...scripts]) await page.evaluateOnNewDocument(script);
    await page.goto(baseUrl + pathname, { waitUntil: "domcontentloaded" });
    await run(page);
    assert.deepEqual(pageErrors, []);
  } finally {
    await context.close();
  }
}

const waitForConnection = (page) =>
  page.waitForFunction(() => window.appSockets.at(-1)?.readyState === WebSocket.OPEN);

// The server sends the whole board on each connection. Until it arrives, the
// page can show an older state than the one a click would change.
const waitForBoard = (page, connections = 1) =>
  page.waitForFunction(
    (count) => window.appSockets.length >= count && window.appSockets.at(-1).boardReceived,
    { timeout: 25_000 },
    connections,
  );

const waitForText = (page, selector, text) =>
  page
    .waitForFunction((s, t) => document.querySelector(s)?.textContent.trim() === t, { timeout: 5_000 }, selector, text)
    .catch(async () => assert.equal(await page.$eval(selector, (e) => e.textContent.trim()), text));

const waitForCell = (page, row, col, state) =>
  page.waitForSelector(`${cell(row, col)}[data-cell-state="${state}"]`, { timeout: 25_000 });

const click = (page, selector) => page.$eval(selector, (element) => element.click());

async function toggleCell(page, row, col) {
  const before = await page.$eval(cell(row, col), (e) => e.dataset.cellState);
  await click(page, cell(row, col));
  await waitForCell(page, row, col, before === "alive" ? "dead" : "alive");
}

const openGame = (suffix, run) =>
  withPage(`/game-of-life${suffix}`, async (page) => {
    await waitForBoard(page);
    await run(page);
  });

before(async () => {
  await startServer();
  browser = await puppeteer.launch({
    executablePath: chromePath(),
    headless: true,
    args: [
      "--no-sandbox",
      "--disable-dev-shm-usage",
      // The example pages load styles from CDNs, which these tests do not need.
      "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE localhost , EXCLUDE 127.0.0.1",
    ],
    ignoreDefaultArgs: ["--disable-back-forward-cache"],
  });
});

after(async () => {
  await browser?.close();
  await stopServer();
});

for (const { name, suffix } of compilers) {
  describe(name, () => {
    test("bthreads update the page without the server", () =>
      withPage(`/browser-only${suffix}`, async (page) => {
        await page.type("#simple-web-page-input", "hello");
        await waitForText(page, "[data-browser-only-status]", "hello");
        await click(page, "#sort-latency");
        await waitForText(page, "#telemetry-grid-body tr td", "SYNTH-NODE-099");
      }));

    test("the server answers a click with a DOM op", () =>
      withPage(`/browser-only${suffix}`, async (page) => {
        await waitForConnection(page);
        await click(page, "#browser-only-initialize-button");
        await waitForText(page, "#browser-only-initialize-button", "initialized");
      }));

    test("a page reconnects only when the server goes silent", () =>
      withPage(
        `/browser-only${suffix}`,
        async (page) => {
          await waitForConnection(page);
          await sleep(2_000);
          assert.equal(await page.evaluate(() => window.appSockets.length), 1);
          // The socket stays open, but nothing arrives any more.
          await page.evaluate(() => {
            window.appSockets[0].onmessage = null;
          });
          await page.waitForFunction(() => window.appSockets.length === 2, { timeout: 5_000 });
          await waitForConnection(page);
        },
        speedUpHeartbeats,
      ));

    test("a cell click reaches every visitor", () =>
      openGame(suffix, (page) =>
        openGame(suffix, async (otherPage) => {
          await toggleCell(page, 1, 2);
          const state = await page.$eval(cell(1, 2), (e) => e.dataset.cellState);
          await waitForCell(otherPage, 1, 2, state);
        })));

    test("two data grids load over one WebSocket", () =>
      withPage(`/data-grid${suffix}`, async (page) => {
        const rows = (id) => `[data-grid-id="${id}"] .data-grid__body .data-grid__row`;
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

    test("a form is saved with fetch", () =>
      withPage(`/sign-up${suffix}`, async (page) => {
        await page.type("#email", "a@b.c");
        for (const selector of ["#topic-news", "#topic-events", "#plan-free"]) await page.click(selector);
        await page.click("#sign-up-button");
        await waitForText(
          page,
          "#sign-up-status",
          "a@b.c joined the free plan. Topics: news, events. Newsletter: no.",
        );
      }));

    test("a form the server rejects is not shown as saved", () =>
      withPage(`/sign-up${suffix}`, async (page) => {
        await page.setRequestInterception(true);
        page.on("request", (request) =>
          request.url().endsWith("/sign-up/submissions")
            ? request.respond({ status: 500, contentType: "application/json", body: '{"message":"Oops"}' })
            : request.continue(),
        );
        await page.click("#sign-up-button");
        await waitForText(page, "#sign-up-status", "Could not sign up.");
      }));

    test("a failed DOM op does not stop later ones", () =>
      openGame(suffix, async (page) => {
        const deliver = (message) =>
          page.evaluate((data) => window.appSockets.at(-1).onmessage({ data }), message);
        await deliver(
          '{:type :pavlov.web.dom/op :selector "body" :kind :call :member "noSuchMethod" :args []}',
        );
        await deliver(
          '{:type :pavlov.web.dom/op :selector "h1" :kind :set :member "textContent" :value "still working"}',
        );
        await waitForText(page, "h1", "still working");
      }));

    test("a page restored with the Back button reconnects", () =>
      openGame(suffix, async (page) => {
        const reasons = [];
        const devtools = await page.createCDPSession();
        await devtools.send("Page.enable");
        devtools.on("Page.backForwardCacheNotUsed", ({ notRestoredExplanations }) =>
          reasons.push(...notRestoredExplanations.map(({ reason }) => reason)),
        );
        await page.goto(`${baseUrl}/sign-up`);
        await page.goBack({ waitUntil: "domcontentloaded" });
        await page
          .waitForFunction(() => window.restoredFromCache, { timeout: 5_000 })
          .catch(() => assert.fail(`Chrome did not restore the page from its cache: ${reasons}`));
        await waitForBoard(page, 2);
        await toggleCell(page, 3, 4);
      }));
  });
}

test("clicks made while the server is down arrive after it restarts", () =>
  openGame("", (cljsPage) =>
    openGame("-squint", async (squintPage) => {
      await stopServer();
      for (const page of [cljsPage, squintPage]) {
        await page.waitForFunction(() => window.appSockets.at(-1).readyState !== WebSocket.OPEN);
      }
      for (const col of [0, 1, 2]) {
        await click(cljsPage, cell(5, col));
        await click(squintPage, cell(6, col));
      }
      // Long enough for the first two reconnect attempts to fail.
      await sleep(1_500);
      await startServer();
      for (const page of [cljsPage, squintPage]) {
        for (const row of [5, 6]) for (const col of [0, 1, 2]) await waitForCell(page, row, col, "alive");
      }
    })));

test("a client cannot act outside the events the server allows", () =>
  openGame("", async (page) => {
    await page.evaluate(
      () =>
        new Promise((resolve, reject) => {
          const socket = new WebSocket(`ws://${location.host}/game-of-life/ws/`);
          socket.onerror = reject;
          socket.onopen = () => {
            socket.send(
              '{:type :game-of-life/broadcast :event {:type :pavlov.web.dom/op :selector "h1" :kind :set :member "textContent" :value "hostile"}}',
            );
            socket.send("{:type :x :terminal true}");
            resolve();
          };
        }),
    );
    await toggleCell(page, 7, 8);
    assert.notEqual(await page.$eval("h1", (e) => e.textContent), "hostile");
  }));

test("other websites cannot open a WebSocket", async () => {
  const page = await browser.newPage();
  try {
    // To the browser, 127.0.0.1 and localhost are different websites.
    await page.goto(`http://127.0.0.1:${port}/sign-up`);
    for (const route of ["game-of-life", "browser-only"]) {
      const result = await page.evaluate(
        (url) =>
          new Promise((resolve) => {
            const socket = new WebSocket(url);
            socket.onopen = () => resolve("connected");
            socket.onerror = () => resolve("refused");
          }),
        `ws://localhost:${port}/${route}/ws/`,
      );
      assert.equal(result, "refused", route);
    }
  } finally {
    await page.close();
  }
});
