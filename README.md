<p align="center">
  <img src="docs/logo.svg" alt="WaMC logo" width="160">
</p>

<h1 align="center">WaMC 1.1.0</h1>

<p align="center">
  <a href="https://github.com/yuhatine/WaMC/actions/workflows/ci.yml"><img src="https://github.com/yuhatine/WaMC/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/yuhatine/WaMC/releases"><img src="https://img.shields.io/github/v/release/yuhatine/WaMC" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue.svg" alt="License"></a>
</p>

**Webhook / REST / WebSocket server** untuk bridge **WhatsApp ⇄ Minecraft**.

WaMC tidak lagi menyambung ke WhatsApp sendiri. Plugin ini hanya **menyajikan tiga
transport** (HTTP webhook, REST, WebSocket) di satu port, lalu proses Baileys (Node.js)
yang menghubunginya. Kenapa begitu?

> Versi 1.0.0 memuat library WhatsApp di dalam JVM plugin (jaWa) — berat, sering tidak
> sinkron dengan protokol WhatsApp, dan makan CPU/heap server. Di 1.0.1 plugin hanya
> mengirim JSON lewat socket: **±185 KB**, tanpa dependency berat, tanpa thread pool,
> tanpa kriptografi.

<p align="center">
  <img src="docs/architecture.svg" alt="Arsitektur WaMC: WhatsApp ⇄ Baileys (Node.js) ⇄ WaMC (:8891) ⇄ Minecraft" width="980">
</p>


---

## 1. Instalasi

```bash
./build.sh                 # = mvn package, hasilkan target/WaMC-1.0.1.jar
cp target/WaMC-1.0.1.jar /path-server/plugins/
```

Kebutuhan: Paper/Purpur/Pufferfish **1.20.3 – 26.4**, Java **21+**, dan proses Baileys
yang bisa mencapai `host:port` server (lihat §6).

Setelah start pertama:

```
plugins/WaMC/
├── config.yml      # seluruh konfigurasi
├── auth.secret     # token API (satu baris, permission 600)
└── logo.png        # logo yang dipakai di chat (boleh diganti)
```

Token tampil di `/wamc token`. Jangan share file `auth.secret` — token = akses penuh ke
API.

---

## 2. Auth (wajib untuk semua endpoint)

Semua request **kecuali** `/health`, `/pack.zip` dan `/` harus membawa token:

| Cara | Contoh |
| --- | --- |
| Header (disarankan) | `Authorization: Bearer <token>` |
| Header alternatif | `X-WaMC-Token: <token>` |
| Query string (jika `allow-query-token: true`) | `?token=<token>` |

Token di-generate otomatis ke `auth.secret` saat pertama start. Ubah dengan:

- edit `auth.secret` manual (satu baris token), lalu `/wamc reload`, atau
- `/wamc token regenerate`.

Perbandingan token **constant-time**, jadi tidak bisa ditebak lewat timing.

> **Sejak 1.1.0: `auth.allow-query-token` default `false`.** Token lewat URL
> (`?token=...`) bisa bocor lewat *browser history*, log nginx/proxy, dan header
> `Referer`, jadi kini ditolak kecuali kamu menyalakannya sendiri. Aktifkan hanya bila
> klienmu tidak bisa mengirim header (mis. WebSocket dari browser):
>
> ```yaml
> auth:
>   allow-query-token: true
> ```
>
> Node.js (`ws`/`WebSocket`), Python, dan curl bisa langsung pakai header — bot di
> `bot/` sudah memakai `X-WaMC-Token`, jadi tidak perlu diubah.

---

## 3. Endpoint

| Method | Path | Auth | Fungsi |
| --- | --- | --- | --- |
| GET | `/` | ✗ | **Halaman dokumentasi** di browser (JSON index untuk `Accept: application/json`) |
| GET | `/docs` | ✗ | Halaman dokumentasi (selalu HTML) |
| GET | `/health` | ✗ | `{"ok":true,...}` |
| GET | `/pack.zip` | ✗ | Resource pack logo |
| GET | `/logo.png` | ✗ | Logo yang dipakai di chat |
| POST | `/webhook` | ✓ | Pesan WhatsApp → Minecraft |
| POST | `/api/v1/webhook` | ✓ | alias |
| POST | `/api/v1/message` | ✓ | alias (gaya REST) |
| POST | `/api/v1/broadcast` | ✓ | Kirim pengumuman ke chat Minecraft |
| GET | `/api/v1/status` | ✓ | Status server & endpoint |
| GET | `/api/v1/players` | ✓ | Daftar pemain online |
| GET | `/api/v1/events?limit=25` | ✓ | 10–200 event terakhir |
| GET | `/ws` | ✓ | WebSocket (perlu `Upgrade: websocket`) |

