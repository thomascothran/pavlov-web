// Runs the demo in Chrome. Build the bundle first, or use `npm run test:browser`.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { mkdtemp, readFile, readdir, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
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

async function withPage(run, address = "") {
  const context = await browser.createBrowserContext();
  try {
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    const pageErrors = [];
    page.on("pageerror", (error) => pageErrors.push(error.message));
    await page.evaluateOnNewDocument(recordSockets);
    await page.goto(baseUrl + "/" + address, { waitUntil: "domcontentloaded" });
    await run(page);
    assert.deepEqual(pageErrors, []);
  } finally {
    await context.close();
  }
}

const rows = (id) => `[data-grid-id="${id}"] .data-grid__body .data-grid__row`;

// Reads a grid's rows as text, without the cell that has the checkbox.
function rowReader(page, id) {
  const read = () =>
    page.$$eval(rows(id), (rows) =>
      rows.map((row) =>
        Array.from(row.querySelectorAll(":scope > :not(.data-grid__lead)"), (cell) => cell.textContent),
      ),
    );
  const until = async (matches) => {
    for (let attempt = 0; attempt < 200; attempt += 1) {
      if (matches(await read())) return;
      await sleep(50);
    }
    assert.fail(`The rows are ${JSON.stringify((await read()).slice(0, 3))}`);
  };
  return { read, until };
}

