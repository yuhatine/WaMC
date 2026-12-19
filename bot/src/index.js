import process from 'node:process';
import { baseUrl, connectionList, isMulti, loadConfig, websocketUrl } from './config.js';
import { createLogger } from './logger.js';
import { WaMcClient } from './wamc.js';
import { WhatsAppClient } from './wa.js';

/** Prefix penanda server di chat WhatsApp — hanya aktif saat mode multi-connections. */
function serverPrefix(connection, config) {
  if (!isMulti(config)) return '';
  const format = config.wamc.labelFormat;
  if (!format) return '';
  return format
    .replaceAll('{name}', connection.name ?? '')
    .replaceAll('{host}', connection.host ?? '')
    .replaceAll('{port}', String(connection.port ?? ''));
}

/** Koneksi WaMC yang harus menerima pesan WhatsApp masuk (semua, atau sesuai routes). */
function resolveTargets(message, config, clients) {
  if (config.relay.waToMc.relayToAll) return clients;
  const routes = config.relay.waToMc.routes ?? {};
  const route = routes[message.chatId] ?? routes[message.senderNumber] ?? routes[message.sender];
  if (!route) return [];
  const names = Array.isArray(route) ? route : [route];
  return clients.filter((client) => names.includes(client.name));
}

/** --test: verify every configured WaMC connection (no WhatsApp needed). */
async function runTest(config, logger) {
  const multi = isMulti(config);
  let failed = false;
  for (const connection of connectionList(config)) {
    const tag = multi ? `[${connection.name}] ` : '';
    const client = new WaMcClient({ config, logger, connection });
    try {
      const status = await client.getStatus();
      logger.info(`${tag}WaMC OK — version ${status.version}, bind ${status.bind}:${status.port}, `
        + `ws_clients ${status.ws_clients}/${status.ws_clients_max}, logo_pack ${status.logo_pack}, `
        + `mc-to-wa ${status.mc_to_wa}, wa-to-mc ${status.wa_to_mc}`);
      const result = await client.postWebhook({
        sender: '628000000000',
        senderName: 'WaMC Bot',
        chatId: 'test@localhost',
        chatName: multi ? connection.name : 'Test',
        isGroup: false,
        message: `Tes koneksi bot Baileys ke WaMC (WA -> MC)${multi ? ` [${connection.name}]` : ''}`,
        type: 'text',
        timestamp: Math.floor(Date.now() / 1000),
      });
      logger.info(`${tag}webhook terkirim: ${JSON.stringify(result)}`);
    } catch (error) {
      failed = true;
      logger.error(`${tag}test gagal: ${error.message}`);
    } finally {
      client.stop();
    }
  }
  if (failed) process.exitCode = 1;
}