### 3.0 Halaman dokumentasi (`/`)

Buka `http://host:8891/` di **browser** → halaman dokumentasi lengkap dengan UI bergaya
Minecraft Java (font Minecraft dari CDN, panel kotak, tombol), panel status live, dan
contoh implementasi klien (Baileys, Browser/JS, cURL, Python) lengkap dengan tombol salin.

- Browser (header `Accept: text/html`) → HTML. Client API (`Accept: application/json`
  atau `?format=json`) → JSON index.
- Panel status menyimpan token di `localStorage` browser kamu, lalu memanggil
  `/api/v1/status`, `/api/v1/players`, dan `/api/v1/events` secara live.
- Halaman ini dihasilkan oleh plugin sendiri (`src/main/resources/web/docs.html`) —
  tidak butuh internet selain font Minecraft.

### 3.1 Pesan WhatsApp → Minecraft (`POST /webhook`)

Body JSON (field lain juga diterima sebagai alias: `from`, `text`, `chat`, `groupName`, …):

```json
{
  "sender": "628123456789",
  "senderName": "Budi",
  "chatId": "120363000000000000@g.us",
  "chatName": "Ingame Chat",
  "isGroup": true,
  "message": "halo semua",
  "type": "text",
  "timestamp": 1797497935
}
```

Format `isGroup`/`chatName` menentukan template yang dipakai (`wa-to-mc.chat` atau
`wa-to-mc.group-chat`). Bisa juga form-encoded (`application/x-www-form-urlencoded`) atau
query string. Balasan: `{"ok":true,"delivered":3,"group":true}`.

### 3.2 Event Minecraft → WhatsApp (stream `/ws`)

Setiap event di-POST ke WebSocket sebagai JSON, contoh:

```json
{"type":"chat","id":1,"time":1797497935000,"server":"Paper",
 "data":{"player":"Steve","uuid":"...","world":"minecraft:overworld",
         "message":"halo","formatted":"*Steve*: halo"}}
```

Tipe event:

| `type` | Kapan | Data |
| --- | --- | --- |
| `server_start` | server menyala | `players`, `version`, `port` |
| `server_stop` | server dimatikan | `players`, `reason`, `uptime` |
| `chat` | pemain chat | `player`, `uuid`, `world`, `message`, `formatted` |
| `player_join` | pemain masuk | `player`, `uuid`, `world`, `first_time`, `formatted` |
| `player_quit` | pemain keluar | `player`, `uuid`, `world`, `formatted` |
| `advancement` | dapat advancement | `player`, `advancement`, `advancement_key`, `formatted` |
| `player_death` | pemain mati | `player`, `message`, `cause`, `killer`, `formatted` |

`formatted` = hasil render `mc-to-wa.*` di config (siap dikirim apa adanya ke WhatsApp).
`server_start`/`server_stop`/`player_join`/`player_quit`/`advancement`/`player_death` tidak dikirim bila
`mc-to-wa.enabled: false`.

Pesan masuk dari client WS:

```json
{"type":"ping"}
{"type":"message","sender":"62811","senderName":"Budi","message":"tes"}
```

Server menjawab `{"type":"pong","time":...}` atau `{"ok":true,"delivered":1,...}`.
Rekomendasi kirim event WS dengan `X-WaMC-Token` di header upgrade.

### 3.3 Kirim ke Minecraft via REST

```bash
curl -X POST http://host:8891/api/v1/broadcast \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"message":"<red>Server restart</red> dalam 5 menit"}'
```

---

## 4. Format chat

### 4.1 `mc-to-wa` (WhatsApp)

Format di `config.yml`, placeholder tersedia:

`{player}` `{uuid}` `{world}` `{server}` `{time}` `{online}` `{message}` `{advancement}` `{cause}` `{killer}`

