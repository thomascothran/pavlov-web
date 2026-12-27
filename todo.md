# To do

Finding numbers refer to [assessment.html](assessment.html). Where the two
differ, this file has the later decision.

## Ground rules

- Work happens on the `assessment` branch.
- The library is pre-alpha and has no users. Change APIs freely, without
  migration notes or compatibility code.
- For each finding: write failing tests first, then fix it, then make one commit.
- Before each commit, run the JVM, ClojureScript, Squint and Chrome suites. The
  commands are in the [README](README.md#tests).

## Step 1: lost or misreported data

### 13. Reordering deletes children

Reordering `Header, a, b, c` with `:child-ids ["b" "a"]` leaves only `b, a`.

**Decision:** only the listed children swap places. All others stay where they
are, so the result is `Header, b, a, c`. We rejected moving unlisted children to
the end, because that puts the header at the bottom.

- [x] Test: children that are not listed, or have no ID, keep their positions.
- [x] Test: IDs that match no child are ignored, as they are now.
- [x] Fix `reorder-children!` in `web/dom/op.cljc`.

### 14. Responses lose their status

A 204, a plain text reply and a 500 with an HTML page all become error events
with only a JSON parse message.

**Decision:** every HTTP reply is a response event with `:status`, `:ok` and
`:headers`, including a 500 with an HTML page. Programs check `:ok`. The one
exception is broken JSON.

| Reply | Event | Contents |
| --- | --- | --- |
| JSON | response | `:body` is the parsed data |
| Other text, such as HTML | response | `:body` is a string |
| Empty, such as a 204 | response | `:body` is `nil` |
| Labelled as JSON, but does not parse | error | `:error`, `:status`, `:headers` |
| None: no connection, or cancelled | error | `:error` |

`:error` has `:name` as well as `:message`, so that a cancelled request can be
recognised.

- [x] Test each row of the table with real `Response` objects.
- [x] Test: a cancelled request has `:name "AbortError"`.
- [x] Fix `web/fetch.cljc`.
- [x] Update the docstrings and the fetch section of the module README.
- [x] Make the sign-up example check `:ok`. It treats every response as saved.

### 17. Input arrives late or not at all

Debounced input arrives after the submit it came before. If the page clears the
form on submit, the late event also has the value `""`, because the value is
read when the timer fires. Throttling sends only the first of several quick
changes, so the last value is lost.

**Decision:** send a form's waiting input just before its submit. When a
throttle interval ends, send the latest value if any were held back.

The second part applies to `input` and `change` only. Sending a held-back click
or submit late would turn a double click into two actions.

- [x] Test: waiting input arrives before the submit, with the typed value, and
      only once.
- [x] Test: submitting one form does not send input waiting in another.
- [x] Test: typing `c`, `ca`, `cat` quickly with a throttle sends `c`, then `cat`.
- [x] Test: a single throttled event is sent once.
- [x] Fix `web/dom/scheduler.cljc`, and `web/dom.cljc` if needed.

### Finish step 1

- [x] Mark 13, 14 and 17 as done in `assessment.html`.

## Later steps

Steps without a decision here have only the suggestions in the assessment.

- [x] **Step 2:** detect dead connections (18). **Decision:** the Ring adapter
      answers heartbeats. If nothing arrives from the server between two
      heartbeats, the browser disconnects and reconnects. Heartbeats stay off
      unless `:heartbeat-interval-ms` is set.
- [x] **Step 3:** finish the DOM event API: removable listeners (15) and custom
      events (16). `attach-dom-events!` returns a function that detaches, and
      `make-dom-event-redirect-bthread` takes the names to redirect.
- [x] **Step 4:** fix the example's duplicate runtimes (19).
- [ ] **Step 5:** work through the smaller issues (20).
  - [x] Vary reconnect delays, and accept a full WebSocket `:url`.
  - [x] Report DOM ops of an unknown kind.
  - [x] Warn about invalid debounce and throttle delays. Report `:composing?`
        with key presses.
  - [x] Stop using deprecated core functions, and delete unused files.
  - [x] Send form field names the same way from both compilers.
        **Decision:** they are keywords. Names that are not valid keywords, such
        as `first name`, are not supported, and the README says so.
  - [x] Make EDN the default codec. **Decision:** plain `pr-str` and an EDN
        reader. Squint sends keyword values as strings, so the example servers
        use a Malli schema to restore them. We rejected JSON, and an EDN printer
        of our own.
  - [ ] Decide whether DOM ops and sends should move out of bthreads.
- [ ] **Step 6:** design the larger features: a server runtime for many clients,
      connection security, and recovery after a reconnect. Discuss each before
      writing code.
- [ ] **Step 7, before a release:** document the library, and make `deploy` run
      every test suite from a clean `master`.