before(async () => {
  await startServer();
  browser = await puppeteer.launch({
    executablePath: chromePath(),
    headless: true,
    args: [
      "--no-sandbox",
      "--disable-dev-shm-usage",
      // A mouse, also on a computer that has none.
      "--blink-settings=primaryHoverType=2,availableHoverTypes=2,primaryPointerType=4,availablePointerTypes=4",
    ],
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
      await page.$eval(rows("telemetry"), (row) => row.children[1].textContent),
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

test("sorting and filtering change the rows and the address", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const column = (name, className) =>
      `${grid}.data-grid__${className}[data-column="${name}"]`;
    const nodes = rowReader(page, "telemetry");
    await nodes.until((rows) => rows[0]?.[0] === "SYNTH-0000001");

    await page.click(`${column("latency", "heading")} button`);
    await nodes.until((rows) => rows[0][3] === "2.0");
    await page.click(`${column("latency", "heading")} button`);
    await nodes.until((rows) => rows[0][3] === "127.0");
    await page.keyboard.down("Shift");
    await page.click(`${column("node", "heading")} button`);
    await page.keyboard.up("Shift");
    await page.waitForFunction(
      (heading) => document.querySelector(heading).textContent === "2",
      {},
      `${column("node", "heading")} .data-grid__sort-place`,
    );
    assert.deepEqual(
      await page.$$eval(`${grid}.data-grid__heading`, (headings) =>
        headings.map((heading) => heading.ariaSort),
      ),
      ["ascending", "none", "none", "descending", "none", "none", "none"],
    );

    // A list stays open, for several choices.
    await page.click(`${grid}.data-grid__filter-chosen`);
    await page.click(`${grid}input[value="eu-north"]`);
    await page.click(`${grid}input[value="ap-east"]`);
    await nodes.until(
      (rows) => new Set(rows.map((row) => row[1])).size === 2,
    );
    await page.keyboard.press("Escape");

    // The answer to the first letters must not replace those typed since.
    const node = `${column("node", "filter")} .data-grid__filter-from`;
    await page.focus(node);
    await page.keyboard.type("00", { delay: 300 });
    await page.keyboard.type("0012", { delay: 30 });
    await nodes.until(
      (rows) => rows.length > 0 && rows.every((row) => row[0].includes("000012")),
    );
    assert.equal(await page.$eval(node, (input) => input.value), "000012");
    assert.ok(await page.$eval(node, (input) => input === document.activeElement));

    // A mistake is shown, and the rows stay.
    const before = await nodes.read();
    await page.type(`${column("packets", "filter")} .data-grid__filter-from`, "x");
    await page.waitForFunction(
      (filter) => document.querySelector(filter).textContent.includes("whole number"),
      {},
      column("packets", "filter"),
    );
    assert.deepEqual(await nodes.read(), before);

    assert.equal(
      await page.evaluate(() => location.hash),
      "#telemetry.filter.node.contains=000012" +
        "&telemetry.filter.region.in=eu-north&telemetry.filter.region.in=ap-east" +
        "&telemetry.sort=latency.desc&telemetry.sort=node.asc",
    );

    await page.click(`${grid}.data-grid__footer .data-grid__clear-filters`);
    await nodes.until((rows) => rows.length === 50);
    assert.equal(await page.$eval(node, (input) => input.value), "");
    assert.equal(
      await page.$$eval(`${grid}.data-grid__filter-option:checked`, (inputs) => inputs.length),
      0,
    );
  }));

test("a column can have several conditions", () =>
  withPage(async (page) => {
    const column = '[data-grid-id="telemetry"] .data-grid__filter[data-column="latency"] ';
    const condition = (n, className) =>
      `${column}[data-condition="${n}"] .data-grid__${className}`;
    const visible = (selector) =>
      page.$eval(selector, (e) => e.getBoundingClientRect().height > 0);
    const focused = (selector) =>
      page.waitForFunction((s) => document.activeElement.matches(s), {}, selector);
    const nodes = rowReader(page, "telemetry");
    const latencies = (test) =>
      nodes.until((rows) => rows.length > 0 && rows.every((row) => test(row[3])));
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    assert.equal(await visible(condition(2, "filter-operator")), false);
    assert.equal(await visible(`${column}.data-grid__filter-match`), false);

    await page.select(condition(1, "filter-operator"), "lt");
    await page.type(condition(1, "filter-from"), "3");
    await latencies((text) => text !== "" && Number(text) < 3);

    // Opening one leaves alone what was just typed, and goes to the new one.
    await page.type(condition(1, "filter-from"), ".5");
    await page.click(`${column}.data-grid__add-filter`);
    await focused(condition(2, "filter-operator"));
    assert.equal(await page.$eval(condition(1, "filter-from"), (e) => e.value), "3.5");
    await page.select(condition(2, "filter-operator"), "gt");
    await page.type(condition(2, "filter-from"), "126");
    await page.waitForSelector('[data-grid-id="telemetry"] [data-state="empty"]');
    await page.click(`${column}input[value="any"]`);
    await latencies((text) => text !== "" && (Number(text) < 3.5 || Number(text) > 126));

    // "Is empty" needs no text.
    await page.select(condition(1, "filter-operator"), "empty");
    await latencies((text) => text === "" || Number(text) > 126);
    assert.equal(await visible(condition(1, "filter-from")), false);
    assert.equal(
      await page.evaluate(() => location.hash),
      "#telemetry.filter.latency.2.gt=126&telemetry.filter.latency.empty=" +
        "&telemetry.filter.latency.match=any",
    );
    const before = await nodes.read();
    await page.reload({ waitUntil: "domcontentloaded" });
    await latencies((text) => text === "" || Number(text) > 126);
    assert.deepEqual(await nodes.read(), before);
    assert.equal(await page.$eval(condition(2, "filter-from"), (e) => e.value), "126");
    assert.ok(await page.$eval(`${column}input[value="any"]`, (e) => e.checked));

    await page.click(condition(2, "remove-filter"));
    await latencies((text) => text === "");
    await focused(`${column}.data-grid__add-filter`);
    assert.equal(await visible(condition(2, "filter-operator")), false);

    // One that opens again is empty.
    await page.keyboard.press("Enter");
    await focused(condition(2, "filter-operator"));
    assert.equal(await page.$eval(condition(2, "filter-from"), (e) => e.value), "");
  }));

test("groups open inside each other, and a link keeps the grouping", async () => {
  const grid = '[data-grid-id="telemetry"] ';
  const toggles = `${grid}.data-grid__body > .data-grid__group-row .data-grid__group-toggle`;
  const openGroup = `${grid}.data-grid__body > .data-grid__group-rows:not([hidden])`;
  const text = (page, selector) => page.$eval(selector, (e) => e.textContent);
  const waitForText = (page, selector, expected) =>
    page.waitForFunction(
      (selector, expected) =>
        document.querySelector(selector)?.textContent.includes(expected),
      { timeout: 10_000 },
      selector,
      expected,
    );
  let hash;
  await withPage(async (page) => {
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    const groupBy = async (column) => {
      await page.click(`${grid}.data-grid__add-group`);
      await page.click(`${grid}.data-grid__group-choice[data-column="${column}"]`);
      await page.waitForSelector(
        `${grid}.data-grid__group-choice[data-column="${column}"][hidden]`,
      );
    };
    await groupBy("region");
    await waitForText(page, `${grid}.data-grid__total`, "6 groups");
    // The menu has closed, and the keyboard goes on where it was.
    assert.equal(await page.$(`${grid}.data-grid__group-menu:popover-open`), null);
    assert.ok(await page.$(`${grid}.data-grid__add-group:focus`));
    await groupBy("status");
    // The page before had the same regions. This one is of the third query.
    await waitForText(page, `${toggles}[data-group^="3."]`, "ap-east");
    // There is no room for more, so that button is gone.
    await page.waitForSelector(`${grid}.data-grid__group-chip[data-place="1"]:focus`);

    await page.waitForFunction(() => location.hash.includes("group=status"));
    hash = await page.evaluate(() => location.hash);
    assert.equal(hash, "#telemetry.group=region&telemetry.group=status");

    // A group, with a group in it, with rows. The keyboard opens them too.
    await page.focus(toggles);
    await page.keyboard.press("Enter");
    const inner = `${openGroup} .data-grid__group-toggle`;
    await waitForText(page, inner, "critical");
    assert.ok(await page.$(`${toggles}[aria-expanded="true"]:focus`));
    await page.click(inner);
    const innerRows = `${openGroup} .data-grid__group-rows:not([hidden])`;
    await page.waitForSelector(`${innerRows} .data-grid__row`);
    const cells = await page.$$eval(`${innerRows} .data-grid__row`, (rows) =>
      rows.map((row) => [row.children[2].textContent, row.children[3].textContent]),
    );
    assert.equal(cells.length, 50);
    assert.ok(cells.every(([region, status]) => region === "ap-east" && status === "critical"));
    assert.match(
      await text(page, `${innerRows} .data-grid__group-status`),
      /^1–50 of [0-9,]+ rows$/,
    );

    // The next page takes the place of this one, and the keyboard stays on the button.
    const firstNode = `${innerRows} .data-grid__cell:not(.data-grid__lead)`;
    const before = await text(page, firstNode);
    await page.focus(`${innerRows} .data-grid__group-next`);
    await page.keyboard.press("Enter");
    await waitForText(page, `${innerRows} .data-grid__group-status`, "51–100 of ");
    await page.waitForFunction(
      (selector, before) => document.querySelector(selector).textContent !== before,
      {},
      firstNode,
      before,
    );
    assert.equal((await page.$$(`${innerRows} .data-grid__row`)).length, 50);
    assert.ok(await page.$(`${innerRows} .data-grid__group-next:focus`));

    // Both groups are still open when the rows have another order.
    const second = await text(page, firstNode);
    await page.click(`${grid}.data-grid__heading[data-column="latency"] button`);
    await page.waitForFunction(
      (selector, second) => {
        const cell = document.querySelector(selector);
        return cell && cell.textContent !== second;
      },
      { timeout: 10_000 },
      firstNode,
      second,
    );
    const latencies = await page.$$eval(`${innerRows} .data-grid__row`, (rows) =>
      rows.map((row) => parseFloat(row.children[4].textContent)),
    );
    assert.equal(latencies.length, 50);
    assert.deepEqual(latencies, latencies.toSorted((a, b) => a - b));
    assert.equal(
      (await page.$$(`${grid}.data-grid__group-toggle[aria-expanded="true"]`)).length,
      2,
    );

    await page.click(`${toggles}[aria-expanded="true"]`);
    await page.waitForFunction(
      (selector) => !document.querySelector(selector),
      {},
      openGroup,
    );
    await page.click(`${grid}.data-grid__group-chip[data-place="0"]`);
    await waitForText(page, `${grid}.data-grid__total`, "3 groups");
    assert.equal(await text(page, `${grid}.data-grid__group-chip`), "Status");
  });
  await withPage(async (page) => {
    await waitForText(page, `${grid}.data-grid__total`, "6 groups");
    assert.deepEqual(
      await page.$$eval(`${grid}.data-grid__group-chip`, (chips) =>
        chips.map((chip) => chip.textContent),
      ),
      ["Region", "Status"],
    );
  }, hash);
});

test("a group in focus is the whole grid, and a link leads there", async () => {
  const grid = '[data-grid-id="telemetry"] ';
  const total = (page, expected) =>
    page.waitForFunction(
      (selector, expected) =>
        new RegExp(expected).test(document.querySelector(selector)?.textContent),
      { timeout: 10_000 },
      `${grid}.data-grid__total`,
      expected,
    );
  const crumbs = (page) =>
    page.$$eval(`${grid}.data-grid__crumb:not([hidden])`, (crumbs) =>
      crumbs.map((crumb) => crumb.textContent),
    );
  const visible = (page, selector) => page.$eval(selector, (e) => e.checkVisibility());
  let hash;
  await withPage(async (page) => {
    await total(page, "^6 groups$");
    assert.equal(await visible(page, `${grid}.data-grid__crumbs`), false);
    // The button shows when the pointer is on its row, or the keyboard on it.
    const button = `${grid}.data-grid__group-focus`;
    const shown = (opacity) =>
      page.waitForFunction(
        (button, opacity) =>
          getComputedStyle(document.querySelector(button)).opacity === opacity,
        {},
        button,
        opacity,
      );
    await shown("0");
    await page.hover(`${grid}.data-grid__group-row`);
    await shown("1");
    await page.click(button);
    await total(page, "^3 groups$");
    assert.deepEqual(await crumbs(page), ["All groups", "Region ap-east"]);
    assert.ok(await page.$(`${grid}.data-grid__crumb[aria-current="true"]:focus`));

    await page.focus(button);
    await page.keyboard.press("Enter");
    await total(page, "^[0-9,]+ rows$");
    assert.deepEqual(await crumbs(page), ["All groups", "Region ap-east", "Status critical"]);
    // Nothing is left to group by.
    assert.equal(await visible(page, `${grid}.data-grid__group-bar`), false);
    await page.waitForFunction(() => location.hash.includes("focus.status=critical"));
    hash = await page.evaluate(() => location.hash);
  }, "#telemetry.group=region&telemetry.group=status");
  await withPage(async (page) => {
    await total(page, "^[0-9,]+ rows$");
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    const cells = await page.$$eval(rows("telemetry"), (rows) =>
      rows.map((row) => `${row.children[2].textContent} ${row.children[3].textContent}`),
    );
    assert.deepEqual([...new Set(cells)], ["ap-east critical"]);
    await page.click(`${grid}.data-grid__crumb[data-place="1"]`);
    await total(page, "^3 groups$");
    await page.click(`${grid}.data-grid__crumb[data-place="0"]`);
    await total(page, "^6 groups$");
    assert.ok(await page.$(`${grid}.data-grid__group-chip[data-place="0"]:focus`));
    await page.waitForFunction(() => !location.hash.includes("focus"));
  }, hash);
});

test("a heading is dragged to the group bar, and chips change places", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const bar = `${grid}.data-grid__group-bar`;
    const heading = (name, id = "telemetry") =>
      `[data-grid-id="${id}"] .data-grid__heading[data-column="${name}"]`;
    const chip = (place) => `${grid}.data-grid__group-chip[data-place="${place}"]`;
    const center = async (selector) => {
      const box = await (await page.$(selector)).boundingBox();
      return [box.x + box.width / 2, box.y + box.height / 2, box];
    };
    // Leaves the button down.
    const drag = async (from, x, y) => {
      const [startX, startY] = await center(from);
      await page.mouse.move(startX, startY);
      await page.mouse.down();
      await page.mouse.move(x, y, { steps: 5 });
    };
    const chips = () =>
      page.$$eval(`${grid}.data-grid__group-chip:not([hidden])`, (chips) =>
        chips.map((chip) => chip.textContent),
      );
    const untilChips = async (expected) => {
      for (let attempt = 0; attempt < 200; attempt += 1) {
        if (JSON.stringify(await chips()) === JSON.stringify(expected)) return;
        await sleep(50);
      }
      assert.deepEqual(await chips(), expected);
    };
    const untilDrop = (expected) =>
      page.waitForFunction(
        (bar, expected) => document.querySelector(bar).dataset.drop === expected,
        {},
        bar,
        expected ?? undefined,
      );
    const sorted = () => page.$$eval(`${grid}[aria-sort]`, (all) =>
      all.filter((e) => e.getAttribute("aria-sort") !== "none").map((e) => e.dataset.column));

    await page.waitForSelector(rows("telemetry"));
    const orderAtFirst = await sorted();
    const [barX, barY, barBox] = await center(bar);

    await drag(heading("region"), barX, barY + 200);
    await untilDrop("ready");
    assert.ok(await page.$(`${grid}.data-grid__ghost:not([hidden])`));
    await page.mouse.move(barX, barY);
    await untilDrop("over");
    await page.mouse.up();
    await untilChips(["Region"]);
    await untilDrop(undefined);
    assert.equal(await page.$(`${grid}.data-grid__ghost:not([hidden])`), null);

    // To the left of a chip.
    await drag(heading("status"), barBox.x + 5, barY);
    await page.mouse.up();
    await untilChips(["Status", "Region"]);
    await page.waitForSelector(`${grid}.data-grid__group-row`);

    // A chip dropped on itself has not been clicked, which would remove it.
    const [, , last] = await center(chip(1));
    await drag(chip(0), last.x + last.width - 2, barY);
    await page.mouse.up();
    await untilChips(["Region", "Status"]);
    const [itself] = await center(chip(0));
    await drag(chip(0), itself + 8, barY);
    await page.mouse.up();
    await sleep(300);
    assert.deepEqual(await chips(), ["Region", "Status"]);

    // Escape ends a drag, and the release on the heading does not sort.
    const [sortX, sortY] = await center(heading("latency"));
    await drag(heading("latency"), sortX + 20, sortY);
    await page.mouse.up();
    await drag(heading("region"), barX, barY);
    await page.keyboard.press("Escape");
    await untilDrop(undefined);
    const [regionX, regionY] = await center(heading("region"));
    await page.mouse.move(regionX, regionY);
    await page.mouse.up();
    await sleep(300);
    assert.deepEqual(await chips(), ["Region", "Status"]);
    assert.deepEqual((await sorted()).filter((id) => id !== "latency"), orderAtFirst);

    // A click still does what it did.
    await page.click(chip(0));
    await untilChips(["Status"]);
    await page.click(`${heading("region")} button`);
    await page.waitForSelector(`${heading("region")}[aria-sort="ascending"]`);
  }));