```yaml
mc-to-wa:
  chat: "*{player}*: {message}"
  join: "*{player}* bergabung ke server"
  quit: "*{player}* keluar dari server"
  first-join: "*{player}* baru pertama kali bermain di server"
  advancement: "*{player}* mendapatkan advancement *{advancement}*"
  death: "*{player}* mati: {message} ({cause})"
  server-start: "Server *{server}* menyala"
  server-stop: "Server *{server}* dimatikan"
```

Selain WebSocket, semua event juga bisa di-POST ke `mc-to-wa.webhook-url` (opsional) —
bila kamu lebih suka webhook daripada WS.

### 4.2 `wa-to-mc` (chat Minecraft)

```yaml
wa-to-mc:
  chat: "&f{sender}&7: &f{message}"
  group-chat: "&7[{chat}] &f{sender}&7: &f{message}"
```

Empat sintaks formatting bisa dicampur dalam satu template:

| Sintaks | Contoh | Dukungan |
| --- | --- | --- |
| MiniMessage | `<green>`, `<bold>`, `<#RRGGBB>` | ✓ |
| Legacy | `&a`, `&l`, `§c` | ✓ |
| Hex tradisional | `&#FFAA00` | ✓ |
| Hex tradisional panjang | `&x&F&F&A&A&0&0` | ✓ |
| **PlaceholderAPI** | `%player_name%`, `%server_online%`, `%vault_eco_balance%` | ✓ (per pemain) |

Contoh satu template, empat sintaks:

```yaml
wa-to-mc:
  chat: "<gray>{sender}</gray> <#FFAA00>{message}</#FFAA00> &a&l&ohalo"
```

**Pesan yang masuk selalu di-escape**, jadi pemain/sender tidak bisa menyuntik tag MiniMessage.

#### PlaceholderAPI (opsional)

Kalau plugin PlaceholderAPI terpasang, format `wa-to-mc` bisa memakai placeholder PAPI:

```yaml
wa-to-mc:
  placeholderapi: true          # matikan bila tidak dipakai
  chat: "<gray>{sender}</gray> <#FFAA00>{message}</#FFAA00>  %player_name%"
```

- Ekspansi dilakukan **per pemain** di main thread, jadi `%player_name%` berbeda tiap pemain.
- Urutan ekspansi: legacy/hex → PAPI → substitusi `{message}`. Pesan WhatsApp
  **tidak pernah** ikut diekspansi — aman dari abuse `%...%`.
- Tidak perlu menambah dependency: deteksi dan pemanggilan PAPI dilakukan via refleksi,
  jadi plugin tetap jalan walau PlaceholderAPI tidak ada.
- Statusnya terlihat di `/api/v1/status` (`placeholderapi`) dan `/wamc status`.

### 4.3 Prefix logo WhatsApp (mutlak, tidak bisa diubah)

Setiap pesan yang masuk selalu diprefix:

```
&7[<logo>&7] pesan...
```

Prefix ini **dihardcode** — tidak ada key di config untuk menggantinya, dan konten pesan
tidak pernah menyentuhnya.

Karena chat Minecraft tidak bisa menampilkan gambar, logo PNG hanya bisa tampil sebagai
**bitmap font glyph** yang dikirim lewat resource pack (ini cara resmi Minecraft):
plugin membangun pack dari `logo.png` (diekstrak dari jar saat pertama start — boleh
diganti file-nya), menyajikannya di `/pack.zip`, dan mengirimkannya ke pemain saat join.

- `server.public-host` harus diisi supaya pemain bisa mengunduh pack.
- Pemain yang menerima pack melihat **logo asli**; yang menolak/ gagal memakai
  fallback teks `[WA]` (`logo.fallback-text`).
- Status pack per pemain bisa dilihat di `logo.log-pack-status: true`.

---

## 5. Konfigurasi

Semua key ada di `config.yml` lengkap dengan komentar. Ringkasan:

