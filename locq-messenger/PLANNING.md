# Planning: Bluetooth-Based Messenger and Voice Call (No SIM / Cellular Dependency)

## 1. Purpose

Define the planning for a messenger system that:

- Runs entirely on **Bluetooth** (Classic or BLE) — **no SIM-based / cellular network dependency** (no LTE, no roaming, no operator core network).
- Lets devices **intercommunicate** for **RX/TX** message exchange.
- Supports **hold-and-forward**: a message may be held at a device until the intended (or next-hop) device is reachable, then forwarded.
- Stores messages in an **encrypted** form **until further communication** (i.e., while held/pending or at rest).
- Stores **only end-to-end message data** — there is **no message history** (no logs, no stored conversation state, no routing/forwarding metadata retained after delivery/handoff).

Additionally, the system must support:

- **Voice calls** between nodes once a successful two-way link is established.
- **Node independence**: every machine (device) runs as an independent node.
- **Nearest-communication search**: nodes search for the nearest communicable node.
- **Routing decision**: choose the shortest path, working on the most signal-stable links.
- **Jamming/interference handling**: nodes can detect jamming signals and evade them (or any interference), so communication continues over clean links when possible.
- **Self-destructing messages**: message data destroys itself as soon as it has been delivered or handed off.

## 2. Glossary

| Term | Meaning |
|---|---|
| **Node** | Any device running the messenger node software (endpoint, relay, or both). |
| **Endpoint** | A node that composes/sends or receives messages. |
| **Relay / intermediate** | A node that holds a message and forwards it to the next node toward the addressee. |
| **Message** | A single end-to-end message: sender → recipient (final or routed via relays). |
| **Hold** | A node retains an undelivered message (in the encrypted store) until the next intended recipient is reachable. |
| **Forwarding** | Transfer of the message from one node to the next toward the recipient; after forwarding, the message leaves the hold of the previous node. |
| **End-to-end message data** | The final encrypted message payload as produced/consumed by the endpoint pair (sender and final recipient). |
| **History** | Any record of past messages, contacts, routes, delivery attempts, or conversation state. **Must not be stored.** |
| **Node independence** | Every machine with the node software operates autonomously; no external coordination, central controller, or dependency on other nodes for basic operation. |
| **Voice call** | A real-time audio exchange established over an already-established Bluetooth link between two nodes. |
| **Link stability** | Quality metric of a Bluetooth link (e.g., RSSI, signal-to-noise ratio, connection success). Higher stability is better. |
| **Jamming signal / interference** | An external RF disturbance on the Bluetooth channel (e.g., noise, deauthentication, channel denial). |
| **Self-destructing message** | A message whose data is destroyed (zeroized) as soon as it has been delivered or handed off; it does not persist anywhere. |

## 3. Requirements

### 3.1 Functional requirements

1. Two or more nodes discoverable over Bluetooth (advertising / GATT) without any cellular network.
2. RX/TX between nodes: a node can send a message to another node, and receive a message from another node.
3. Hold-and-forward: if the intended recipient is not currently reachable, the message is stored (encrypted) at an intermediate/holding node and later forwarded when a route to the recipient becomes available.
4. A message is stored **only in encrypted form** (never plaintext at rest).
5. **No message history**: once a message is delivered (or forwarded onward), it is not retained by any node; the store contains no logs, no contacts, no routes, no delivery metadata.
6. **Voice calls**: after a successful two-way (RX/TX capable) link is established between two nodes, either node can call the other through that link (audio exchange).
7. **Node independence**: every machine that runs the node software operates as an independent node; any node can communicate directly or via relays without any external setup.
8. **Nearest-communication search**: a node searches for and selects the nearest communicable node (by link quality), not merely any discoverable node.
9. **Routing decision**: the system selects the path that is **shortest** (fewest hops), and among candidates works on the **most signal-stable** links; degraded/jammed links are avoided or rerouted around.
10. **Jamming/interference handling**: nodes can detect jamming signals and interference, and evade them (e.g., by changing channels/parameters or rerouting via other nodes) so that communication proceeds over clean links whenever possible.

