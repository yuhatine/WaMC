import { EventEmitter } from 'node:events';
import makeWASocket, {
  Browsers,
  DisconnectReason,
  fetchLatestBaileysVersion,
  getContentType,
  isJidGroup,
  makeCacheableSignalKeyStore,
  normalizeMessageContent,
  useMultiFileAuthState,
} from 'baileys';
import qrcode from 'qrcode-terminal';

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Human readable label + text for an inbound WhatsApp message. */
function extractContent(message) {
  const content = normalizeMessageContent(message);
  if (!content) return null;
  const type = getContentType(content) ?? 'unknown';

  switch (type) {
    case 'conversation':
      return { type: 'text', text: content.conversation ?? '' };
    case 'extendedTextMessage':
      return { type: 'text', text: content.extendedTextMessage?.text ?? '' };
    case 'imageMessage':
      return { type: 'image', media: true, text: content.imageMessage?.caption ?? '' };
    case 'videoMessage':
      return { type: 'video', media: true, text: content.videoMessage?.caption ?? '' };
    case 'audioMessage':
      return {
        type: content.audioMessage?.ptt ? 'voice' : 'audio',
        media: true,
        text: '',
      };
    case 'documentMessage':
      return {
        type: 'document',
        media: true,
        text: content.documentMessage?.fileName ?? '',
      };
    case 'documentWithCaptionMessage':
      return {
        type: 'document',
        media: true,
        text: content.documentWithCaptionMessage?.message?.documentMessage?.fileName ?? '',
      };
    case 'stickerMessage':
      return { type: 'sticker', media: true, text: '' };
    case 'contactMessage':
      return { type: 'contact', text: content.contactMessage?.displayName ?? '' };
    case 'locationMessage':
      return { type: 'location', text: content.locationMessage?.name ?? '' };
    case 'liveLocationMessage':
      return { type: 'location', text: '' };
    case 'pollCreationMessage':
      return { type: 'poll', text: content.pollCreationMessage?.name ?? '' };
    case 'buttonsResponseMessage':
      return { type: 'text', text: content.buttonsResponseMessage?.selectedDisplayText ?? '' };
    case 'listResponseMessage':
      return { type: 'text', text: content.listResponseMessage?.title ?? '' };
    case 'reactionMessage':
      return { type: 'reaction', text: '' };
    case 'protocolMessage':
      return { type: 'protocol', text: '' };
    default:
      return { type, text: '' };
  }
}

/** Digits only, from a JID like 628123:12@s.whatsapp.net */
function jidToNumber(jid) {
  return String(jid ?? '').split('@')[0].split(':')[0].replace(/[^0-9]/g, '');
}

/**
 * Baileys 7.2.3 wrapper: pairing, inbound messages and outbound sending.
 *
 * Events: 'ready' · 'close' · 'loggedOut' · 'pairingCode' · 'message'
 */
export class WhatsAppClient extends EventEmitter {
  constructor({ config, logger }) {
    super();
    this.config = config;
    this.logger = logger.child('wa');
    this.sock = null;
    this.closed = false;
    this.ready = false;
    this.pairingRequested = false;
    this.groupNames = new Map();
    this.sendQueue = [];
    this.draining = false;
    this.droppedSends = 0;
  }

  async start() {
    this.closed = false;
    await this.#createSocket();
  }

  async #createSocket() {
    const { state, saveCreds } = await useMultiFileAuthState(this.config.whatsapp.authFolder);

    let version;
    if (this.config.whatsapp.version === 'auto') {
      try {
        ({ version } = await fetchLatestBaileysVersion());
      } catch (error) {
        this.logger.warn(`gagal ambil versi WA terbaru, memakai bawaan Baileys: ${error.message}`);
      }
    } else if (Array.isArray(this.config.whatsapp.version)) {
      version = this.config.whatsapp.version;
    }

    const sock = makeWASocket({
      auth: {
        creds: state.creds,
        keys: makeCacheableSignalKeyStore(state.keys, this.logger),
      },
      ...(version ? { version } : {}),
      browser: Browsers.baileys(this.config.whatsapp.browser),
      logger: this.logger,
      markOnlineOnConnect: Boolean(this.config.whatsapp.markOnline),
      syncFullHistory: Boolean(this.config.whatsapp.syncFullHistory),
      shouldSyncHistoryMessage: () => Boolean(this.config.whatsapp.syncFullHistory),
      generateHighQualityLinkPreview: false,
      printQRInTerminal: false,
    });

    this.sock = sock;
    this.pairingRequested = Boolean(state.creds.registered);

