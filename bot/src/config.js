import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';

/** Defaults — every key can be overridden by config.json or environment variables. */
export const DEFAULTS = {
  wamc: {
    // Mode satu server (dipakai bila wamc.connections kosong)
    host: '127.0.0.1',
    port: 8891,
    secure: false, // true -> wss:// + https://
    token: '',

    // Mode multi-connections: isi array ini untuk terhubung ke lebih dari satu server WaMC.
    // Contoh:
    //   [{ "name": "Survival", "host": "survival.example.com", "port": 443, "secure": true, "token": "..." },
    //    { "name": "Creative", "host": "creative.example.com", "port": 443, "secure": true, "token": "..." }]
    // Jika diisi, host/port/secure/token di atas diabaikan.
    connections: [],

    // Prefix penanda server di chat WhatsApp — hanya aktif saat mode multi-connections dipakai.
    // Placeholder: {name} {host} {port}. Kosongkan ("") untuk tanpa prefix.
    labelFormat: '[{name}] ',

    heartbeatMs: 30000,
    reconnect: { initialMs: 1000, maxMs: 30000 },
  },
  whatsapp: {
    enabled: true,
    authFolder: './auth',
    browser: 'WaMC Bot',
    version: 'auto', // "auto" (fetch from Baileys) or [2, 3000, 1058448691]
    pairing: { mode: 'phone', phone: '' }, // phone | qr
    markOnline: true,
    syncFullHistory: false,
  },
  relay: {
    waToMc: {
      enabled: true,
      chats: ['*'], // JID grup/nomor, atau "*" untuk semua
      skipFromMe: true,
      skipMedia: false, // true -> lampiran diganti label teks, tidak dikirim ke MC
      mediaLabel: '[{type}]',
      // Pesan WhatsApp dikirim ke semua koneksi WaMC? (mode multi-connections)
      relayToAll: true,
      // Bila relayToAll=false: { "<chatId>": "NamaKoneksi" } atau { "<chatId>": ["A", "B"] }
      routes: {},
    },
    mcToWa: {
      enabled: true,
      target: '', // JID grup ("120363...@g.us"), nomor ("628...@s.whatsapp.net") atau "me"
      ignore: [], // contoh: ["player_death", "player_join", "player_quit"]
      minIntervalMs: 900,
      maxQueue: 200,
    },
  },
  log: { level: 'info' },
};

export function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export function deepMerge(base, extra) {
  if (!isPlainObject(base)) return extra;
  if (!isPlainObject(extra)) return extra ?? base;
  const out = { ...base };
  for (const [key, value] of Object.entries(extra)) {
    out[key] = isPlainObject(value) && isPlainObject(base[key])
      ? deepMerge(base[key], value)
      : value;
  }
  return out;
}

/** Tiny .env reader (no dependency); existing process.env wins. */
export function loadEnvFile(file) {
  if (!existsSync(file)) return;
  for (const rawLine of readFileSync(file, 'utf8').split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let value = line.slice(eq + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
    }
    if (!(key in process.env)) process.env[key] = value;
  }
}

function envOverrides(env) {
  const out = {};
  if (env.WAMC_HOST) out.wamc = { ...out.wamc, host: env.WAMC_HOST };
  if (env.WAMC_PORT) out.wamc = { ...out.wamc, port: Number(env.WAMC_PORT) };
  if (env.WAMC_TOKEN) out.wamc = { ...out.wamc, token: env.WAMC_TOKEN };
  if (env.WAMC_SECURE) out.wamc = { ...out.wamc, secure: /^(1|true|yes)$/i.test(env.WAMC_SECURE) };
  if (env.WA_PHONE) out.whatsapp = { ...out.whatsapp, pairing: { ...(out.whatsapp?.pairing ?? {}), phone: env.WA_PHONE } };
  if (env.WA_MODE) out.whatsapp = { ...out.whatsapp, pairing: { ...(out.whatsapp?.pairing ?? {}), mode: env.WA_MODE } };
  if (env.WA_TARGET) out.relay = { ...out.relay, mcToWa: { ...(out.relay?.mcToWa ?? {}), target: env.WA_TARGET } };
  if (env.LOG_LEVEL) out.log = { level: env.LOG_LEVEL };
  return out;
}