test("columns move, hide and change width without new rows", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const heading = (name) => `${grid}.data-grid__heading[data-column="${name}"]`;
    const menu = (name) => `${heading(name)} .data-grid__heading-menu-button`;
    // The visible columns from left to right, with the left edges and the widths of their
    // headings, their filters and the cells of the first row.
    const layout = () =>
      page.evaluate((grid) => {
        const cells = (row) =>
          Array.from(document.querySelector(grid + row).children)
            .slice(1) // the checkboxes
            .map((cell, index) => [index, cell.getBoundingClientRect()])
            .filter(([, box]) => box.width > 0)
            .sort(([, a], [, b]) => a.left - b.left)
            .map(([index, box]) => [index, Math.round(box.left), Math.round(box.width)]);
        const headings = cells(".data-grid__header .data-grid__row");
        const names = Array.from(
          document.querySelector(grid + ".data-grid__header .data-grid__row").children,
          (heading) => heading.dataset.column,
        ).slice(1);
        return {
          names: headings.map(([index]) => names[index]),
          widths: headings.map(([, , width]) => width),
          aligned: [".data-grid__header-row", ".data-grid__body .data-grid__row"].every(
            (row) => JSON.stringify(cells(row)) === JSON.stringify(headings),
          ),
        };
      }, grid);
    const untilNames = async (...expected) => {
      let now;
      for (let attempt = 0; attempt < 100; attempt += 1) {
        now = await layout();
        if (now.names.join() === expected.join()) break;
        await sleep(20);
      }
      assert.deepEqual(now.names, expected);
      assert.ok(now.aligned);
      return now;
    };
    const untilWidth = async (name, matches) => {
      for (let attempt = 0; attempt < 100; attempt += 1) {
        const { names, widths, aligned } = await layout();
        if (matches(widths[names.indexOf(name)])) {
          assert.ok(aligned);
          return widths;
        }
        await sleep(20);
      }
      assert.fail(`The widths are ${JSON.stringify(await layout())}`);
    };
    const drag = async (from, x, y) => {
      const box = await (await page.$(from)).boundingBox();
      await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
      await page.mouse.down();
      await page.mouse.move(x(box), y(box), { steps: 5 });
    };

    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    // It is still there at the end if nothing has loaded the rows again.
    await page.$eval(rows("telemetry"), (row) => (row.dataset.first = "true"));
    const start = await untilNames(
      ...["node", "region", "status", "latency", "packets", "seen-at"],
    );

    // The menu stays open, and does several things with the keyboard.
    await page.focus(menu("status"));
    await page.keyboard.press("Enter");
    await page.waitForSelector(`${heading("status")} :popover-open`);
    await page.focus(`${heading("status")} .data-grid__move-left`);
    await page.keyboard.press("Enter");
    await untilNames("node", "status", "region", "latency", "packets", "seen-at");
    await page.keyboard.press("Enter");
    await untilNames("status", "node", "region", "latency", "packets", "seen-at");
    await page.waitForSelector(
      `${heading("status")} .data-grid__move-left[aria-disabled="true"]:focus`,
    );
    await page.focus(`${heading("status")} [pavlov-resize-by="24"]`);
    await page.keyboard.press("Enter");
    await untilWidth("status", (width) => width === start.widths[0] + 24);
    await page.click(`${heading("status")} [pavlov-resize-reset]`);
    await untilWidth("status", (width) => width === start.widths[0]);

    // The heading goes, and the keyboard goes to where it can be shown again.
    await page.focus(`${heading("status")} .data-grid__hide-column`);
    await page.keyboard.press("Enter");
    await untilNames("node", "region", "latency", "packets", "seen-at");
    await page.waitForSelector(`${grid}.data-grid__choose-columns:focus`);
    await page.waitForFunction(
      () => location.hash === "#telemetry.columns=node.region.latency.packets.seen-at",
    );
    await page.click(`${grid}.data-grid__choose-columns`);
    await page.click(`${grid}.data-grid__column-option[data-column="status"]`);
    await untilNames("status", "node", "region", "latency", "packets", "seen-at");
    await page.click(`${grid}.data-grid__column-option[data-column="id"]`);
    await untilNames("status", "node", "region", "latency", "packets", "seen-at", "id");
    await page.click(`${grid}.data-grid__column-option[data-column="id"]`);
    await page.keyboard.press("Escape");

    // A heading is dropped before another, over their filters, and does not sort.
    await page.evaluate(() => scrollTo(0, 0));
    const notLoadedAgain = async () =>
      assert.ok(await page.$(`${rows("telemetry")}[data-first="true"]`));
    await notLoadedAgain();
    await page.type(`${grid}[data-column="node"] .data-grid__filter-from`, "S");
    await page.waitForFunction(
      (row) => document.querySelector(row).dataset.first !== "true",
      {},
      rows("telemetry"),
    );
    await page.$eval(rows("telemetry"), (row) => (row.dataset.first = "true"));
    const region = await (await page.$(heading("region"))).boundingBox();
    await drag(heading("packets"), () => region.x + 9, () => region.y + region.height + 9);
    await page.waitForSelector(`${grid}.data-grid__header[data-drop="over"]`);
    await page.mouse.up();
    await untilNames("status", "node", "packets", "region", "latency", "seen-at");
    assert.ok(await page.$(`${heading("packets")}[aria-sort="none"]`));

    // An edge stays under the pointer.
    const edge = `${heading("packets")} .data-grid__resize`;
    const { names, widths } = await layout();
    const packets = names.indexOf("packets");
    const before = await (await page.$(edge)).boundingBox();
    await drag(edge, (box) => box.x + box.width / 2 - 40, (box) => box.y + 60);
    const during = await untilWidth("packets", (width) => width === widths[packets] - 40);
    assert.deepEqual(during.slice(0, packets), widths.slice(0, packets));
    assert.equal(
      Math.round((await (await page.$(edge)).boundingBox()).x),
      Math.round(before.x) - 40,
    );
    await page.keyboard.press("Escape");
    await untilWidth("packets", (width) => width === widths[packets]);
    await page.mouse.up();
    await drag(edge, (box) => box.x + box.width / 2 + 30, (box) => box.y);
    await page.mouse.up();
    await untilWidth("packets", (width) => width === widths[packets] + 30);

    // Widths last through a lost connection, and the order and the filter do too.
    await page.waitForFunction(() => location.hash.includes("filter.node.contains=S"));
    await notLoadedAgain();
    await page.evaluate(() => {
      document.querySelector(".data-grid__body").replaceChildren();
      window.appSockets[0].close();
    });
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await untilNames("status", "node", "packets", "region", "latency", "seen-at");
    await untilWidth("packets", (width) => width === widths[packets] + 30);
    await (await page.$(edge)).click({ count: 2 });
    await untilWidth("packets", (width) => width !== widths[packets] + 30);
  }));