async function main() {
  const argv = process.argv.slice(2);

  let config;
  let configPath;
  try {
    ({ config, configPath } = await loadConfig({ argv }));
  } catch (error) {
    console.error(`\x1b[31m[ERROR]\x1b[0m ${error.message}`);
    process.exit(1);
  }

  const logger = createLogger({ level: config.log.level });
  const connections = connectionList(config);
  const multi = isMulti(config);

  logger.info(`config: ${configPath}`);
  if (multi) {
    logger.info(`mode multi-connections: ${connections.length} server`);
    for (const c of connections) {
      logger.info(`  - ${c.name}: ${baseUrl(c)}  (WS ${websocketUrl(c)})`);
    }
    const format = config.wamc.labelFormat;
    logger.info(format
      ? `prefix penanda server: ${JSON.stringify(format)} (contoh: ${JSON.stringify(serverPrefix(connections[0], config))})`
      : 'prefix penanda server: (kosong — tanpa prefix)');
    if (!config.relay.waToMc.relayToAll) {
      const routed = Object.keys(config.relay.waToMc.routes ?? {}).length;
      logger.info(`WA -> MC routing: ${routed} chat dipetakan (relayToAll=false)`);
    }
  } else {
    logger.info(`WaMC: ${baseUrl(connections[0])}  (WS ${websocketUrl(connections[0])})`);
  }

  if (argv.includes('--test')) {
    await runTest(config, logger);
    return;
  }

  const clients = connections.map((connection) => new WaMcClient({ config, logger, connection }));
  const wa = config.whatsapp.enabled ? new WhatsAppClient({ config, logger }) : null;

  // ---- WaMC -> WhatsApp (satu handler per koneksi, prefix = penanda server) ----
  for (const client of clients) {
    client.on('event', (event) => {
      const type = event.type;
      if (!config.relay.mcToWa.enabled) {
        logger.warn(`event ${type} DILEWATI: relay.mcToWa.enabled=false`);
        return;
      }
      if (config.relay.mcToWa.ignore.includes(type)) {
        logger.info(`event ${type} dilewati (ada di relay.mcToWa.ignore)`);
        return;
      }
      const formatted = event.data?.formatted;
      if (!formatted) {
        logger.warn(`event ${type} TANPA field "formatted" — cek config mc-to-wa.${camel(type)} di config.yml WaMC`);
        return;
      }
      if (!wa) {
        logger.warn(`event ${type} DILEWATI: whatsapp.enabled=false`);
        return;
      }
      const prefix = serverPrefix(client.connection, config);
      const text = prefix + formatted;
      const queued = wa.send(text);
      const tag = multi ? `[${client.name}] ` : '';
      logger.info(`${tag}event ${type} -> ${text.slice(0, 140)}${queued ? '' : ' [GAGAL DIANTREKAN]'}`);
    });
  }

  // ---- WhatsApp -> WaMC ----
  if (wa) {
    wa.on('message', async (msg) => {
      const targets = resolveTargets(msg, config, clients);
      if (!targets.length) {
        logger.warn(`WA -> MC dilewati: tidak ada rute untuk chat ${msg.chatId} `
          + '(relay.waToMc.relayToAll=false, cek relay.waToMc.routes)');
        return;
      }
      const payload = {
        sender: msg.sender,
        senderName: msg.senderName,
        senderNumber: msg.senderNumber,
        chatId: msg.chatId,
        chatName: msg.chatName,
        isGroup: msg.isGroup,
        message: msg.message,
        messageId: msg.messageId,
        type: msg.type,
        timestamp: msg.timestamp,
      };
      const chat = msg.isGroup ? `${msg.chatName || 'grup'} <${msg.chatId}>` : msg.chatId;
      for (const target of targets) {
        const tag = multi ? ` [${target.name}]` : '';
        try {
          const result = await target.postWebhook(payload);
          logger.info(`WA -> MC${tag} (${chat}): ${msg.senderName || msg.senderNumber} | `
            + `${msg.message.slice(0, 70)}`
            + (result?.delivered !== undefined ? ` [delivered=${result.delivered}]` : ''));
        } catch (error) {
          logger.warn(`gagal kirim ke WaMC${tag}: ${error.message}`);
        }
      }
    });

    wa.on('pairingCode', (code) => logger.info(`kode pairing: ${code} (masukkan di HP -> Perangkat Tertaut)`));
    wa.on('ready', (jid) => logger.info(`WhatsApp siap (${jid})`));
    wa.on('loggedOut', () => {
      logger.error('perangkat tertutup oleh WhatsApp. Jalankan ulang setelah auth/ dibersihkan.');
    });
    wa.on('close', (code) => logger.warn(`WhatsApp close (${code})`));

    await wa.start();
  } else {
    logger.warn('whatsapp.enabled: false — bot hanya meneruskan event dari Minecraft');
  }

  for (const client of clients) client.start();

  let shuttingDown = false;
  const shutdown = (signal) => {
    if (shuttingDown) return;
    shuttingDown = true;
    logger.info(`menerima ${signal} — mematikan bot...`);
    try {
      wa?.stop();
    } catch {
      // ignore
    }
    for (const client of clients) client.stop();
    setTimeout(() => process.exit(process.exitCode ?? 0), 500).unref?.();
  };
  process.on('SIGINT', () => shutdown('SIGINT'));
  process.on('SIGTERM', () => shutdown('SIGTERM'));
}

/** "server_start" -> "serverStart" (untuk menunjuk key config) */
function camel(type) {
  return String(type).replace(/_([a-z])/g, (_, letter) => letter.toUpperCase());
}

main().catch((error) => {
  console.error(`\x1b[31m[FATAL]\x1b[0m ${error.stack ?? error.message}`);
  process.exit(1);
});