    sock.ev.on('creds.update', saveCreds);
    sock.ev.on('connection.update', (update) => {
      this.#onConnectionUpdate(update).catch((error) => {
        this.logger.warn(`connection.update gagal diproses: ${error.message}`);
      });
    });
    sock.ev.on('messages.upsert', (payload) => {
      this.#onMessages(payload).catch((error) => {
        this.logger.warn(`messages.upsert gagal diproses: ${error.message}`);
      });
    });

    this.logger.info(state.creds.registered
      ? 'memuat session WhatsApp yang sudah tertaut'
      : 'belum tertaut — siapkan pairing');
  }

  async #onConnectionUpdate(update) {
    const { connection, lastDisconnect, qr } = update;

    if (qr && !this.sock?.authState?.creds?.registered) {
      if (this.config.whatsapp.pairing.mode === 'qr') {
        this.logger.info('scan QR berikut di WhatsApp → Perangkat Tertaut');
        qrcode.generate(qr, { small: true }, (art) => process.stdout.write(`${art}\n`));
      } else {
        await this.#requestPairingCode();
      }
    }

    if (connection === 'open') {
      this.ready = true;
      const me = this.sock?.user?.id ?? '';
      this.logger.info(`WhatsApp tersambung sebagai ${me} (+${jidToNumber(me)})`);
      this.emit('ready', me);
    }

    if (connection === 'close') {
      this.ready = false;
      const statusCode = lastDisconnect?.error?.output?.statusCode;
      const loggedOut = statusCode === DisconnectReason.loggedOut
        || statusCode === DisconnectReason.badSession;
      this.logger.warn(`koneksi WhatsApp tertutup (code ${statusCode ?? 'unknown'})`);
      this.emit('close', statusCode);

      if (this.closed) return;
      if (loggedOut) {
        this.logger.error('perangkat logout. Hapus folder auth/ lalu jalankan ulang bot untuk pairing.');
        this.emit('loggedOut');
        return;
      }
      this.logger.info('menyambung ulang dalam 3s...');
      setTimeout(() => {
        if (!this.closed) {
          this.#createSocket().catch((error) => this.logger.error(`reconnect gagal: ${error.message}`));
        }
      }, 3000).unref?.();
    }
  }

  async #requestPairingCode() {
    if (this.pairingRequested || this.closed) return;
    this.pairingRequested = true;
    const phone = this.config.whatsapp.pairing.phone;
    try {
      const code = await this.sock.requestPairingCode(phone);
      const pretty = /^\d{8}$/.test(code) ? `${code.slice(0, 4)}-${code.slice(4)}` : code;
      this.logger.info(`KODE PAIRING untuk +${phone}: ${pretty}`);
      this.emit('pairingCode', pretty);
    } catch (error) {
      this.pairingRequested = false;
      this.logger.error(`gagal meminta kode pairing: ${error.message}`);
    }
  }

  async #onMessages({ messages, type }) {
    if (type !== 'notify') return; // 'append'/'prepend' = riwayat, bukan pesan baru
    for (const message of messages) {
      await this.#handleMessage(message);
    }
  }

  async #handleMessage(message) {
    const chatId = message.key?.remoteJid;
    if (!chatId) return;
    const relay = this.config.relay.waToMc;
    if (!relay.enabled) return;
    if (relay.skipFromMe && message.key?.fromMe) return;
    if (chatId === 'status@broadcast' || chatId.endsWith('@broadcast') || chatId.endsWith('@newsletter')) return;
    if (!this.#chatAllowed(chatId, relay.chats)) return;

    const content = extractContent(message.message);
    if (!content || content.type === 'protocol' || content.type === 'reaction') return;

    const isGroup = Boolean(isJidGroup(chatId));
    const senderJid = isGroup ? (message.key?.participant ?? chatId) : chatId;

    let text = content.text ?? '';
    if (content.media) {
      if (relay.skipMedia) {
        if (!text) return; // lampiran tanpa caption: lewati
      } else {
        const label = String(relay.mediaLabel).replace('{type}', content.type);
        text = text ? `${label} ${text}` : label;
      }
    }
    if (!text.trim()) return;

    const chatName = isGroup ? await this.#groupName(chatId) : (message.pushName ?? '');

    this.emit('message', {
      sender: senderJid,
      senderName: message.pushName ?? (isGroup ? '' : (chatName || `+${jidToNumber(chatId)}`)),
      senderNumber: jidToNumber(senderJid),
      chatId,
      chatName,
      isGroup,
      message: text,
      messageId: message.key?.id ?? '',
      type: content.type,
      timestamp: Number(message.messageTimestamp ?? Math.floor(Date.now() / 1000)),
    });
  }

  #chatAllowed(chatId, chats) {
    if (!chats?.length || chats.includes('*')) return true;
    const number = jidToNumber(chatId);
    return chats.some((rule) => {
      const value = String(rule).trim();
      return value === chatId || value === number || jidToNumber(value) === number;
    });
  }

  async #groupName(jid) {
    if (this.groupNames.has(jid)) return this.groupNames.get(jid);
    try {
      const metadata = await this.sock.groupMetadata(jid);
      this.groupNames.set(jid, metadata.subject ?? '');
      return metadata.subject ?? '';
    } catch {
      return '';
    }
  }

  /** Queue a message to WhatsApp (rate limited by relay.mcToWa.minIntervalMs). */
  send(text, target) {
    const jid = target || this.config.relay.mcToWa.target;
    if (!jid || !text) return false;
    const { maxQueue } = this.config.relay.mcToWa;
    if (this.sendQueue.length >= maxQueue) {
      this.sendQueue.shift();
      this.droppedSends += 1;
      if (this.droppedSends === 1 || this.droppedSends % 50 === 0) {
        this.logger.warn(`antrean kirim penuh — ${this.droppedSends} pesan dibuang`);
      }
    }
    this.sendQueue.push({ jid, text });
    this.#drain().catch((error) => this.logger.warn(`drain gagal: ${error.message}`));
    return true;
  }

  async #drain() {
    if (this.draining) return;
    this.draining = true;
    try {
      while (this.sendQueue.length) {
        const item = this.sendQueue.shift();
        const jid = item.jid === 'me' ? (this.sock?.user?.id ?? item.jid) : item.jid;
        try {
          await this.sock.sendMessage(jid, { text: item.text });
          this.logger.info(`kirim ke WA (${jid}): ${item.text.slice(0, 140)}`);
        } catch (error) {
          this.logger.warn(`gagal kirim ke ${jid}: ${error.message}`);
        }
        await delay(Math.max(0, this.config.relay.mcToWa.minIntervalMs));
      }
    } finally {
      this.draining = false;
    }
  }

  stop() {
    this.closed = true;
    this.sendQueue.length = 0;
    try {
      this.sock?.end(undefined);
    } catch {
      // already closed
    }
    this.ready = false;
  }
}