test("the keyboard goes from cell to cell, and stays in the grid when rows change", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    // Where the focus is: the row and column of its cell, and the kind of element. The
    // checkboxes are column 0.
    const place = () =>
      page.evaluate(() => {
        const element = document.activeElement;
        const cell = element.closest('[role="gridcell"], [role="columnheader"]');
        const row = cell?.closest('[role="row"]').getAttribute("aria-rowindex");
        return `${row} ${cell ? cell.ariaColIndex - 1 : null} ${element.localName}`;
      });
    const until = async (expected) => {
      let now;
      for (let attempt = 0; attempt < 200; attempt += 1) {
        now = await place();
        if (now === expected) return;
        await sleep(25);
      }
      assert.equal(now, expected);
    };
    const press = async (key, expected) => {
      await page.keyboard.press(key);
      await until(expected);
    };
    const nodes = rowReader(page, "telemetry");
    await nodes.until((rows) => rows[0]?.[0] === "SYNTH-0000001");
    await page.waitForSelector(`${grid}[aria-rowcount="1000002"]`);

    // The Tab key stops at one cell and its controls, and then goes on to the footer.
    await page.focus(`${grid}.data-grid__add-group`);
    await press("Tab", "1 0 input");
    await press("ArrowRight", "1 1 button");
    await press("Tab", "1 1 button");
    await page.keyboard.press("Tab");
    assert.ok(await page.$(`${grid}.data-grid__footer :focus`));
    await page.keyboard.down("Shift");
    await press("Tab", "1 1 button");
    await press("Tab", "1 1 button");
    await page.keyboard.up("Shift");

    // The heading sorts, and the keyboard stays there.
    await press("ArrowRight", "1 2 button");
    await press("ArrowRight", "1 3 button");
    await press("ArrowRight", "1 4 button");
    await page.keyboard.press("Enter");
    await nodes.until((rows) => rows[0][3] === "2.0");
    assert.equal(await place(), "1 4 button");

    // The filters are a form. Enter leads into it, and Escape back to the cells.
    await press("ArrowDown", "2 4 div");
    await press("Enter", "2 4 input");
    await page.keyboard.type("126");
    await nodes.until((rows) => rows.length > 0 && rows.every((row) => Number(row[3]) > 126));
    await press("ArrowLeft", "2 4 input");
    await press("Tab", "2 4 button");
    await press("Tab", "2 5 select");
    await press("Escape", "2 5 div");
    await press("ArrowDown", "3 5 div");
    await press("End", "3 6 div");
    await press("Home", "3 0 input");
    await press("ArrowRight", "3 1 div");
    await press("ArrowRight", "3 2 button");

    // Another page has other rows. The numbers of the rows go on.
    await press("ArrowDown", "4 2 button");
    await press("PageDown", "53 2 button");
    await press("ArrowDown", "54 2 button");
    await press("PageUp", "3 2 button");
    await press("End", "3 6 div");
    // The active cell is in view, and not behind the headings.
    await page.keyboard.down("Control");
    await press("End", "52 6 div");
    await page.keyboard.up("Control");
    for (let row = 51; row > 30; row -= 1) await press("ArrowUp", `${row} 6 div`);
    assert.ok(
      await page.evaluate((grid) => {
        const cell = document.activeElement.getBoundingClientRect();
        const header = document.querySelector(`${grid}.data-grid__header`);
        const table = document.querySelector(`${grid}.data-grid__table`);
        return (
          table.scrollTop > 0 &&
          cell.top >= header.getBoundingClientRect().bottom - 1 &&
          cell.bottom <= table.getBoundingClientRect().bottom + 1
        );
      }, grid),
    );

    // The same rows again keep the place.
    await page.evaluate(() => window.appSockets[0].close());
    await page.waitForFunction(() => document.activeElement === document.body);
    await until("31 6 div");
    // The focus does not come back to someone who has left.
    await page.focus(`${grid}.data-grid__next-page`);
    // It is off until the new connection knows that there are more rows.
    await page.waitForSelector(`${grid}.data-grid__next-page:not([aria-disabled="true"])`);
    await page.click(`${grid}.data-grid__next-page`);
    await page.waitForSelector(`${grid}.data-grid__body [aria-rowindex="53"]`);
    assert.ok(await page.$(`${grid}.data-grid__next-page:focus`));
    // But the grid still has its one stop, in the new rows.
    await page.waitForSelector(`${grid}[aria-rowindex="81"] > [aria-colindex="7"][tabindex="0"]`);
    assert.equal(
      await page.$$eval(`${grid}.data-grid__table [tabindex="0"]`, (stops) => stops.length),
      1,
    );

    // Nor to someone who has clicked beside the grid.
    await page.click(`${grid}[aria-rowindex="54"] > [aria-colindex="5"]`);
    await until("54 4 div");
    await page.click("h1");
    await page.evaluate(() => (location.hash = "#telemetry.page=3"));
    await page.waitForSelector(`${grid}.data-grid__body [aria-rowindex="104"]`);
    await sleep(100);
    assert.equal(await place(), "undefined null body");

    // Without rows, the headings have it.
    await page.focus(`${grid}[aria-rowindex="104"] > [aria-colindex="5"]`);
    await page.evaluate(() => (location.hash = "#telemetry.filter.node.contains=nothing"));
    await until("1 4 button");
  }));

