// Node.js interop probe used by NodeInteropTest.
// Uses only built-ins (global WebSocket + fetch, Node >= 22) so it needs no dependencies.
// Exit codes: 0 ok · 1 failure · 2 timeout · 3 environment does not support it (skip test)

const port = process.argv[2];
const token = process.argv[3];

if (typeof WebSocket === 'undefined' || typeof fetch === 'undefined') {
  console.error('Node ini tidak punya WebSocket/fetch global');
  process.exit(3);
}

const base = `http://127.0.0.1:${port}`;
const ws = new WebSocket(`ws://127.0.0.1:${port}/ws?token=${encodeURIComponent(token)}`);
const timer = setTimeout(() => {
  console.error('TIMEOUT');
  process.exit(2);
}, 8000);

let step = 0;

ws.addEventListener('open', () => {
  console.log('OPEN');
  ws.send('ping');
});

ws.addEventListener('message', async (event) => {
  const data = String(event.data);
  console.log('WS', data);

  if (step === 0 && data.includes('"pong"')) {
    step = 1;
    ws.send('halo dari node');
    return;
  }
  if (step === 1 && data.includes('halo dari node')) {
    step = 2;
    try {
      const response = await fetch(`${base}/webhook`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-WaMC-Token': token },
        body: JSON.stringify({ sender: '628', senderName: 'Node', message: 'dari node' }),
      });
      const text = await response.text();
      console.log('WEBHOOK', response.status, text);

      const unauthorized = await fetch(`${base}/api/v1/status`);
      console.log('NOAUTH', unauthorized.status);

      ws.close();
      clearTimeout(timer);
      process.exit(response.status === 200 && unauthorized.status === 401 ? 0 : 1);
    } catch (error) {
      console.error('FETCH_ERROR', error.message);
      process.exit(1);
    }
  }
});

ws.addEventListener('error', () => {
  console.error('WS_ERROR');
  process.exit(1);
});
