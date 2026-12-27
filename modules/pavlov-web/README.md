# Pavlov Web

## HTTP requests through Pavlov IO

Compose the pending-state bthread with a Fetch handler registered through
`tech.thomascothran.pavlov.io/make-subscriber!`:

```clojure
(require '[tech.thomascothran.pavlov.bprogram :as bp]
         '[tech.thomascothran.pavlov.io :as io]
         '[tech.thomascothran.pavlov.web.fetch :as fetch])

(def program
  (bp/make-program!
   {:fetch-state (fetch/make-fetch-bthread)}
   {:subscribers
    {:http (io/make-subscriber!
            {:pavlov.web.fetch/request
             (fetch/make-fetch-handler js/globalThis.fetch)})}}))

(bp/submit-event! program
                  {:type :pavlov.web.fetch/request
                   :request/id "load-tasks"
                   :url "/tasks"
                   :fetch-opts #js {:method "GET"}
                   :in-flight-event-type :tasks/loading
                   :response-event-type :tasks/loaded
                   :error-event-type :tasks/load-failed})
```

Use `js/globalThis.fetch` rather than `js/fetch`. Squint compiles `js/fetch` to
`fetch`, which here is the namespace alias.

The bthread requests correlated pending state but performs no IO. The subscriber
starts Fetch and reports response/error events to its originating program. The
handler does not submit pending events itself. Pending state participates in
normal event selection; it can still be blocked by another bthread.

Every HTTP reply is a response event, including a 500 with an HTML page, so
check `:ok` before treating a request as successful:

| Reply | Event | Contents, besides `:request/id` |
| --- | --- | --- |
| JSON | response | `:status`, `:ok`, `:headers`, and the parsed `:body` |
| Other text, such as HTML | response | the same, but `:body` is a string |
| Empty, such as a 204 | response | the same, but `:body` is `nil` |
| Labelled as JSON, but does not parse | error | `:error`, `:status`, `:headers` |
| None: no connection, or cancelled | error | `:error` |

`:error` has a `:name` and a `:message`. The name is `"AbortError"` when a
request is cancelled with `AbortController` and no reason is given.

Fetch options pass through unchanged: use native JavaScript options with browser
Fetch. Cancellation, retries, and late-completion handling remain caller-owned.

**Migration:** `make-fetch-bthread` now accepts zero arguments only. Remove the
old submit/Fetch constructor arguments and register the IO handler separately. `make-fetch-fn` retains the legacy
explicit-submit subscriber contract, including directly submitted pending state.
Do not install both the legacy subscriber and the new IO path for the same
requests, or pair the legacy subscriber with the pending-state bthread.

## Form values

`submit` and `reset` events have the form's values under
`[:dom/form :values]`, as a map from field name to value:

```clojure
{:email "a@b.c" :first-name "Ada" :topic ["news" "events"]}
```

- Field names become keywords. Use names such as `first-name`. A name with a
  space or brackets, such as `first name` or `user[email]`, is not a valid
  keyword, and the server cannot read a message that contains one.
- What the user typed or picked is always a string.
- The value is a vector for every checkbox, for `<select multiple>`, and for a
  name shared by several controls, except radio buttons.

## Sending events to the server

Request `:pavlov.web.server/send-event` to send an event. The library does not
keep or retry events that cannot be sent. The bthread that requests the send
decides what follows, by naming an event type for the failure:

```clojure
(b/bids
 [{:wait-on #{:task/save-clicked}}
  {:request #{{:type :pavlov.web.server/send-event
               :event {:type :task/create :id 1}
               :on-error-event-type :task/not-sent}}}
  {:wait-on #{:task/not-sent}}
  {:request #{{:type :task/show-offline-message}}}])
```

The failure event contains the event that was not sent:

```clojure
{:type :task/not-sent
 :event {:type :task/create :id 1}
 :reason :disconnected}
```

`:reason` says what went wrong:

| Reason | Meaning |
| --- | --- |
| `:disconnected` | There was no connection. |
| `:send-error` | The socket did not accept the event. |
| `:encode-error` | The event could not be encoded, so trying again will not help. |