/** Validates and normalises the multi-connection list. */
function normalizeConnections(config) {
  const raw = Array.isArray(config.wamc.connections) ? config.wamc.connections : [];
  const list = raw
    .filter((entry) => entry && typeof entry === 'object')
    .map((entry, index) => {
      const secure = Boolean(entry.secure ?? false);
      const defaultPort = secure ? 443 : 8891;
      return {
        name: String(entry.name ?? `server${index + 1}`).trim(),
        host: String(entry.host ?? '').trim(),
        port: Number(entry.port) || defaultPort,
        secure,
        token: String(entry.token ?? '').trim(),
      };
    })
    .filter((entry) => entry.host.length > 0);

  const names = new Set();
  for (const entry of list) {
    if (names.has(entry.name)) {
      throw new Error(`nama koneksi ganda: "${entry.name}" — tiap entri wamc.connections butuh nama unik`);
    }
    names.add(entry.name);
    if (!entry.token) {
      throw new Error(`koneksi "${entry.name}" di wamc.connections belum diisi token`);
    }
  }
  return list;
}

export async function loadConfig({ argv = process.argv.slice(2), cwd = process.cwd() } = {}) {
  loadEnvFile(path.join(cwd, '.env'));

  const explicit = argv.find((arg) => !arg.startsWith('--'));
  const configPath = path.resolve(cwd, explicit ?? 'config.json');

  let fileConfig = {};
  if (existsSync(configPath)) {
    const text = readFileSync(configPath, 'utf8');
    try {
      fileConfig = JSON.parse(text);
    } catch (error) {
      throw new Error(`config tidak valid (${configPath}): ${error.message}`);
    }
  }

  const config = deepMerge(deepMerge(DEFAULTS, fileConfig), envOverrides(process.env));

  config.wamc.host = String(config.wamc.host || '').trim();
  config.wamc.port = Number(config.wamc.port) || 8891;
  config.wamc.token = String(config.wamc.token || '').trim();
  config.wamc.labelFormat = String(config.wamc.labelFormat ?? '[{name}] ');
  config.wamc.connections = normalizeConnections(config);

  config.whatsapp.authFolder = path.resolve(cwd, config.whatsapp.authFolder || './auth');
  config.whatsapp.pairing.phone = String(config.whatsapp.pairing.phone || '').replace(/[^0-9]/g, '');
  config.whatsapp.pairing.mode = config.whatsapp.pairing.mode === 'qr' ? 'qr' : 'phone';

  config.relay.waToMc.chats = (config.relay.waToMc.chats ?? ['*']).map(String);
  config.relay.waToMc.relayToAll = config.relay.waToMc.relayToAll !== false;
  config.relay.waToMc.routes = isPlainObject(config.relay.waToMc.routes) ? config.relay.waToMc.routes : {};
  config.relay.mcToWa.ignore = (config.relay.mcToWa.ignore ?? []).map(String);

  if (!config.wamc.connections.length && !config.wamc.token) {
    throw new Error(
      'token WaMC belum diisi. Ambil dengan "/wamc token" di server, lalu isi '
      + 'wamc.token di config.json atau set WAMC_TOKEN.',
    );
  }
  if (config.whatsapp.enabled && config.whatsapp.pairing.mode === 'phone' && !config.whatsapp.pairing.phone) {
    throw new Error('whatsapp.pairing.mode = "phone" tapi whatsapp.pairing.phone masih kosong.');
  }

  return { config, configPath };
}

/** true bila wamc.connections dipakai (mode multi-connections aktif). */
export function isMulti(config) {
  return config.wamc.connections.length > 0;
}

/** Daftar koneksi efektif: dari wamc.connections, atau satu koneksi dari wamc.host/port/secure/token. */
export function connectionList(config) {
  if (config.wamc.connections.length) return config.wamc.connections;
  return [{
    name: 'WaMC',
    host: config.wamc.host,
    port: config.wamc.port,
    secure: config.wamc.secure,
    token: config.wamc.token,
  }];
}

/** Omits the port when it is the scheme default (80/443) — cleaner reverse-proxy URLs. */
function authority(connection) {
  const scheme = connection.secure ? 'https' : 'http';
  const defaultPort = connection.secure ? 443 : 80;
  const port = Number(connection.port) && Number(connection.port) !== defaultPort
    ? `:${connection.port}`
    : '';
  return { scheme, authority: `${scheme}://${connection.host}${port}` };
}

export function baseUrl(connection) {
  return authority(connection).authority;
}

export function websocketUrl(connection) {
  const { scheme, authority: base } = authority(connection);
  return `${base.replace(`${scheme}://`, scheme === 'https' ? 'wss://' : 'ws://')}/ws`;
}