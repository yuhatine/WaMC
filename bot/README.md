# WaMC Bot (Baileys 7.2.3)

Klien **Baileys 7.2.3 / Node.js ESM** untuk server **WaMC**. Bot ini menghubungkan:

```
WhatsApp  ⇄  [bot ini]  ⇄  WaMC  ⇄  Minecraft
```

- **WA → MC**: pesan WhatsApp (DM & grup) dikirim ke `POST /webhook` WaMC → muncul di chat server.
- **MC → WA**: event Minecraft (chat, join, advancement, death, server start/stop) diterima
  lewat WebSocket WaMC lalu dikirim ke WhatsApp lewat `formatted`-nya.

Bot **tidak menyimpan** data Minecraft apa pun — semua state ada di WaMC dan di folder `auth/`.

---

## 1. Kebutuhan

| Komponen | Versi |
| --- | --- |
| Node.js | **20+** (diuji dengan Node 26) |
| WaMC | 1.0.3 (1.0.2 masih jalan, tapi event `server_start`/`server_stop` baru punya `formatted` di 1.0.3) |
| WhatsApp | Satu nomor untuk bot (disarankan nomor khusus) |
| Jaringan | Bot harus bisa menjangkau host:port WaMC (port 8891 atau reverse proxy) |

## 2. Instalasi

```bash
cd bot
npm install          # baileys@7.2.3, ws, qrcode-terminal
cp config.example.json config.json   # lalu isi
npm test             # tes koneksi ke WaMC (tanpa WhatsApp)
npm start            # jalankan bot
```

`npm test` = `node src/index.js --test` — memeriksa status WaMC dan mengirim satu pesan
tes ke `/webhook`. Pesan itu akan muncul di chat Minecraft sebagai
`[WA] [Test] WaMC Bot: ...`.

## 3. Konfigurasi (`config.json`)

```jsonc
{
  "wamc": {
    "host": "vanilla.chat.smp.yuhatine.cv",   // host WaMC
    "port": 443,                              // 443 untuk https/443, 8891 bila langsung
    "secure": true,                            // true = https/wss
    "token": "...",                            // dari /wamc token
    "heartbeatMs": 30000,                      // ping WS tiat 30s
    "reconnect": { "initialMs": 1000, "maxMs": 30000 }
  },
  "whatsapp": {
    "enabled": true,                           // false = hanya menerima event dari MC
    "authFolder": "./auth",                    // session WhatsApp (JANGAN dibagikan)
    "browser": "WaMC Bot",
    "version": "auto",                         // auto (ambil dari Baileys) atau [2, 3000, ...]
    "pairing": { "mode": "phone", "phone": "628123456789" },  // "phone" | "qr"
    "markOnline": true,
    "syncFullHistory": false
  },
  "relay": {
    "waToMc": {
      "enabled": true,
      "chats": ["*"],                          // atau ["120363...@g.us", "62812..."] / nomor
      "skipFromMe": true,                      // jangan echo pesan bot sendiri
      "skipMedia": false,                      // true = lampiran tanpa caption dilewati
      "mediaLabel": "[{type}]"                 // label untuk lampiran (image/voice/…)
    },
    "mcToWa": {
      "enabled": true,
      "target": "120363415549469918@g.us",     // JID grup / nomor / "me" (DM ke bot)
      "ignore": [],                            // contoh: ["player_death"]
      "minIntervalMs": 900,                    // jeda antar kirim (anti flood)
      "maxQueue": 200
    }
  },
  "log": { "level": "info" }                   // trace|debug|info|warn|error
}
```

### Override lewat environment / `.env`

| Variabel | Setara dengan |
| --- | --- |
| `WAMC_HOST` / `WAMC_PORT` / `WAMC_SECURE` / `WAMC_TOKEN` | `wamc.*` |
| `WA_PHONE` / `WA_MODE` | `whatsapp.pairing.*` |
| `WA_TARGET` | `relay.mcToWa.target` |
| `LOG_LEVEL` | `log.level` |

`.env` di folder bot otomatis dibaca (format `KEY=value`), dan variabel environment
yang sudah ada menang.

## 4. Mencari JID grup

Kirim satu pesan di grup yang diinginkan — bot akan mencatatnya:

```
[wa] WA -> MC (Ingame Chat <120363415549469918@g.us>): Budi | halo
```

Salin `<...>` itu ke `relay.mcToWa.target` (atau ke `chats` untuk filter inbound).

## 5. Pairing WhatsApp

### Mode telepon (default)

```jsonc
"pairing": { "mode": "phone", "phone": "628123456789" }
```

1. `npm start`
2. Bot mencetak: `KODE PAIRING untuk +628123456789: ABCD-EFGH`
3. HP → **WhatsApp → Perangkat Tertaut → Tautkan perangkat → Tautkan dengan nomor telepon**
4. Masukkan kode, tunggu `WhatsApp tersambung sebagai ...`

### Mode QR

```jsonc
"pairing": { "mode": "qr", "phone": "" }
```

QR dicetak di terminal (karakter blok). Scan dari HP → **Perangkat Tertaut**.
QR basi ±20 detik, ulangi `npm start` bila telat.

### Gagal / logout

Jika log berisi `perangkat tertutup oleh WhatsApp`:

```bash
rm -rf auth/    # hapus session, pairing ulang
npm start
```

## 6. Menjalankan 24/7

```bash
# pm2
npm install -g pm2
pm2 start src/index.js --name wamc-bot -- config.json
pm2 save && pm2 startup

# atau systemd
[Unit]
Description=WaMC Baileys Bot
After=network-online.target

[Service]
WorkingDirectory=/opt/wamc-bot
ExecStart=/usr/bin/node src/index.js config.json
Restart=always
RestartSec=5
User=bot

[Install]
WantedBy=multi-user.target
```

## 7. Nginx (reverse proxy HTTPS)

WaMC berjalan di `:8891` (HTTP). Kalau di depan ada nginx dengan HTTPS, tambahkan
supaya WebSocket ikut di-proxy:

```nginx
location / {
    proxy_pass         http://127.0.0.1:8891;
    proxy_http_version 1.1;
    proxy_set_header   Upgrade $http_upgrade;
    proxy_set_header   Connection "upgrade";   # WAJIB untuk /ws
    proxy_set_header   Host $host;
    proxy_read_timeout 3600s;
}
```

Tanpa baris `Upgrade`/`Connection`, koneksi `wss://.../ws` akan gagal meski REST jalan.
Verifikasi cepat: `curl -s https://<host>/health` harus mengembalikan `{"ok":true,...}`.

## 8. Troubleshooting

| Gejala | Penyebab / solusi |
| --- | --- |
| `token WaMC belum diisi` | Isi `wamc.token` (dari `/wamc token`) atau `WAMC_TOKEN` |
| `401 Unauthorized` | Token tidak cocok, atau token sudah diganti via `/wamc token regenerate` |
| `wss://.../ws` gagal (426/400/timeout) | Nginx belum memproxy header Upgrade — lihat §7 |
| `tidak ada pong — memaksa reconnect` | WaMC mati / proxy memotong koneksi |
| `KODE PAIRING ... gagal meminta` | Nomor belum terdaftar, atau terlalu sering minta kode (tunggu 1 menit) |
| `perangkat tertutup oleh WhatsApp` | Session dicabut HP → `rm -rf auth/` lalu start ulang |
| Pesan WA tidak muncul di MC | Cek `relay.waToMc.enabled`, filter `chats`, dan `/wamc status` |
| Event MC tidak sampai ke WA | Cek `relay.mcToWa.enabled`, `target`, dan `wamc.host/port/secure` |
| Event `server_start`/`server_stop` kosong | Gunakan **WaMC 1.0.3** (field `formatted` baru ada di situ) |

## 9. Struktur

```
bot/
├── package.json
├── config.json          # konfigurasi (token & phone disini — jangan commit)
├── auth/                # session WhatsApp (dibuat otomatis)
└── src/
    ├── index.js         # orkestrasi + mode --test
    ├── config.js        # config.json + .env + env var
    ├── wamc.js          # klien WebSocket + REST WaMC
    ├── wa.js            # wrapper Baileys 7.2.3
    └── logger.js        # logger ringan tanpa dependency
```

## 10. Lisensi

GPL-3.0 — mengikuti WaMC.