The last two include `:error {:message "..."}`. This works the same in the
browser and on the server. Without `:on-error-event-type`, a failed send only
prints a warning. No failure event does not mean that the server received the
event; for that, have the server reply.

To keep events while offline, see `make-forward-events-bthread` in the
[example app](../../examples/web/src/pavlov_web_example/client/runtime.cljs).

**Migration:** sends used to be blocked while disconnected. They now fail with
the reason `:disconnected`.

## Reading events from the browser

Events are sent as EDN in both directions. Pass `:encode` and `:decode` to
`make-browser-websocket-connection!` and `make-ring-websocket-adapter` to use
another format.

On the server, check each event before acting on it, because a client can send
anything. We suggest a [Malli](https://github.com/metosin/malli) schema.

If you have Squint clients, the schema can also restore keywords. Squint has no
keywords, only strings. Map keys arrive as keywords from both compilers, but
keyword values do not:

```clojure
{:type :task/save  :status :done}    ; from ClojureScript
{:type "task/save" :status "done"}   ; from Squint
```

Malli's JSON transformer turns strings into keywords where the schema has a
keyword, and leaves keywords alone, so one schema works for both:

```clojure
(require '[malli.core :as m]
         '[malli.transform :as mt])

(def client-event
  [:multi {:dispatch (comp keyword :type)}
   [:task/save [:map
                [:type :keyword]
                [:status [:enum :open :done]]]]])

(def decode-event
  (m/decoder client-event
             (mt/transformer mt/json-transformer
                             mt/strip-extra-keys-transformer)))

(def valid-event? (m/validator client-event))
```

Pavlov Web does not depend on Malli. The example app shows a complete version in
[client_events.clj](../../examples/web/src/pavlov_web_example/client_events.clj).

## Detecting dead connections

When a network drops, the browser can keep a WebSocket open for minutes without
noticing. To find out sooner, pass `:heartbeat-interval-ms` to
`make-browser-websocket-connection!`. It is off by default.

The browser then sends a heartbeat each interval, and the server answers it. If
nothing at all arrives before the next heartbeat is due, the browser closes the
connection, the program gets `:pavlov.web.server/disconnected`, and reconnecting
starts as usual. With an interval of 20 seconds, a dead connection is noticed
within about 40.

`make-ring-websocket-adapter` answers heartbeats. A server that does not use it
must answer each `{:type :pavlov.web.server/heartbeat}` with the same event.
Otherwise a quiet page keeps reconnecting. Programs do not see heartbeats.

## Logging messages

The library prints warnings and errors to the console, but not messages, because
they can contain anything a user typed. Messages to and from the server are
ordinary events, so add a subscriber to log them:

```clojure
(defn log-server-messages
  [event _program]
  (case (:type event)
    :pavlov.web.server/send-event
    (js/console.log "sending" (str (:type (:event event))))

    :pavlov.web.server/event-received
    (js/console.log "received" (str (:type (:event event))))

    nil))

(bp/make-program! bthreads
                  {:subscribers {:log log-server-messages}})
```

This prints only event types. Log the whole event with `(pr-str event)` while
debugging, but not in production.

## Experimental Squint support

Pavlov core and the browser-facing parts of Pavlov Web can be compiled with
[Squint](https://github.com/squint-cljs/squint). The implementation and tests
are shared with full ClojureScript; Squint-specific files only configure test
and ESM entrypoints.

Squint consumes source roots rather than Clojars JARs, so check out
[pavlov](https://github.com/thomascothran/pavlov) next to this repository.

```bash
cd modules/pavlov-web
npm ci && npm run test:squint

cd ../../examples/web
npm ci && npm run test:squint && npm run build:squint
```

The example server exposes the Squint bundle at `/browser-only-squint` and
`/game-of-life-squint`; the original Shadow CLJS pages remain at
`/browser-only` and `/game-of-life`. A consuming project can configure paths
directly:

```clojure
{:paths ["src"
         "../pavlov/modules/pavlov/src"
         "../pavlov-web/modules/pavlov-web/src"]}
```

Support remains experimental and currently inherits Pavlov core's primitive
string/keyword bthread-name and event-type profile. Collection-valued names or
event types and the `b/thread` macro are not yet guaranteed under Squint.
