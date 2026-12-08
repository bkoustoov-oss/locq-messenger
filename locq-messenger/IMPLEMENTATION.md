# LocQ Messenger — Step-by-Step Implementation Plan

This project implements the planning document (`../planning-bluetooth-messenger.md`):
a Bluetooth-based messenger with hold-and-forward, end-to-end encryption,
self-destructing messages, voice calls, node independence, nearest-node
search, shortest-path routing with signal-stability tie-break, and
jamming/interference evasion. No SIM/cellular dependency.

All core logic is written in **Erlang/OTP** and unit-tested with **eunit**.
The Bluetooth transport (Linux/Windows/Android) is integrated in later phases
(see "Phase 7" and "Phase 8"). The UI is a static web page (works in any
browser on Windows, Ubuntu, Android).

## Project layout

```
locq-messenger/
├── IMPLEMENTATION.md
├── rebar.config
├── src/
│   ├── locq_msg.erl        # message record; wipe/1 = self-destruct
│   ├── locq_e2e.erl       # ECDH x25519 identities + AES-256-GCM seal/unseal
│   ├── locq_store.erl     # hold store (ETS); hold/release/destroy
│   ├── locq_router.erl    # shortest path (fewest hops), stability tie-break
│   ├── locq_node.erl      # send / hold / forward_held
│   ├── locq_cli.erl       # CLI (send, list, forward, edges, demo)
│   └── locq.app.src
├── test/
│   ├── locq_msg_tests.erl
│   ├── locq_e2e_tests.erl
│   ├── locq_store_tests.erl
│   ├── locq_router_tests.erl
│   └── locq_node_tests.erl
├── priv/ui/
│   ├── index.html
│   ├── style.css
│   └── app.js
├── locq            # escript wrapper for the CLI
└── locq.escript
```

## Phase 0 — Toolchain setup (done in this environment)

Install Erlang/OTP (no root needed: download `.deb` packages and extract), plus `escript` for the CLI.

## Phase 1 — Project scaffold (done)

`rebar.config`, `src/locq.app.src`, directory layout.

## Phase 2 — Message + E2E encryption (done)

- `locq_msg`: message record (id, from, to, payload, status, iv, tag, aad).
  `wipe/1` implements self-destruct (clears payload/iv/tag/aad/plaintext).
- `locq_e2e`: per-node ECDH x25519 identities (`ensure_identity/1`); shared
  pair key (`pair_key/2`); AES-256-GCM seal/unseal with random IV, AAD = message id.
  Tampering is detected ({error, bad_aad}).

Tests: `locq_msg_tests`, `locq_e2e_tests` (incl. tamper detection).

## Phase 3 — Hold store + routing (done)

- `locq_store`: ETS-based hold store. `hold/1`, `release/1`, `get/1`,
  `held/0`, `destroy/1` (self-destruct removes the message).
- `locq_router`: `shortest_path/3` enumerates simple paths and picks the
  shortest (fewest hops), tie-break by total stability; `next_hop/2`.

Tests: `locq_store_tests`, `locq_router_tests`.

## Phase 4 — Node lifecycle: send / hold / forward (done)

`locq_node`:
- `send(From, To, Text)`: seals the message (E2E), then routes.
  - No route → message is held (stored encrypted).
  - Route exists → message is delivered (final node unseals it) and destroyed.
- `forward_held/0`: delivers held messages whose recipient is now reachable.
- `list_held/0`.

Tests: `locq_node_tests` (deliver, hold, forward).

## Phase 5 — CLI (done)

`./locq demo` exercises hold → forward in one run; `./locq send A B "text"`,
`./locq list`, `./locq forward`, `./locq edges A B 1.0` are available.

## Phase 6 — Static UI (done, backend not wired)

`priv/ui/` (index.html, style.css, app.js) — a clean single-page UI:
send form, edge editor, held-messages list, forward button. Open
`priv/ui/index.html` in any browser (Windows, Ubuntu, Android).

## Phase 7 — Bluetooth transport adapters (TODO)

Implement the `locq_bt` behaviour with per-platform adapters:

- **Linux (BlueZ)**: use `blueer`/D-Bus (or `erlang-dbus`) for GATT,
  advertising, connection, and link-layer stability (RSSI).
- **Windows**: WinRT Bluetooth APIs (via `erl_interface` NIF or a port).
- **Android**: NDK/Java bridge for BLE.

Adapter responsibilities:
- discover nodes (advertising), establish two-way link (pairing),
- transmit ciphertext, report link stability (for routing/jamming decisions),
- voice call signaling/media (Phase 9).

Also to be added:
- **Jamming detector** (`locq_jamdet` behaviour): watch link metrics,
  detect interference, and trigger rerouting/evasion.
- **Voice call** (`locq_voicecall` behaviour): start/stop audio calls over
  an established link; ephemeral, not stored.

## Phase 8 — Serve the UI from Erlang + wire it

Add a minimal HTTP server (gen_tcp or inets httpd) that serves `priv/ui`
and exposes a command endpoint (JSON or line-based) to the node core.
The UI then talks to the node (send, list held, forward, set edges).

## Phase 9 — Voice calls, jamming evasion, nearest-node search

- Nearest-node search: scan discovered nodes, score by link stability,
  select the best (per requirement).
- Routing uses real link availability/stability instead of the simulated
  edge set (`locq_node:set_edges/1` is replaced by a topology from the
  adapter layer).
- Jamming: detect (RSSI spikes, channel denial) and evade (channel switch,
  reroute via other nodes).
- Voice calls over the established link.

## Running the tests

```
erlc -o ebin src/*.erl
erlc -o ebin -I /home/cyberps/erlang/usr/lib/erlang/lib/eunit-2.9.1/include test/*.erl
erl -noshell -pa ebin -eval 'eunit:test([locq_msg_tests, locq_e2e_tests, locq_store_tests, locq_router_tests, locq_node_tests], [verbose]), halt().'
```

All 11 tests currently pass.
