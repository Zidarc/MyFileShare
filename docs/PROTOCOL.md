# Wire protocol, version 1

The contract between the laptop engine (Rust, `apps/desktop/src-tauri/engine`) and the phone engine (Kotlin,
`apps/android/core`). Test data both must reproduce: [`protocol-vectors.json`](protocol-vectors.json).

All integers are big-endian. `b64` means base64url without padding. JSON is UTF-8.

## 1. Pairing key

A pairing is one secret string, `key`:
- **QR key:** 16 random bytes as b64 (22 characters). Shown once, used once.
- **Permanent key:** 32 bytes as b64 (43 characters). Never shown and never sent: both sides work it out while pairing (section 7).

Everything below is derived from the bytes of that string:

| Name | Value | Used for |
|---|---|---|
| `room` | hex(SHA-256(`"room:" + key`)), 64 characters | Relay address |
| `lanId` | first 32 characters of hex(SHA-256(`"lan:" + key`)) | Saying which pairing a Wi-Fi connection is for |
| `probeKey` | SHA-256(`"probe:" + key`), 32 bytes | Finding the phone on the Wi-Fi without the relay |

## 2. Relay link

`wss://<hub>/ws?room=<room>&role=phone|laptop`

- One socket per role. A newer one with the same role replaces the older one, which is closed with code **4000**.
- The relay speaks only text: `{"type":"peer","online":true|false}`. A socket gets it when it joins, and again every time the
  other role joins or leaves. **Every `online: true` starts a new session** (section 4).
- Binary frames go to the other role unchanged. If it isn't there they are dropped.
- **Limits.** A pair may send `PAIR_MESSAGES_PER_DAY` messages (about 5 GB), which come back evenly over the day. With none left, both hear
  `online: false`, and `PAIR_REST_SECONDS` later `online: true` again if both are there. Whoever keeps sending in between is closed with
  code **1008**, a frame over 1 MiB with **1009**.
- Keepalive: the text `ping`, which the relay answers with `pong` without waking up. The laptop sends one every 60 s. The phone starts
  with 4 minutes and goes up to 15 while the connection survives that (radio use costs battery). Measured on 23 Dec 2026: the relay kept
  a silent connection open for 25 minutes.
- No `pong` within 10 s means the connection is dead, unless something else arrived in the meantime: on slow internet the answer waits
  behind the pieces of a file.

## 3. Wi-Fi link

The phone listens, the laptop dials.

- **TCP** port 47530 (any free port if that one is taken). The phone tells the laptop its port and addresses in `info`.
- **Knocking.** When the phone hears the laptop's `ips` or its own address changes, it sends a UDP packet (`MFS.`) to each of them, port
  47530. Nobody reads it. Some phones and routers swallow broadcasts, and with them the laptop's ARP question for the phone's hardware
  address; from this packet the laptop learns it anyway. Seen on 23 Dec 2026 with a vivo V2434: without it, the laptop never got through.
- Each frame is `length (4 bytes) + frame`, with the same frame bytes as on the relay. A length over 1 MiB closes the link.
- **Finding the phone without the relay.** The laptop broadcasts a UDP packet to port 47530; the phone answers the sender:
  - ask: `"MFS?" + nonce(16) + HMAC-SHA256(probeKey, "?" + nonce)[0..16]`
  - answer: `"MFS!" + port(2) + HMAC-SHA256(probeKey, "!" + nonce + port)[0..16]`
  - A packet whose code doesn't match any pairing gets no answer.

## 4. Session

Every link (each `online: true` on the relay, each TCP connection) starts with a **hello** from both sides:

`0x00 + JSON {"v":1, "n": b64(16 random bytes), "id": lanId}`. The `id` is only sent by the laptop, on a Wi-Fi link.

On Wi-Fi the laptop speaks first; the phone looks up `id` and answers with its own hello, or closes. A different `v` means one
app is too old: no session, tell the user.

**Keys**, fresh for every session:

`HKDF-SHA256(ikm = key, salt = phone's n + laptop's n, info = "mfs1", length = 68)` → `phoneToLaptop(32) + laptopToPhone(32) + tag(4)`

**Sealed frame:** `0x01 + tag(4) + AES-256-GCM(direction key, nonce = 0x00000000 + counter(8), plaintext)`, 16-byte GCM tag at the
end, no associated data. The counter starts at 0 in each direction and goes up by one per frame; it is not sent.

- **Never derive keys twice from the same two nonces.** Ignore a hello whose nonce was already combined with our current one: AES-GCM
  is broken as soon as a key and a counter repeat, and a relay that turned bad could replay an old hello to cause exactly that.
- A frame with another `tag` is left over from an older session: ignore it.
- A frame with the right `tag` that doesn't open: close the link.
- The session is **up** when the first sealed frame from the other side opens. Each side's first sealed message is `info`.

## 5. Messages