| Bagian | Key penting |
| --- | --- |
| `server` | `bind`, `port`, `max-connections`, `max-ws-clients`, `public-host`, `rate-limit.requests`, `rate-limit.window-seconds` |
| `docs` | `enabled` (halaman dokumentasi HTML di `/` dan `/docs`) |
| `auth` | `allow-query-token` |
| `mc-to-wa` | `enabled`, `webhook-url`, `chat`, `join`, `quit`, `first-join`, `advancement`, `death`, `server-start`, `server-stop` |
| `wa-to-mc` | `enabled`, `chat`, `group-chat`, `keep-newlines`, `max-length`, `broadcast-console` |
| `logo` | `enabled`, `resource-pack`, `fallback-text`, `prompt`, `pack-format`, `supported-min/max`, `url` |
| `events` | `log-size` |
| `messages` | `prefix` |

> `/wamc reload` membaca ulang `config.yml`, file token, URL webhook, dan membangun ulang
> resource pack. Perubahan `server.bind` / `server.port` butuh restart server.

---

## 6. Klien Baileys siap pakai (`bot/`)

Di folder ini sudah ada bot klien lengkap (Baileys 7.2.3, Node.js ESM) yang sudah
diuji langsung ke server ini:

```bash
cd bot
npm install
cp config.example.json config.json     # isi token + nomor + target grup
npm test                              # tes koneksi ke WaMC
npm start
```

**Multi-connections:** isi `wamc.connections` (array) untuk menghubungkan bot ke **lebih
dari satu** server WaMC, dan atur prefix penanda server dengan `wamc.labelFormat`
(default `[{}] `, placeholder `{name}` `{host}` `{port}`). Pesan yang masuk ke WhatsApp
lalu terlihat seperti `[Survival] *Steve*: halo`. Contoh lengkap di
`bot/config.multi.example.json`.

Isi penting di `config.json`: `wamc.host/port/secure/token`, `whatsapp.pairing.phone`,
dan `relay.mcToWa.target` (JID grup). Lihat `bot/README.md` untuk lengkapnya —
termasuk konfigurasi nginx untuk WebSocket.

## 6.1 Integrasi Baileys manual (contoh Node.js)

```js
const WebSocket = require('ws');

const HOST = process.env.WAMC_HOST || '127.0.0.1';
const PORT = process.env.WAMC_PORT || 8891;
const TOKEN = process.env.WAMC_TOKEN; // isi dari plugins/WaMC/auth.secret

const ws = new WebSocket(`ws://${HOST}:${PORT}/ws`, {
  headers: { 'X-WaMC-Token': TOKEN },
});

ws.on('message', (raw) => {
  const event = JSON.parse(raw.toString());
  if (event.type === 'ping') return;

  // event.minecraft -> WhatsApp
  if (event.data.formatted) {
    console.log('[WA] kirim:', event.data.formatted);
    // waBot.sendMessage(groupId, event.data.formatted);
  }
});

// pesan WhatsApp -> Minecraft
async function sendToMinecraft({ sender, senderName, chatId, chatName, isGroup, message }) {
  await fetch(`http://${HOST}:${PORT}/webhook`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
    body: JSON.stringify({ sender, senderName, chatId, chatName, isGroup, message, type: 'text' }),
  });
}
```

Pakai versi Baileys apa pun yang kamu inginkan (`baileys@7.x` atau `@whiskeysockets/baileys`)
— plugin ini tidak peduli, karena protokol WhatsApp sepenuhnya ada di sisi Node.

---

## 7. Commands

| Command | Izin | Fungsi |
| --- | --- | --- |
| `/wamc` / `/wamc status` | `wamc.admin` | Port, status HTTP/WS, clients, players, events |
| `/wamc reload` | `wamc.admin` | Muat ulang `config.yml` + token + resource pack |
| `/wamc token` | `wamc.admin` | Tampilkan token API |
| `/wamc token regenerate` | `wamc.admin` | Buat token baru |
| `/wamc test <teks>` | `wamc.admin` | Simulasi pesan WhatsApp masuk |

---

## 7.1 Menyalakan / mematikan arah bridge

Keduanya bisa diubah kapan saja di `config.yml`, lalu jalankan `/wamc reload` —
tanpa restart server:

```yaml
mc-to-wa:
  enabled: false    # hentikan event chat/join/advancement/death/start/stop ke WhatsApp
                    # (termasuk webhook keluar, mc-to-wa.webhook-url ikut nonaktif)

wa-to-mc:
  enabled: false    # hentikan pesan WhatsApp masuk ke chat Minecraft
                    # dan endpoint /api/v1/broadcast
