# Protocol

Wire format and messages between the Android app and the Windows host. Host and app can be implemented from this document alone. Background and reasons are in [ARCHITECTURE.md](ARCHITECTURE.md).

| Version | Status |
| --- | --- |
| 1 | Draft for v0.1.0. May change until v1.0.0, then frozen for 1.x |

---

## Conventions

- Integers are unsigned and big endian unless stated otherwise.
- `fp` is the SHA-256 hash of a certificate in DER encoding, 32 bytes.
- `||` is byte concatenation. Strings inside hashes are ASCII without terminator.
- JSON keys are `snake_case`. Binary values inside JSON are base64 with padding.
- Receivers ignore unknown JSON fields. Senders never rely on a field being understood unless the module version guarantees it.

---

## Overview

| Channel | Transport | Port (default) | Used for |
| --- | --- | --- | --- |
| Control | TLS 1.3 over TCP | 47820/tcp | Hello, pairing, session, buttons, keys, settings, module messages |
| Bulk | TLS 1.3 over TCP, second connection | 47820/tcp | Thumbnails, files (from v0.2.0) |
| Motion | UDP, ChaCha20-Poly1305 | 47820/udp | Pointer motion and scroll |

Both TCP connections use the same port; the first message decides the channel. One TCP and one UDP port keep the firewall rule simple. Ports are configurable on the host and announced via mDNS.

A connection goes through these steps:

```mermaid
sequenceDiagram
    participant A as App
    participant H as Host

    A->>H: TLS 1.3 handshake, app certificate only if paired
    A->>H: core.hello
    H-->>A: core.welcome (paired: true or false)
    opt not paired
        A->>H: pair.* (see Pairing)
    end
    A->>H: session.start
    H-->>A: session.started (session id, UDP key)
    A->>H: UDP motion packets
    A->>H: pointer.*, keyboard.*, module messages
```

---

## Discovery

The host announces itself via mDNS (DNS-SD).

| Field | Value |
| --- | --- |
| Service type | `_remotecontrol._tcp.local.` |
| Instance name | Windows computer name |
| SRV port | TCP port |
| TXT `v` | Protocol version, `1` |
| TXT `id` | Host `fp`, lowercase hex |
| TXT `udp` | UDP port |

A paired app looks for the instance whose `id` matches the pinned host `fp`, so a changed IP address needs no user action. The `id` in TXT only helps finding the host; trust always comes from the TLS handshake.

---

## TLS

- TLS 1.3 only. Older versions are rejected.
- The host is the server, the app the client. The host always presents its certificate. The app presents its certificate once it is paired with this host; for pairing it connects without one and sends it in `pair.start`.
- Certificates are self signed, ECDSA P-256, valid for 100 years. They are created on first start and never rotated, so the pairing survives updates.
- Neither side validates a chain. Each side computes the peer `fp` and compares it with the pinned value. The host loads pinned app certificates as trust anchors, so an unknown app certificate fails the handshake. The app then connects without a certificate and gets `paired: false`.
- A connection without a pinned app certificate is allowed only for `core.*` and `pair.*` messages.
- `TCP_NODELAY` is set on both sides.

---

## Framing

Every TCP message is one frame.

| Field | Size | Content |
| --- | --- | --- |
| `length` | 4 | Number of bytes that follow (type and payload) |
| `type` | 1 | `0x01` JSON, `0x02` binary |
| `payload` | `length - 1` | See below |

