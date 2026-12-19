import { EventEmitter } from 'node:events';
import WebSocket from 'ws';
import { baseUrl, connectionList, isMulti, websocketUrl } from './config.js';

/**
 * WaMC transport: WebSocket event stream + REST calls.
 *
 * Events: 'open' · 'event' (parsed WaMC event) · 'close' · 'reconnect' · 'error'
 */
export class WaMcClient extends EventEmitter {
  /**
   * @param {object} args.config konfigurasi global (heartbeat, reconnect, label)
   * @param {object} args.logger logger induk
   * @param {object} [args.connection] koneksi target (name/host/port/secure/token).
   *   Default: satu koneksi dari wamc.host/port/secure/token.
   */
  constructor({ config, logger, connection }) {
    super();
    this.config = config;
    this.connection = connection ?? connectionList(config)[0];
    const label = this.connection?.name && isMulti(config) ? `wamc:${this.connection.name}` : 'wamc';
    this.logger = logger.child(label);
    this.ws = null;
    this.closed = false;
    this.connected = false;
    this.retry = 0;
    this.reconnectTimer = null;
    this.heartbeatTimer = null;
    this.lastPongAt = 0;
    this.eventsReceived = 0;
  }

  get name() {
    return this.connection?.name ?? 'WaMC';
  }

  start() {
    this.closed = false;
    this.connect();
  }

  connect() {
    const url = websocketUrl(this.connection);
    const ws = new WebSocket(url, {
      headers: { 'X-WaMC-Token': this.connection.token },
    });
    this.ws = ws;

    ws.on('open', () => {
      this.connected = true;
      this.retry = 0;
      this.lastPongAt = Date.now();
      this.logger.info(`terhubung ke WaMC (${url})`);
      this.#startHeartbeat();
      this.emit('open');
    });

    ws.on('message', (raw) => this.#onMessage(raw));

    ws.on('close', (code, reason) => {
      const wasConnected = this.connected;
      this.connected = false;
      this.#stopHeartbeat();
      if (this.closed) return;
      const detail = reason?.length ? reason.toString() : 'close';
      this.logger.warn(`terputus dari WaMC (${code} ${detail})`);
      if (wasConnected) this.emit('close');
      this.#scheduleReconnect();
    });

    ws.on('error', (error) => {
      this.logger.warn(`WS error: ${error.message}`);
      this.emit('error', error);
    });
  }

  #onMessage(raw) {
    let event;
    try {
      event = JSON.parse(raw.toString('utf8'));
    } catch {
      this.logger.warn(`payload tidak valid: ${raw.toString('utf8').slice(0, 200)}`);
      return;
    }

    if (event.type === 'pong') {
      this.lastPongAt = Date.now();
      return;
    }
    if (event.type === 'hello') {
      this.logger.info(`handshake diterima (${event.data?.plugin} ${event.data?.version})`);
      return;
    }
    if (!event.type) return;

    this.eventsReceived += 1;
    this.emit('event', event);
  }

  #startHeartbeat() {
    this.#stopHeartbeat();
    const interval = Math.max(5000, this.config.wamc.heartbeatMs);
    this.heartbeatTimer = setInterval(() => {
      if (!this.connected) return;
      const stale = Date.now() - this.lastPongAt;
      if (stale > interval * 3) {
        this.logger.warn('tidak ada pong — memaksa reconnect');
        try {
          this.ws?.terminate();
        } catch {
          // already gone
        }
        return;
      }
      this.#send({ type: 'ping' });
    }, interval);
    this.heartbeatTimer.unref?.();
  }

  #stopHeartbeat() {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  #send(payload) {
    if (!this.connected || this.ws?.readyState !== WebSocket.OPEN) return false;
    this.ws.send(JSON.stringify(payload));
    return true;
  }

  #scheduleReconnect() {
    if (this.closed || this.reconnectTimer) return;
    const { initialMs, maxMs } = this.config.wamc.reconnect;
    const delay = Math.min(initialMs * 2 ** this.retry, maxMs);
    this.retry += 1;
    this.logger.info(`coba lagi dalam ${Math.round(delay / 1000)}s (percobaan ke-${this.retry})`);
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      if (!this.closed) this.connect();
    }, delay);
    this.reconnectTimer.unref?.();
  }

  /** POST /webhook — WhatsApp message into Minecraft. */
  async postWebhook(payload) {
    const url = `${baseUrl(this.connection)}/webhook`;
    const response = await fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-WaMC-Token': this.connection.token,
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(15000),
    });
    const text = await response.text();
    if (!response.ok) {
      throw new Error(`WaMC /webhook HTTP ${response.status}: ${text.slice(0, 300)}`);
    }
    try {
      return JSON.parse(text);
    } catch {
      return { ok: true, raw: text };
    }
  }

  /** GET /api/v1/status (used by --test). */
  async getStatus() {
    const url = `${baseUrl(this.connection)}/api/v1/status`;
    const response = await fetch(url, {
      headers: { 'X-WaMC-Token': this.connection.token },
      signal: AbortSignal.timeout(15000),
    });
    const text = await response.text();
    if (!response.ok) throw new Error(`WaMC /api/v1/status HTTP ${response.status}: ${text.slice(0, 300)}`);
    return JSON.parse(text);
  }

  stop() {
    this.closed = true;
    this.#stopHeartbeat();
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    try {
      this.ws?.close(1000, 'bot shutdown');
    } catch {
      // already closed
    }
    this.connected = false;
  }
}