```

Status live tampil di panel dokumentasi (`/`) dan di `GET /api/v1/status`.

## 8. Troubleshooting

| Gejala | Solusi |
| --- | --- |
| `401 Unauthorized` | Token tidak cocok. Cek `auth.secret`, atau `/wamc token` |
| `404` | Path salah — daftar ada di `GET /` |
| `429 Too Many Requests` | Terlalu banyak request dari IP itu (240/10 detik) |
| Port `8891` tidak bisa dibuka | Ubah `server.bind`/`port`, cek firewall, restart server |
| Pemain tidak melihat logo | Isi `server.public-host`; cek log `logo.log-pack-status`; fallback `[WA]` berarti pack tidak dimuat |
| Pesan tidak sampai ke Minecraft | Cek `wa-to-mc.enabled`, dan balasan `delivered` dari `/webhook` |
| Event tidak sampai ke Baileys | Cek `GET /api/v1/status` (`ws_clients`), koneksi WS, dan `mc-to-wa.enabled` |
| Pesan mati/advancement tidak muncul | Baca `GET /api/v1/events` untuk memastikan event memang diproduksi |
| `server.bind/port` berubah tapi tetap lama | Restart server (perubahan listener butuh start ulang) |

---

## 9. Catatan arsitektur & kinerja

- **Tanpa library WhatsApp.** Tidak ada proses tambahan, tidak ada handshake/Noise,
  tidak ada kriptografi. Yang dilakukan plugin hanyalah parse HTTP, tulis JSON, dan
  mem-broadcast komponen Minecraft.
- **Tanpa thread pool.** Satu thread acceptor + **virtual thread per koneksi**
  (Java 21) — 100 koneksi idle hampir tidak berbiaya. Pembatas ditangani dengan
  `max-connections` dan `max-ws-clients`.
- **Antrean terbatas.** Setiap client WS punya antrean maksimal 256 pesan: klien yang
  lambat akan dibuang eventnya (bukan memblokir server). Webhook keluar juga
  bounded-queue di thread daemon sendiri.
- **Pesan tidak pernah di-blok.** Semua jalur WA→MC dan MC→WS/Webhook non-blocking
  (off-main-thread untuk jaringan, schedule ke main thread hanya untuk kirim chat).
- `gson` diambil dari classpath server (provided), tidak di-bundle.
- Resource pack dilayani dari memori (±1 KB) — tidak ada file sisa di disk.

---

## 10. Changelog

### 1.1.1 (2026-12-24)

- **Event `player_quit`**: pemain keluar dari server sekarang dikirim ke klien (WS/Webhook)
  dengan format `mc-to-wa.quit` (default `*{player}* keluar dari server`), lengkap dengan
  `player`, `uuid`, `world`, `formatted`.
- Dokumentasi (README + halaman `/`) dan test config disesuaikan.

### 1.1.0 (2026-12-19)

- **Auth**: `auth.allow-query-token` kini **default `false`** — token tidak lagi bocor
  lewat URL, history, log, atau `Referer`. Aktifkan manual bila perlu (mis. WS browser).
- **HTTP**: validasi request line/versi/target/query/header name, limit ukuran
  (414/431/413), endpoint baca hanya `GET`/`HEAD` (405 + `Allow`), bad request dijawab
  status yang benar alih-alih koneksi dibuang diam-diam.
- **WebSocket (RFC 6455)**: `Sec-WebSocket-Version` 13 (426), `Sec-WebSocket-Key`
  16 byte (400), frame client wajib masked (1002), RSV/opcode valid (1002), control
  frame `FIN` ≤125 byte (1002), UTF-8 ketat (1007), ukuran ≤1 MB (1009), ping server
  30s dengan timeout 90s (1001), close handshake di-echo.
- **Rate limiter**: entri per-IP kini ber-TTL (di-purge tiap window) sehingga peta
  tidak akan tumbuh tanpa batas.
- **Test suite**: 59 test (unit + integrasi HTTP/WS + interop Node.js).
- **Kompatibilitas**: compile target `paper-api 1.20.3`; teruji di Paper 1.20.4, 1.21.4
  dan 26.4 (lihat §11).
- Dokumentasi disinkronkan dengan implementasi (endpoint, parameter, respons, config).
- **CI/CD GitHub Actions**: build + test, syntax check bot, matriks kompatibilitas
  Paper 1.20.4/1.21.4/26.4, CodeQL, dan release otomatis pada tag `v*`.

### 1.0.6

- Halaman dokumentasi responsif (HP/tablet/desktop): tipografi fluida, tabel jadi kartu
  di layar sempit, grid & tombol menyesuaikan.
- `docs.enabled: false` untuk mematikan halaman HTML (JSON index tetap tersedia).

### 1.0.5

- `mc-to-wa.respect-chat-plugins` (pola DiscordSRV): event chat tetap di-relay walau
  dibatalkan plugin lain (GriefPrevention anti-spam).
- `server_start`/`server_stop` kini membawa field `formatted` (config
  `mc-to-wa.server-start`/`server-stop` aktif).
- Versi pada frame handshake `hello` benar (bukan hardcode).

### 1.0.2

- Halaman dokumentasi bergaya Minecraft di `/`.
- PlaceholderAPI untuk `wa-to-mc` (ekspansi per pemain, tanpa dependency).
- `mc-to-wa` / `wa-to-mc` bisa di-toggle lewat config + `/wamc reload`.

### 1.0.1

- Plugin menjadi server Webhook / REST / WS di port 8891.
- Auth token auto-generate di `auth.secret`.
- Event bridge: chat, join, advancement, kematian (dengan penyebab), server start/stop.
- Format `wa-to-mc`: MiniMessage, legacy, hex tradisional (`&#RRGGBB`, `&x&…`), `<#RRGGBB>`.
- Prefix `&7[logo&7]` mutlak; logo PNG ditampilkan lewat resource pack bitmap glyph.
- **WaMC → Discord dihapus**; library WhatsApp (jaWa) dibuang — protokol WhatsApp di
  sisi Baileys.