### 3.2 Non-functional requirements

- **No SIM dependency**: the stack must work with Bluetooth radios only (BLE and/or Bluetooth Classic). No cellular modem, no SIM swap, no network operator involvement.
- **End-to-end encryption (E2E)**: only the endpoint pair (sender + final recipient) can decrypt the message content; relays must not be able to read the message payload. Voice-call signaling/media over a link inherits the link's protection; calls are ephemeral and not stored.
- **Link quality preference**: routing and neighbor selection prefer links with the highest measured stability (e.g., RSSI/SNR-based scoring).
- **Minimal stored footprint**: only the encrypted end-to-end message data is stored; storage usage is bounded by pending (held) messages only.
- **Volatile operation**: nothing persists on disk; all state is in-memory and lost on reboot unless re-established.
- **Self-destruct**: after a message is delivered or forwarded, all copies of its data are destroyed (zeroized); no trace remains at sender, relay, or recipient.

### 3.3 Out of scope / non-goals

- No central server, no cloud relay, no message broker.
- No SIM/cellular signaling, no SMS, no carrier-grade messaging.
- No message history, no contact list persistence, no delivery receipts/logs stored.
- No support for "offline broadcast" beyond hold-and-forward of a directed message.
- Jamming evasion is best-effort: if no clean path exists, communication may fail rather than degrade through a jammed link.

## 4. Architecture (planned)

### 4.1 Transport

- **Bluetooth Classic (RFCOMM/ATT) and/or BLE (GATT)** with a custom GATT-based message channel.
- Nodes discover each other via BLE advertisement / discovery, then open a GATT connection.

### 4.2 Node independence and discovery

- Each machine runs the node software independently; there is no bootstrap dependency on other nodes.
- **Nearest-communication search**: each node periodically scans for other nodes. For each candidate, it evaluates link quality (stability metric). A node selects the nearest communicable node — i.e., the candidate with the best available link quality — for direct establishment of a two-way link.
- Any node can initiate or respond to such search; the result is a direct connection to the chosen node (or a chosen path toward it).

### 4.3 Link establishment and voice calls

- A **two-way link** is established when both sides successfully connect and negotiate the link (e.g., GATT connection + pairing/keys).
- Once a two-way link exists between two nodes, **either node can initiate a voice call to the other** through that link (audio exchange; e.g., Bluetooth Classic audio or BLE media transport, or a custom codec over the GATT channel).
- Voice calls are **ephemeral**: call sessions are in-memory only, never stored; no call history.

### 4.4 Routing policy

- **Shortest path first**: the routing decision minimizes the number of hops (edges) between sender and final recipient.
- **Signal-stability tie-break**: among paths with the same (minimal) hop count, prefer paths whose links have the highest aggregate stability.
- **Dynamic adaptation**: if a link becomes jammed/unstable, the system reroutes (e.g., recompute shortest path over currently clean/stable links, or select the nearest available node) rather than through a degraded link.
- **Self-destruct**: routing/handoff never causes retention of message data; the message is destroyed at the sender when handed off, and at the receiver after delivery.

### 4.5 Message lifecycle

```
compose (plaintext at sender) 
  -> E2E encrypt (sender + final recipient keys)
  -> [hold/forward] store encrypted blob at a node (or transmit directly)
  -> transmit over Bluetooth link (node A -> node B)
  -> on receipt by next hop: verify E2E, hand off (forward) to next hop or deliver to final recipient
  -> after handoff/delivery: destroy message data (zeroize); no retention
```

Steps:

1. **Compose**: endpoint creates message payload (plaintext) and adds E2E protection.
2. **Encrypt**: encrypt with the endpoint-pair keys (E2E). The ciphertext is the only form that may exist anywhere.
3. **Hold (optional)**: if the final recipient is unreachable, the encrypted message is placed in the node's in-memory pending store — encrypted only.
4. **Forward**: when a next hop (relay) is reachable, the holding node transfers the encrypted message (handoff) to the relay; the message leaves the hold of the previous node.
5. **Transmit**: the encrypted message is sent over a Bluetooth GATT link toward the next node / final recipient.
6. **Deliver**: the final recipient decrypts using its E2E key; after delivery, the message is destroyed (self-destruct). **No copy is retained** at sender, relay, or recipient.