test("the keyboard opens groups, and goes through what is in them", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const focused = (selector) =>
      page.waitForFunction(
        (selector) => document.activeElement.matches(selector),
        { timeout: 10_000 },
        grid + selector,
      );
    const press = async (key, selector) => {
      await page.keyboard.press(key);
      await focused(selector);
    };
    const label = ".data-grid__body > .data-grid__group-row:first-child .data-grid__group-toggle";
    const row = (n) => `.data-grid__group-body > .data-grid__row:nth-child(${n}) `;
    await page.waitForSelector(grid + label);
    await page.focus(grid + label);
    // It goes on to the aggregates, and to the button beside the label with Tab.
    await press("ArrowRight", '.data-grid__group-row > .data-grid__cell[data-column="latency"]');
    await press("Home", label);
    await press("Tab", ".data-grid__group-focus");
    await press("Escape", label);
    await press("ArrowRight", '.data-grid__group-row > .data-grid__cell[data-column="latency"]');
    await press("ArrowRight", '.data-grid__group-row > .data-grid__cell[data-column="packets"]');

    // Enter opens the group from any cell of its row.
    await page.keyboard.press("Enter");
    await page.waitForSelector(grid + row(1));
    await press("ArrowDown", `${row(1)}> [aria-colindex="6"]`);
    await press("ArrowDown", `${row(2)}> [aria-colindex="6"]`);
    // The group has no cell in the column of the status. The way back leads there.
    await press("ArrowUp", `${row(1)}> [aria-colindex="6"]`);
    for (const column of [5, 4]) {
      await press("ArrowLeft", `${row(1)}> [aria-colindex="${column}"]`);
    }
    await press("ArrowUp", label);
    await press("ArrowDown", `${row(1)}> [aria-colindex="4"]`);
    for (const column of [5, 6]) {
      await press("ArrowRight", `${row(1)}> [aria-colindex="${column}"]`);
    }
    await press("ArrowDown", `${row(2)}> [aria-colindex="6"]`);
    const cell = `${grid}${row(1)}> :nth-child(2)`;
    const before = await page.$eval(cell, (e) => e.textContent);

    // The keys for pages are those of the group.
    await press("PageDown", `${row(1)}> [aria-colindex="6"]`);
    assert.notEqual(await page.$eval(cell, (e) => e.textContent), before);
    assert.match(
      await page.$eval(`${grid}.data-grid__group-status:not(:empty)`, (e) => e.textContent),
      /^51–100 of /,
    );
    // When the group closes, its own row has the active cell.
    await press("ArrowDown", `${row(2)}> [aria-colindex="6"]`);
    await page.$eval(grid + label, (toggle) => toggle.click());
    await focused('.data-grid__body > .data-grid__group-row:first-child > [data-column="packets"]');
  }, "#telemetry.group=region"));

