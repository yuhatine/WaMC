import process from 'node:process';
import { baseUrl, loadConfig, websocketUrl } from './config.js';
import { createLogger } from './logger.js';
import { WaMcClient } from './wamc.js';
import { WhatsAppClient } from './wa.js';

/** --test: verify the WaMC side only (no WhatsApp needed). */
async function runTest(config, logger) {
  const client = new WaMcClient({ config, logger });
  try {
    const status = await client.getStatus();
    logger.info(`WaMC OK — version ${status.version}, bind ${status.bind}:${status.port}, `
      + `ws_clients ${status.ws_clients}/${status.ws_clients_max}, logo_pack ${status.logo_pack}, `
      + `mc-to-wa ${status.mc_to_wa}, wa-to-mc ${status.wa_to_mc}`);
    const result = await client.postWebhook({
      sender: '628000000000',
      senderName: 'WaMC Bot',
      chatId: 'test@localhost',
      chatName: 'Test',
      isGroup: false,
      message: 'Tes koneksi bot Baileys ke WaMC (WA -> MC)',
      type: 'text',
      timestamp: Math.floor(Date.now() / 1000),
    });
    logger.info(`webhook terkirim: ${JSON.stringify(result)}`);
  } catch (error) {
    logger.error(`test gagal: ${error.message}`);
    process.exitCode = 1;
  } finally {
    client.stop();
  }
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
  logger.info(`config: ${configPath}`);
  logger.info(`WaMC: ${baseUrl(config)}  (WS ${websocketUrl(config)})`);

  if (argv.includes('--test')) {
    await runTest(config, logger);
    return;
  }

  const wamc = new WaMcClient({ config, logger });
  const wa = config.whatsapp.enabled ? new WhatsAppClient({ config, logger }) : null;

  // ---- WaMC -> WhatsApp ----
  // Semua keputusan di-log supaya mudah menemukan event yang tidak sampai.
  wamc.on('event', (event) => {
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
    const queued = wa.send(formatted);
    logger.info(`event ${type} -> ${formatted.slice(0, 140)}${queued ? '' : ' [GAGAL DIANTREKAN]'}`);
  });

  // ---- WhatsApp -> WaMC ----
  if (wa) {
    wa.on('message', async (msg) => {
      try {
        const result = await wamc.postWebhook({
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
        });
        const chat = msg.isGroup ? `${msg.chatName || 'grup'} <${msg.chatId}>` : msg.chatId;
        logger.info(`WA -> MC (${chat}): `
          + `${msg.senderName || msg.senderNumber} | ${msg.message.slice(0, 70)}`
          + (result?.delivered !== undefined ? ` [delivered=${result.delivered}]` : ''));
      } catch (error) {
        logger.warn(`gagal kirim ke WaMC: ${error.message}`);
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

  wamc.start();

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
    wamc.stop();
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