## 5. Storage model (explicit)

- The only storable data is the **encrypted end-to-end message data** (ciphertext blobs) held temporarily while a message is pending (held) awaiting further communication.
- Storage is **in-memory / volatile** (no disk persistence), because only "end-to-end message data" is allowed to be stored, and there is no history.
- **No plaintext storage**: plaintext exists only transiently in the composing endpoint's memory during the compose→encrypt window; it is never written to persistent or shared storage.
- **No history**: the store holds no tables of messages, no logs, no routes, no contacts, no delivery receipts. A message is removed from the hold as soon as it is handed off or delivered.
- **Self-destruct enforcement**: on handoff or delivery, all buffers containing the message (plaintext or ciphertext) are zeroized/destroyed. The destroyed message leaves no trace in any node.

## 6. Security model

- **E2E encryption**: use a standard authenticated encryption (e.g., AES-GCM or ChaCha20-Poly1305) with keys established solely between the endpoint pair (via pairing + key derivation). Relay/holding nodes store and forward ciphertext only.
- **Forward secrecy / key hygiene**: prefer ephemeral per-message or ratchet-based keys so that compromising a relay later does not allow decryption of previously held messages (since old messages are discarded anyway, this is mainly hygiene for the key agreement).
- **Voice calls**: call signaling and media are carried over the established Bluetooth link; link-secured channels apply. Call sessions are not stored.
- **Threat model**:
  - Eavesdropper on Bluetooth link: sees ciphertext only.
  - Malicious relay: can see ciphertext in transit, cannot decrypt.
  - Node compromise: cannot recover endpoint-pair keys; cannot read stored ciphertext without the counterparty's cooperation.
- **No SIM dependency** means no carrier-level interception is assumed or required.

## 7. Deliverables / milestones (planning)

1. **M1 – BLE transport prototype**: node discovery + GATT messaging skeleton; no encryption yet.
2. **M2 – Pairing + link layer**: secure pairing, link keys.
3. **M3 – E2E encryption**: endpoint-pair key derivation, encrypt on send / decrypt on receive; verify relays cannot read payload.
4. **M4 – Hold-and-forward**: pending encrypted store at a node; forward when next hop available; message removed after handoff/delivery.
5. **M5 – No-history + self-destruct enforcement**: audit storage; ensure no history/metadata is written; only encrypted E2E message data is held; message data is zeroized on delivery/handoff.
6. **M6 – Node independence & nearest-node search**: each machine operates as an independent node; search selects the nearest communicable node by link quality.
7. **M7 – Voice calls**: after a successful two-way link, nodes can initiate/answer audio calls through that link; calls are ephemeral.
8. **M8 – Routing policy**: shortest-path selection with signal-stability tie-break; dynamic reroute around degraded links.
9. **M9 – Jamming detection & evasion**: detect jamming/interference; evade via channel/parameter changes or rerouting; communication proceeds over clean links when available.

Validation tests to cover: RX/TX, hold-and-forward, encrypted-at-rest, no-retention, self-destruct, voice call setup/teardown, nearest-node selection, shortest-path routing with stability tie-break, and jamming evasion.

## 8. Open decisions

- BLE vs. Bluetooth Classic vs. both (plan assumes BLE GATT as primary; Classic may be added for backward compatibility).
- Exact E2E scheme (prekeys vs. pairing-derived keys vs. ratchet).
- How the "next hop" toward the final recipient is chosen (explicit route request vs. broadcast request).
- Routing metric details: exact stability scoring (RSSI threshold vs. SNR-based), and whether hop count is the sole primary criterion.
- Voice call transport choice (Bluetooth Classic audio A2DP, BLE media transport, or custom codec over GATT).
- Jamming evasion mechanisms (frequency hopping, channel avoidance, connection parameter changes) and detection heuristics.
- Trigger conditions for hold (final recipient unreachable vs. next hop unreachable).