test("rows are selected with the mouse and the keyboard, and copied", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    // Only the test reads the clipboard.
    await page.browserContext().overridePermissions(baseUrl, [
      "clipboard-read",
      "clipboard-sanitized-write",
    ]);
    const until = async (read, expected) => {
      let now;
      for (let attempt = 0; attempt < 200; attempt += 1) {
        now = await read();
        if (JSON.stringify(now) === JSON.stringify(expected)) return;
        await sleep(25);
      }
      assert.deepEqual(now, expected);
    };
    // The nodes that show as selected, whose checkboxes must agree.
    const selected = () =>
      page.$$eval(rows("telemetry"), (rows) =>
        rows
          .filter((row) => {
            const { checked } = row.querySelector(".data-grid__select-row");
            if (checked !== (row.ariaSelected === "true")) throw new Error("They differ");
            return checked;
          })
          .map((row) => Number(row.children[1].textContent.slice(6))),
      ).catch((error) => error.message);
    const bar = () =>
      page.$eval(`${grid}.data-grid__selection`, (bar) =>
        bar.checkVisibility() ? bar.firstChild.textContent : null,
      );
    const all = () =>
      page.$eval(`${grid}.data-grid__select-page`, (box) =>
        box.indeterminate ? "some" : box.checked,
      );
    const said = () => page.$eval(`${grid}.data-grid__copy-status`, (e) => e.textContent);
    const clipboard = () => page.evaluate(() => navigator.clipboard.readText());
    const box = (row) => `${rows("telemetry")}:nth-child(${row}) .data-grid__select-row`;
    const pressWith = async (modifier, key) => {
      await page.keyboard.down(modifier);
      await page.keyboard.press(key);
      await page.keyboard.up(modifier);
    };

    await page.waitForSelector(box(1));
    assert.equal(await bar(), null);
    // A cell needs no selection.
    await page.click(`${rows("telemetry")}:nth-child(2) > :nth-child(6)`);
    await pressWith("Control", "c");
    await until(said, "Copied the cell");
    assert.equal(await clipboard(), "28,834");

    await page.click(box(2));
    await until(selected, [2]);
    await until(all, "some");
    await page.keyboard.down("Shift");
    await page.click(box(4));
    await page.keyboard.up("Shift");
    await until(selected, [2, 3, 4]);
    await until(bar, "3 selected");

    // The space bar does the same from any cell of a row, and leaves the table where it is.
    await page.click(`${rows("telemetry")}:nth-child(3) > :nth-child(2)`);
    await page.keyboard.press("Space");
    await until(selected, [2, 4]);
    for (const row of [4, 5, 6]) {
      await page.keyboard.press("ArrowDown");
      await page.waitForSelector(`${rows("telemetry")}:nth-child(${row}) > :nth-child(2):focus`);
    }
    await pressWith("Shift", "Space");
    await until(selected, [2]);
    await page.keyboard.press("Home");
    await page.waitForSelector(`${box(6)}:focus`);
    await page.keyboard.press("Space");
    await until(selected, [2, 6]);
    assert.equal(await page.$eval(`${grid}.data-grid__table`, (table) => table.scrollTop), 0);

    // The other page has none, and this one still has its own after it.
    await page.click(`${grid}.data-grid__next-page`);
    await page.waitForSelector(`${grid}.data-grid__body [aria-rowindex="53"]`);
    await until(all, false);
    assert.deepEqual(await selected(), []);
    await page.click(box(1));
    await until(bar, "3 selected");
    await page.focus(box(1));
    await pressWith("Control", "c");
    await until(said, "Copied 3 rows");
    assert.deepEqual(
      (await clipboard()).split("\r\n").map((line) => line.split("\t")[0]),
      ["SYNTH-0000002", "SYNTH-0000006", "SYNTH-0000051", ""],
    );
    assert.match(await clipboard(), /^SYNTH-0000002\tap-south\tnominal\t100.7\t28834\t2026-03-28 16:15:18\r\n/);
    await page.click(`${grid}.data-grid__previous-page`);
    await until(selected, [2, 6]);

    // A field, and a text that the user has marked, copy as they do anywhere.
    await page.type(`${grid}.data-grid__filter-from`, "0000");
    await pressWith("Control", "a");
    await pressWith("Control", "c");
    assert.equal(await clipboard(), "0000");

    await page.click(`${grid}.data-grid__select-page`);
    await until(all, true);
    await page.click(`${grid}.data-grid__select-page`);
    await until(all, false);
    await until(bar, "1 selected");

    // A page without HTTPS has no other way than the old one.
    await page.evaluate(() => Object.defineProperty(navigator, "clipboard", { value: undefined }));
    await page.click(`${grid}.data-grid__copy`);
    await until(said, "Copied 1 row");
    const [button] = await page.$$(`${grid}.data-grid__selection button:last-child`);
    await button.click();
    await until(bar, null);
    assert.ok(await page.$(`${grid}.data-grid__select-page:focus`));

    // A new connection starts without a selection, and the page must not show the old one.
    await page.click(box(1));
    await until(bar, "1 selected");
    await page.evaluate(() => window.appSockets[0].close());
    await until(bar, null);
    await until(selected, []);
    await until(all, false);
    const other = await page.browserContext().newPage();
    await other.goto(baseUrl, { waitUntil: "domcontentloaded" });
    await other.bringToFront();
    assert.match(
      await other.evaluate(() => navigator.clipboard.readText()),
      /^SYNTH-0000051\t[^\n]*\r?\n$/,
    );
  }));

test("the rows are downloaded as a file", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const directory = await mkdtemp(join(tmpdir(), "data-grid-"));
    try {
      const session = await page.createCDPSession();
      await session.send("Browser.setDownloadBehavior", {
        behavior: "allow",
        browserContextId: page.browserContext().id,
        downloadPath: directory,
      });
      const file = async (name) => {
        for (let attempt = 0; attempt < 200; attempt += 1) {
          if (existsSync(join(directory, name))) {
            return (await readFile(join(directory, name), "utf8")).split("\r\n");
          }
          await sleep(50);
        }
        assert.fail(`No ${name} but ${await readdir(directory)}`);
      };
      await page.waitForSelector(rows("telemetry"));
      const number = await page.$eval(`${grid}.data-grid__body .data-grid__row`, (e) => e.textContent);
      await page.click(`${grid}.data-grid__footer .data-grid__export-csv`);
      const lines = await file("telemetry.csv");
      assert.equal(lines[0], "\uFEFFNode,Region,Status,Latency (ms),Packets,Last seen");
      assert.equal(lines[1], "SYNTH-0000001,eu-north,nominal,,8352,2026-01-25 00:40:19");
      assert.equal(lines.length, 100_002);
      assert.equal(
        await page.$eval(`${grid}.data-grid__export-status`, (e) => e.textContent),
        "The file has the first 100,000 of 1,000,000 rows",
      );
      // The page is still there, with its connection.
      assert.equal(await page.evaluate(() => window.appSockets.length), 1);
      assert.equal(
        await page.$eval(`${grid}.data-grid__body .data-grid__row`, (e) => e.textContent),
        number,
      );

      const critical = '[data-grid-id="critical-nodes"] ';
      await page.click(`${critical}.data-grid__select-row`);
      await page.waitForSelector(`${critical}.data-grid__selection:not([hidden])`);
      await page.click(`${critical}.data-grid__selection .data-grid__export-csv`);
      const selected = await file("critical-nodes.csv");
      assert.equal(selected.length, 3);
      assert.match(selected[1], /^SYNTH-\d+,[a-z-]+,127.0,/);
    } finally {
      await rm(directory, { recursive: true });
    }
  }));

test("a grid without rows says so, and can be cleared", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const visible = () =>
      page.$eval(
        `${grid}.data-grid__notice`,
        (notice) => notice.getBoundingClientRect().height > 1,
      );
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    assert.equal(await visible(), false);
    await page.type(`${grid}.data-grid__filter-from`, "nothing");
    await page.waitForSelector(`${grid}[data-state="empty"]`);
    assert.equal(await visible(), true);
    await page.click(`${grid}.data-grid__notice .data-grid__clear-filters`);
    await page.waitForSelector(rows("telemetry"));
    assert.equal(await visible(), false);
  }));