A sealed plaintext is either `0x00 + JSON` or a **chunk**: `0x01 + id(16) + offset(8) + data` (at most 256 KiB of data).
Ids are UUIDs: text in JSON, 16 raw bytes in a chunk. Unknown messages and fields are ignored.

| `t` | Fields | Meaning |
|---|---|---|
| `info` | `name`, `os`, `app`, `metered`, `port`?, `ips`? | Who I am. First message, and again when something changes. `port` only from the phone. `ips`: my IPv4 addresses on local networks. |
| `clip` | `id`, `text` | Automatic clipboard copy. Answer `done`. |
| `text` | `id`, `text` | Text or a link sent on purpose. Answer `done`. |
| `file` | `id`, `name`, `size`, `resume`?, `clip`?, `batch`?, `count`? | A file follows (section 6). `clip`: an automatic clipboard image, sent only over Wi-Fi. `batch` + `count`: files sent together. |
| `go` | `id`, `at` | Answer to a `file` with `resume`: continue from byte `at` |
| `ack` | `id`, `at` | `at` bytes are safely written |
| `done` | `id` | Have it, all of it |
| `stop` | `id`, `why` | Either side gives up on this item: `cancelled`, `no space`, `gone`, `changed`, `failed` |
| `want` | `id` | The receiver's user says: send this one now, even over mobile data. |
| `pair` | `pub` | Phone → laptop, only on a QR session: the user confirmed. `pub` is the phone's half of the key exchange. |
| `paired` | `pub` | Laptop → phone: the laptop's half. It has stored the new key. |
| `bye` | | This pairing was removed on my side; remove it on yours |
| `ping` / `pong` | | Is this link alive? (either link) |

Text is at most 200,000 characters.

## 6. Files

1. The sender sends `file`. For a file it has never offered before, chunks follow at once from offset 0. For any other (after a
   lost link or a restart) it sets `resume: true` and waits for `go`.
2. The receiver keeps what it has in a `.part` file. It writes a chunk only if its `offset` is exactly the next byte, ignores any
   other, and answers `ack` with the new total.
3. The sender picks the pace: on Wi-Fi 256 KiB chunks with at most **4 MiB** sent but not acked, on the relay 64 KiB chunks and
   **1 MiB**, over all files together. (The relay has no brakes of its own, and a clipboard copy must not queue behind a big file.)
4. When the last byte is written and the file is in its final place, the receiver answers `done`. An item it already has
   (it remembers finished ids) is answered with `done` right away.
5. When the best link changes (Wi-Fi appears, or goes away), unfinished files are offered again on the new link with `resume`.
   A file belongs to the link its latest `file` came on: chunks, `go` and `ack` for it on any other link are ignored.
6. `name` is never used as a path. The receiver keeps what is after the last `/` or `\`, drops invisible direction characters,
   replaces characters Windows forbids with `_`, avoids reserved names (`CON`, `NUL`...) and cuts it to 200 bytes. The exact rule
   is the `names` list in the test vectors. A file that exists is never overwritten: the new one becomes `name (2).ext`.
7. `stop` is followed by a `ping`, and only the `pong` proves that it was heard: the link may have died without anybody noticing. Until
   then the item is remembered. On the next link the sender says `stop` again at once. The receiver waits until the file is offered again and
   answers that with `stop`: said earlier, it could cross with the offer, and the file would look new.
8. Copies that travel by themselves (`clip`) are dropped after 10 minutes, and as soon as something newer is copied.

**Which link:** Wi-Fi if it is up, else the relay.

**Mobile data:** on the relay, if either side said `metered`, files over 25 MB wait until that changes or the user of either side
says "now" (the receiver's side tells the sender with `want`).

**Dead link:** an answer is due (`done`, `ack`, `go`, `pong`) and nothing at all has arrived for 10 s on Wi-Fi or 20 s on the
relay → close the link and use the other one. While receiving a file no answer is due, so after the same silence
send `ping` first; then one is.

## 7. Pairing

1. The laptop makes a QR key, connects to its room and shows `https://<hub>/pair#k=<QR key>`. The part after `#` is never sent
   to a server.
2. The phone opens the link, connects with that key, and shows the laptop's name from `info`. The user confirms.
3. The two agree on the permanent key with an ECDH key exchange on curve P-256. Each makes a throwaway key pair and sends the
   public half as b64 of the 65-byte uncompressed point: the phone in `pair`, the laptop in `paired`. Then both compute
   `b64(HKDF-SHA256(ikm = shared secret, salt = QR key, info = "mfs1 pair", length = 32))`.
   So a QR code that leaks later (a photo, the browser history) is useless, even to someone who recorded the pairing.
4. The laptop stores the permanent key before it answers, and connects with it too. The phone stores it and switches over. When
   the new session is up, the laptop forgets the QR key. A code pairs one phone, is replaced after 10 minutes, and stops working when
   the window is closed. While a phone is paired there is no code.