| Frame type | Payload |
| --- | --- |
| `0x01` JSON | One UTF-8 JSON object, see [Messages](#messages) |
| `0x02` binary | `header_length` (2 bytes), JSON object of that length, then raw bytes up to the end of the frame |

| Channel | Max frame size |
| --- | --- |
| Control | 64 KiB |
| Bulk | 16 MiB |

A larger frame closes the connection. Frames with an unknown type are skipped.

---

## Messages

```json
{"type": "pointer.button", "id": 12, "data": {"button": "left", "action": "click", "after": 4711}}
```

| Field | Required | Content |
| --- | --- | --- |
| `type` | yes | `<namespace>.<name>` |
| `id` | no | Request id, unique per connection and direction. Set when a reply is expected. |
| `re` | no | In a reply: the `id` of the request |
| `data` | no | Message content, an object |

- Every namespace belongs to one module or to the core protocol. Modules never send messages in another namespace.
- A message with an unknown type is ignored. If it has an `id`, the receiver replies with `core.error` code `unknown_type`, so the sender does not wait.
- Replies carry `re` and arrive in any order relative to other messages.

### Namespaces in version 1

| Namespace | Owner | Since |
| --- | --- | --- |
| `core` | Protocol | 1 |
| `pair` | Protocol | 1 |
| `session` | Protocol | 1 |
| `pointer` | Input path | 1 |
| `keyboard` | Module `keyboard` | 1 |

Planned: `monitors` (v0.2.0), `commands` (v0.3.0), `clipboard`, `notifications` (v0.4.0), `files` (v0.5.0), `media`, `phone` (v0.6.0). Each gets its own section here when it is built.

---

## Core

### Hello and capabilities

The client sends `core.hello` as the first message on every connection. The host answers with `core.welcome` or `core.error` and closes.

`core.hello` (app → host)

| Field | Content |
| --- | --- |
| `protocol` | Protocol version, `1` |
| `channel` | `control` or `bulk` |
| `session_id` | Bulk only: the session this connection belongs to |
| `device` | `{"name": "Pixel 8", "platform": "android", "app_version": "0.1.0"}` |
| `modules` | Supported modules with their highest version, e.g. `{"keyboard": 1}` |

`core.welcome` (host → app)

| Field | Content |
| --- | --- |
| `protocol` | Protocol version, `1` |
| `paired` | `true` if the app presented a pinned certificate |
| `host` | `{"name": "DESKTOP-1", "host_version": "0.1.0"}` |
| `modules` | Same format as in `core.hello` |

A module is active when both sides list it. Both use the lower of the two versions; a module section states which older versions a side must still support. The app hides features of inactive modules.

A different `protocol` value is answered with `core.error` code `version_unsupported` and the connection is closed. The app then asks the user to update the older side.

### Keepalive

A side that has sent nothing for 5 s sends `core.ping`; the peer answers `core.pong`. A side that has received nothing for 15 s closes the connection. Both messages have no `data`.

### Errors

`core.error`: `{"code": "...", "message": "..."}`, with `re` when it answers a request. `message` is for logs only.

| Code | Meaning |
| --- | --- |
| `version_unsupported` | Protocol version not supported, connection closes |
| `not_paired` | Message requires a paired device |
| `unknown_type` | Message type not supported |
| `invalid_message` | Malformed frame, JSON or field |
| `pairing_busy` | Another pairing is in progress |
| `pairing_rate_limited` | Too many failed attempts, try later |
| `pairing_failed` | Codes did not match, cancelled or timed out |
| `no_session` | Session message without an active session |
| `internal` | Unexpected error on the receiver |

### Closing

`core.bye` with `{"reason": "..."}` before an orderly close, for example when the host quits or the user revoked the device. `reason` values: `shutdown`, `revoked`, `replaced` (a newer connection from the same device took over).

---

## Pairing

Pairing runs once per phone and PC on a control connection with `paired: false`. The user compares a 6 digit code shown on both screens and confirms on both. The code is derived from both certificates and from nonces committed in a fixed order, so a device in the middle cannot make both codes match except by guessing (1 in a million per attempt), and it cannot test codes offline.

```mermaid
sequenceDiagram
    participant A as App
    participant H as Host
    participant U as User

    A->>H: pair.start (device name)
    H-->>A: pair.commit (C = hash of nh)
    A->>H: pair.nonce (na)
    H-->>A: pair.reveal (nh)
    Note over A,H: both compute the code
    H->>U: tray window shows code
    A->>U: app shows code
    U->>H: confirm on PC
    U->>A: confirm on phone
    A->>H: pair.confirm
    H-->>A: pair.done
    Note over A,H: both pin the peer fp
```

| Step | Message | Content |
| --- | --- | --- |
| 1 | `pair.start` (app → host) | `{"name": "Pixel 8", "cert": app certificate in DER}` |
| 2 | `pair.commit` (host → app) | `{"commit": C}`, `nh` is 32 random bytes |
| 3 | `pair.nonce` (app → host) | `{"nonce": na}`, `na` is 32 random bytes |
| 4 | `pair.reveal` (host → app) | `{"nonce": nh}` |
| 5 | `pair.confirm` (app → host) | After the user confirmed on the phone |
| 6 | `pair.done` (host → app) | After both confirmations; the connection is now paired |

```
fp_h   host fp from the TLS handshake, fp_a fp of the cert in pair.start
C      = SHA-256("rc-pair-commit-v1" || fp_h || fp_a || nh)
digest = SHA-256("rc-pair-code-v1" || fp_h || fp_a || nh || na)
code   = (first 4 bytes of digest as integer) mod 1000000, shown with 6 digits
```

- The app checks `C` after step 4 and cancels on mismatch.
- The host sends `pair.reveal` only after it received `na`. The app sends `na` only after it received `C`.
- Either side cancels with `pair.cancel` (`{"reason": "rejected" | "mismatch" | "timeout"}`). The user rejecting on either screen sends `rejected`.
- The attempt times out 60 s after `pair.start`.
- The host runs one pairing at a time (`pairing_busy`). After 3 failed attempts within 10 minutes it refuses pairing for 5 minutes (`pairing_rate_limited`). A connection closed during pairing counts as failed.
- After `pair.done` both sides store the peer `fp` and name. The connection continues with `session.start`; later connections present the app certificate.

`pair.remove` (app → host, no `data`): the user removed the host in the app; the host deletes the pin. The host revokes a device from the tray by deleting the pin and sending `core.bye` with `revoked`.

---

## Session

A session ties the UDP channel and the bulk connection to a paired control connection.

`session.start` (app → host, request): no `data`. Reply `session.started`:

| Field | Content |
| --- | --- |
| `session_id` | Random 32 bit integer, not 0 |
| `key` | 32 random bytes, ChaCha20-Poly1305 key for UDP |
| `udp_port` | UDP port of the host |

- The session ends when the control connection closes. Its key and id are discarded at once.
- The host releases all buttons and keys that were pressed in the session.
- A new control connection from the same device replaces the old one (`core.bye` `replaced`).
- `session.rekey` (app → host, request) returns a new `session.started`. The app sends it before its sequence number reaches 2^32 − 1. The host accepts packets with the old id for 1 s after the reply.

---

## Motion over UDP

One packet per touch frame, sent only while fingers move. Fixed size: 52 bytes.

| Offset | Size | Field | Content |
| --- | --- | --- | --- |
| 0 | 1 | `version` | `1` |
| 1 | 1 | `kind` | `1` motion |
| 2 | 2 | `flags` | `0`, reserved |
| 4 | 4 | `session_id` | From `session.started` |
| 8 | 4 | `seq` | Starts at 1 per session, +1 per packet |
| 12 | 24 | ciphertext | Encrypted payload |
| 36 | 16 | `tag` | Poly1305 tag |

Bytes 0 to 11 are the header. It stays readable and is authenticated as associated data.

Payload before encryption:

| Offset | Size | Field | Content |
| --- | --- | --- | --- |
| 0 | 8 | `time_us` | App monotonic clock, microseconds |
| 8 | 4 | `x` | Total horizontal motion since session start, signed, 1/256 dp |
| 12 | 4 | `y` | Total vertical motion, same unit |
| 16 | 4 | `scroll_x` | Total horizontal scroll, same unit |
| 20 | 4 | `scroll_y` | Total vertical scroll, same unit |

- Values are running totals, not deltas. The host applies the difference to the last applied packet (with 32 bit wrapping arithmetic). A lost packet therefore loses no motion; the next packet contains it.
- dp (density independent pixels) makes the speed independent of the phone's screen density. Totals start at 0 with every session.
- Positive `y` and `scroll_y` mean down. The host applies the scroll direction setting.

### Encryption

```
key    = key from session.started
nonce  = direction (4 bytes) || 0x00000000 || seq (4 bytes)
         direction 1 = app to host, 2 = host to app
aad    = header, bytes 0 to 11
```

ChaCha20-Poly1305 (RFC 8439). The nonce never repeats for a key, because `seq` only grows and every session has its own key.

### Host checks, in this order

1. Size is 52 bytes, `version` is 1, `kind` is known. Otherwise drop.
2. `session_id` belongs to an active session. Otherwise drop.
3. `seq` is greater than the last applied `seq`. Otherwise drop (replay or late).
4. Tag is valid. Otherwise drop.
5. Apply. Store `seq` and totals.

Dropped packets are only counted, never answered.

---

## Pointer

Namespace `pointer`, part of the input path and always active.

### Buttons

`pointer.button` (app → host)

| Field | Content |
| --- | --- |
| `button` | `left`, `right`, `middle` |
| `action` | `down`, `up`, `click` (down and up) |
| `after` | `seq` of the last motion packet sent before this message, `0` if none |

The host applies the button only after the packet `after` has been applied, so a click never lands at an old position. If that packet does not arrive within 50 ms, the host applies the button anyway.

### Settings

Settings live on the host. The app reads and changes them.

| Message | Direction | Content |
| --- | --- | --- |
| `pointer.get_settings` | app → host, request | No `data` |
| `pointer.set_settings` | app → host, request | Changed fields only |
| `pointer.settings` | host → app | All fields. Reply to both requests, and sent unasked when settings change on the PC |

| Field | Type | Default | Range |
| --- | --- | --- | --- |
| `sensitivity` | number | 1.0 | 0.1 to 5.0 |
| `acceleration` | number | 1.0 | 0.0 to 3.0, 0 is linear |
| `scroll_speed` | number | 1.0 | 0.1 to 5.0 |
| `natural_scroll` | boolean | true | |
| `jitter_buffer_ms` | integer | 0 (one frame) | 0 to 16 |

Values outside the range are answered with `core.error` `invalid_message`; no field is changed.

---

## Keyboard

Namespace `keyboard`, module version 1.

Keys are named by the `code` values of the [W3C UI Events KeyboardEvent code](https://www.w3.org/TR/uievents-code/) specification, for example `KeyA`, `Digit1`, `Enter`, `ArrowLeft`, `F5`, `ControlLeft`, `MetaLeft`. They describe the key position on a US layout; the host maps them to Windows scan codes. Unknown codes are answered with `core.error` `invalid_message`.

| Message | Content | Use |
| --- | --- | --- |
| `keyboard.key` | `{"code": "Enter", "action": "press"}`, `action` is `down`, `up` or `press` | Single keys, held keys |
| `keyboard.combo` | `{"codes": ["ControlLeft", "KeyC"]}` | Presses in order, releases in reverse order, as one unit |
| `keyboard.text` | `{"text": "Hallo"}`, up to 4096 characters | Text, independent of the PC keyboard layout |

- `keyboard.text` is typed as Unicode input, so umlauts and emoji work on every layout. Shortcuts need `keyboard.combo` instead, because Unicode input does not trigger them.
- Sticky modifiers in the app are sent as one `keyboard.combo`, so a lost connection cannot leave a modifier pressed.
- Keys pressed with `down` are released when the session ends.

---

## Bulk connection

From v0.2.0. A second TLS connection from the app with `core.hello` `channel: "bulk"` and the `session_id` of its control connection. The host rejects it with `no_session` if the session does not exist. Binary frames carry the module message in the JSON header (`type`, `id`, `data`) and the raw content after it. Large transfers never share a connection with control messages, so they cannot delay a click.

---

## Test vectors

Both implementations test against these values.

Pairing, with `fp_h` = 32 × `0x11`, `fp_a` = 32 × `0x22`, `nh` = 32 × `0x33`, `na` = 32 × `0x44`:

| Value | Result |
| --- | --- |
| `C` | `1da5f7d7d5aae7bc771a13efbfc20418e732cffb83924df4dd3212a52409bbbd` |
| `digest` | `46bc8c32c958cec2974c1e7b1220bde84e160b729a5fad30a78daac11062213f` |
| `code` | `761778` |

Motion packet, with `key` = bytes `0x00` to `0x1f`, `session_id` = `0x01020304`, `seq` = 1, direction app to host, `time_us` = 1000000, `x` = 2560 (10 dp), `y` = −1280 (−5 dp), scroll 0:

```
010100000102030400000001e10ae50fffdb354439cfa96c5b1f73133fad60bc6cb02f37d03d972d61beb468f6e59d4ab6350dd8
```

---

## Adding a module

1. Pick a namespace and add a section to this document with all messages and the module version.
2. List the module in `core.hello` and `core.welcome` on the sides that support it.
3. Raise the module version for incompatible changes and state which older versions must still be supported.

The protocol version only changes for incompatible changes to framing, TLS, pairing, session or the UDP packet.