test("a drawn cell has an event of the page", () =>
  withPage(async (page) => {
    const critical = rowReader(page, "critical-nodes");
    const regions = (rows) => [...new Set(rows.map((row) => row[1]))];
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await critical.until((rows) => regions(rows).length > 1);

    const button = `${rows("telemetry")} .region`;
    const region = await page.$eval(button, (e) => e.textContent);
    await page.click(button);
    await critical.until((rows) => regions(rows).join() === region);
    assert.equal(await page.$eval(".chip", (e) => e.textContent), region);
    await page.click(".chip");
    await critical.until((rows) => regions(rows).length > 1);
    assert.equal(await page.$eval(".chip", (e) => e.hidden), true);

    // A new connection has no region, so the page must not show one.
    await page.click(button);
    await critical.until((rows) => regions(rows).join() === region);
    await page.evaluate(() => window.appSockets[0].close());
    await critical.until((rows) => regions(rows).length > 1);
    assert.equal(await page.$eval(".chip", (e) => e.hidden), true);
  }));

test("an order that is selected shows its lines", () =>
  withPage(async (page) => {
    const orders = rowReader(page, "orders");
    const lines = rowReader(page, "order-lines");
    const linesGrid = '[data-grid-id="order-lines"] ';
    const chip = () => page.$eval(".chip", (e) => (e.hidden ? null : e.textContent));
    const saysWhatToDo = () =>
      page.waitForFunction(
        (grid) =>
          document.querySelector(`${grid}[data-state="empty"] .data-grid__status`)?.textContent ===
          "Select an order to see its lines",
        {},
        linesGrid,
      );
    const amount = (text) => Math.round(Number(text.replace(/[$,]/g, "")) * 100);
    const ofOrders = (wanted) => (rows) =>
      rows.length > 0 &&
      [...new Set(rows.map((row) => row[0]))].sort().join() ===
        wanted.map((row) => row[0]).sort().join();
    const check = (n) => page.click(`${rows("orders")}:nth-child(${n}) .data-grid__select-row`);

    await orders.until((rows) => rows.length === 10);
    await saysWhatToDo();
    assert.equal(await chip(), null);
    const [first, , third] = await orders.read();

    await check(1);
    await lines.until(ofOrders([first]));
    assert.equal(await chip(), `Order ${first[0]}`);
    // An order has at most eight lines, so they are all on the page.
    assert.equal(
      (await lines.read()).reduce((sum, row) => sum + amount(row[6]), 0),
      amount(first[5]),
    );
    await check(3);
    await lines.until(ofOrders([first, third]));
    assert.equal(await chip(), "2 orders");

    // A filter that leaves nothing is another matter.
    await page.type(`${linesGrid}.data-grid__filter-from`, "nothing");
    await page.waitForFunction(
      (grid) => document.querySelector(`${grid}.data-grid__status`).textContent === "No rows",
      {},
      linesGrid,
    );
    await page.click(`${linesGrid}.data-grid__notice .data-grid__clear-filters`);
    await lines.until(ofOrders([first, third]));

    // The chip clears the other grid's selection.
    await page.click(".chip");
    await saysWhatToDo();
    assert.equal(await chip(), null);
    assert.equal(await page.$('[data-grid-id="orders"] [aria-selected="true"]'), null);

    // A new connection has no selection, so there are no lines either.
    await check(1);
    await lines.until(ofOrders([first]));
    await page.evaluate(() => window.appSockets[0].close());
    await saysWhatToDo();
    assert.equal(await chip(), null);
  }, "orders"));

test("a link works on a page with a path", () =>
  withPage(async (page) => {
    const orders = rowReader(page, "orders");
    await orders.until((rows) => rows.length > 0 && rows.every((row) => row[2] === "Japan"));
    assert.equal(await page.evaluate(() => location.pathname), "/orders");
    await page.click('.pages a[href="/"]');
    await page.waitForSelector(rows("telemetry"));
  }, "orders#orders.filter.country.in=Japan"));

test("a theme can be on the page or on one grid", () =>
  withPage(async (page) => {
    const background = (id) =>
      page.$eval(
        `[data-grid-id="${id}"] .data-grid__footer`,
        (footer) => getComputedStyle(footer).backgroundColor,
      );
    const cyber = "rgb(18, 22, 27)";
    const paper = "rgb(247, 248, 250)";
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    assert.equal(await background("telemetry"), cyber);
    await page.click('.themes [value="paper"]');
    await page.waitForSelector('html[data-theme="paper"]');
    assert.equal(await background("telemetry"), paper);
    await page.$eval('[data-grid-id="critical-nodes"]', (grid) => {
      grid.dataset.theme = "cyber";
    });
    assert.equal(await background("critical-nodes"), cyber);
    assert.equal(await background("telemetry"), paper);

    // A page's own CSS wins, without !important.
    await page.addStyleTag({ content: ".data-grid { --dg-bg-raised: rgb(1, 2, 3) }" });
    assert.equal(await background("telemetry"), "rgb(1, 2, 3)");
  }));

const link =
  "#telemetry.filter.latency.between=40&telemetry.filter.latency.between=60.5" +
  "&telemetry.page=3&telemetry.sort=seen-at.desc&critical-nodes.page=2";

test("a link opens its view, which lasts through a lost connection", () =>
  withPage(async (page) => {
    const nodes = rowReader(page, "telemetry");
    const shown = async () => ({
      rows: await nodes.read(),
      page: await page.$eval(
        '[data-grid-id="telemetry"] .data-grid__page-number',
        (input) => input.value,
      ),
      other: await page.$eval(
        '[data-grid-id="critical-nodes"] .data-grid__page-number',
        (input) => input.value,
      ),
      from: await page.$eval(
        '[data-grid-id="telemetry"] [data-column="latency"] .data-grid__filter-from',
        (input) => input.value,
      ),
      hash: await page.evaluate(() => location.hash),
    });
    await nodes.until((rows) => rows.length === 50);
    const first = await shown();
    assert.deepEqual(
      { ...first, rows: null },
      { rows: null, page: "3", other: "2", from: "40", hash: link },
    );
    assert.ok(first.rows.every((row) => row[3] >= 40 && row[3] <= 60.5));

    await page.evaluate(() => {
      document.querySelector(".data-grid__body").replaceChildren();
      window.appSockets[0].close();
    });
    await nodes.until((rows) => rows.length === 50);
    assert.deepEqual(await shown(), first);

    await page.reload({ waitUntil: "domcontentloaded" });
    await nodes.until((rows) => rows.length === 50);
    assert.deepEqual(await shown(), first);

    // Another link on the same page does not load the page again.
    await page.evaluate(() => {
      window.samePage = true;
      location.hash = "#telemetry.filter.node.eq=SYNTH-0000007&telemetry.page=x";
    });
    await nodes.until((rows) => rows.length === 1 && rows[0][0] === "SYNTH-0000007");
    assert.equal((await shown()).other, "1");
    assert.equal((await shown()).hash, "#telemetry.filter.node.eq=SYNTH-0000007");
    await page.goBack();
    await nodes.until((rows) => rows.length === 50);
    assert.deepEqual(await shown(), first);
    assert.ok(await page.evaluate(() => window.samePage));
  }, link));