---

## 11. Kompatibilitas & pengujian

### Kompatibilitas

| | |
|---|---|
| Compile target | `paper-api:1.20.3-R0.1-SNAPSHOT` (API Paper terendah yang tersedia) |
| Java | 21+ |
| Teruji di server | Paper **1.20.4** build 499 (JDK 21) · Paper **1.21.4** build 232 (JDK 21) · Paper **26.4** build 71 (JDK 25) |
| Fork lain | Purpur, Pufferfish, Leaf, dll. — API plugin Paper kompatibel ke atas |

Catatan: Paper tidak menerbitkan build server `1.20.3` (dari 1.20.2 langsung 1.20.4),
tetapi karena plugin ini hanya memakai API yang **ada di 1.20.3**, ia aman dijalankan di
1.20.3+ dan di versi lebih baru (termasuk 26.x).

### Test suite (`mvn test`)

59 test otomatis, tidak butuh server Minecraft:

| Kelas | Isi |
|---|---|
| `HttpApiTest` (16) | routing, auth (Bearer / `X-WaMC-Token` / query), alias field, form-urlencoded, chunked, `Expect: 100-continue`, keep-alive, 400/405/413/414/426/429/505/431, toggle dokumentasi, rate limit |
| `WebSocketTest` (15) | handshake + hello, auth, versi 426, ping/pong, echo, broadcast, frame tanpa mask → 1002, UTF-8 invalid → 1007, close handshake, disconnect kasar, max client, kebocoran slot koneksi |
| `NodeInteropTest` (1) | klien Node.js nyata → WS + REST (otomatis dilewati bila `node` tidak ada) |
| `RateLimiterTest` (5) | window, TTL, purge, key terpisah |
| `AuthTest` (5) | generate/load/regenerate, verifikasi, `Bearer` |
| `WaMCConfigTest` (4) | default aman, override YAML, URL resource pack |
| `McFormatTest` (7) | legacy/hex/x-form, escaping (anti inject), format keluar WhatsApp |
| `TextTest` (6) | sanitize, split, placeholder, error, query |

## 12. Lisensi

**GPL-3.0** (lihat [`LICENSE`](LICENSE)) — mengikuti lisensi versi sebelumnya. Karena
jaWa sudah tidak lagi dibundle, plugin ini praktis **tanpa dependency runtime**. Versi
1.0.1 tidak menyertakan kode pihak ketiga selain API server (`paper-api`, `gson` bersifat
`provided`).