test("the pager moves one grid, and leaves the other alone", () =>
  withPage(async (page) => {
    const pagerOf = (id) => `[data-grid-id="${id}"] .data-grid__`;
    const pager = pagerOf("telemetry");
    const shows = (number, node) =>
      page.waitForFunction(
        (input, row, number, node) =>
          document.querySelector(input).value === number &&
          document.querySelector(row)?.children[1].textContent === node,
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

// Replace the page's WebSocket, so that the test says when it can connect again.
function holdConnections() {
  const Real = window.WebSocket;
  window.connections = "open";
  window.WebSocket = class {
    constructor(...args) {
      if (window.connections === "open") return new Real(...args);
      setTimeout(() => this.onclose?.({}));
    }
    close() {}
  };
}

const offlineParts =
  ".data-grid__toolbar, .data-grid__header, .data-grid__body, .data-grid__notice, .data-grid__footer";

test("the grids stop while offline, and say so if it lasts", () =>
  withPage(async (page) => {
    const grid = '[data-grid-id="telemetry"] ';
    const from = `${grid}[data-column="node"] .data-grid__filter-from`;
    const nodes = rowReader(page, "telemetry");
    const messages = () =>
      page.$$eval(".data-grid__connection", (all) => all.map((e) => e.textContent));
    const inert = () =>
      page.$$eval(offlineParts, (all) => [...new Set(all.map((e) => e.inert))]);
    const focused = () =>
      page.evaluate(() => {
        const element = document.activeElement;
        return element.className || element.tagName;
      });
    const disconnect = () =>
      page.evaluate(() => {
        window.connections = "closed";
        window.appSockets.at(-1).close();
      });
    const lasting = () =>
      page.waitForSelector('[data-connection="lost"] .data-grid__connection:not(:empty)');
    const reconnect = async () => {
      await page.evaluate(() => (window.connections = "open"));
      await page.waitForFunction(
        (parts) => [...document.querySelectorAll(parts)].every((e) => !e.inert),
        { timeout: 12_000 },
        offlineParts,
      );
    };
    await nodes.until((rows) => rows.length === 50);
    await page.evaluate(holdConnections);
    assert.deepEqual(await inert(), [false]);

    // Text that has not become the view yet. The box and the rows agree afterwards.
    // Both happen at once, or a slow computer could filter the rows first.
    await page.focus(from);
    await page.evaluate(() => {
      document.execCommand("insertText", false, "0000007");
      window.connections = "closed";
      window.appSockets.at(-1).close();
    });
    await page.waitForFunction(
      (parts) => [...document.querySelectorAll(parts)].every((e) => e.inert),
      {},
      offlineParts,
    );
    assert.deepEqual(await messages(), ["", ""]);
    await lasting();
    assert.deepEqual(await messages(), Array(2).fill("Connection lost. Reconnecting…"));
    // The rows are there to read, also those further down.
    assert.ok((await nodes.read()).length > 0);
    const table = await page.$(`${grid}.data-grid__table`);
    // Fonts differ, so the table could be below the window.
    await table.evaluate((e) => e.scrollIntoView());
    const box = await table.boundingBox();
    await page.mouse.move(box.x + 200, box.y + 200);
    await page.mouse.wheel({ deltaY: 300 });
    await page.waitForFunction((table) => table.scrollTop > 0, {}, table);
    // The mouse and the keyboard reach nothing in it.
    assert.equal(await focused(), "BODY");
    await page.mouse.click(box.x + 60, box.y + 20);
    await page.keyboard.type("5");
    await reconnect();
    assert.deepEqual(await messages(), ["", ""]);
    await page.waitForFunction(
      (from) => document.activeElement.matches(from),
      {},
      from,
    );
    await page.waitForFunction(
      (from) => location.hash.includes("node") === (document.querySelector(from).value !== ""),
      {},
      from,
    );
    const typed = await page.$eval(from, (input) => input.value);
    await nodes.until((rows) =>
      typed === "" ? rows.length === 50 : rows.every((row) => row[0].includes(typed)),
    );

    // The keyboard is where it was, although the rows are new.
    await page.click(from, { count: 3 });
    await page.keyboard.press("Backspace");
    await nodes.until((rows) => rows.length === 50);
    await page.click(`${rows("telemetry")}:nth-child(4) > :nth-child(4)`);
    const cell = () =>
      page.evaluate(() => {
        const { activeElement } = document;
        const row = activeElement.closest(".data-grid__row");
        return row && [row.getAttribute("aria-rowindex"), activeElement.ariaColIndex];
      });
    const place = await cell();
    await disconnect();
    await lasting();
    assert.equal(await cell(), null);
    await page.evaluate(() => {
      window.replaced = false;
      new MutationObserver(() => (window.replaced = true)).observe(
        document.querySelector(".data-grid__body"),
        { childList: true },
      );
    });
    await reconnect();
    await page.waitForFunction(() => window.replaced);
    await sleep(100);
    assert.deepEqual(await cell(), place);
    await page.keyboard.press("ArrowDown");
    await sleep(100);
    assert.equal(Number((await cell())[0]), Number(place[0]) + 1);

    // A button of the footer, and a number that was not entered yet.
    await page.focus(`${grid}.data-grid__page-number`);
    await page.keyboard.type("9");
    await disconnect();
    await lasting();
    await reconnect();
    await page.waitForFunction(
      (input) => document.querySelector(input).value === "1",
      {},
      `${grid}.data-grid__page-number`,
    );
    assert.match(await focused(), /data-grid__page-number/);

    // The focus stays where the user has taken it meanwhile.
    await page.evaluate(() =>
      document.body.insertAdjacentHTML("afterbegin", "<button id=elsewhere>x</button>"),
    );
    await disconnect();
    await lasting();
    await page.focus("#elsewhere");
    await reconnect();
    assert.equal(await page.evaluate(() => document.activeElement.id), "elsewhere");
  }));

test("a short drop says nothing, and the browser reports a lost network", () =>
  withPage(async (page) => {
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await page.evaluate(() => {
      window.said = [];
      window.stopped = false;
      const observer = new MutationObserver((changes) => {
        for (const { target } of changes) {
          if (target.inert) window.stopped = true;
          if (target.matches(".data-grid__connection") && target.textContent)
            window.said.push(target.textContent);
        }
      });
      observer.observe(document.body, {
        attributes: true,
        attributeFilter: ["inert"],
        childList: true,
        subtree: true,
      });
      // The socket itself does not close.
      window.dispatchEvent(new Event("offline"));
    });
    await page.waitForFunction(
      (parts) =>
        window.appSockets.length === 2 &&
        [...document.querySelectorAll(parts)].every((e) => !e.inert),
      {},
      offlineParts,
    );
    // Longer than the message would have waited.
    await sleep(700);
    assert.ok(await page.evaluate(() => window.stopped));
    assert.deepEqual(await page.evaluate(() => window.said), []);
  }));

test("a click while offline is not sent later", () =>
  withPage(async (page) => {
    const pager = '[data-grid-id="telemetry"] .data-grid__';
    await page.waitForSelector(rows("telemetry"), { timeout: 10_000 });
    await page.evaluate((next) => {
      window.sent = [];
      const send = WebSocket.prototype.send;
      WebSocket.prototype.send = function (text) {
        // Each connection begins with the views of the grids.
        if (!text.includes("resume-requested")) window.sent.push(text);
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
