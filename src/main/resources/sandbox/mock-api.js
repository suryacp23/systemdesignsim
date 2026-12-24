const http = require('node:http');
const net = require('node:net');
const crypto = require('node:crypto');

const port = Number(process.env.PORT || 8080);
const serviceName = process.env.SERVICE_NAME || 'api';
const delayMs = Number(process.env.PROCESSING_TIME_MS || 20);
const errorRate = Number(process.env.ERROR_RATE || 0);
const downstreamUrls = (process.env.DOWNSTREAM_URLS || '')
  .split(',')
  .map((u) => u.trim())
  .filter(Boolean);

const pgUser = process.env.POSTGRES_USER || 'sim_user';
const pgPass = process.env.POSTGRES_PASSWORD || '';
const pgDb = process.env.POSTGRES_DB || 'sim_db';
const rabbitUser = process.env.RABBITMQ_USER || 'sim_queue';
const rabbitPass = process.env.RABBITMQ_PASS || '';

let rabbitQueueDeclared = false;
let pgSchemaPromise = null;
let reqSeq = 0;

function probeTcp(host, targetPort, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const socket = net.createConnection({ host, port: targetPort });
    const done = (ok) => {
      socket.destroy();
      resolve(ok);
    };
    socket.setTimeout(timeoutMs);
    socket.once('connect', () => done(true));
    socket.once('timeout', () => done(false));
    socket.once('error', () => done(false));
  });
}

// --- Real Redis RESP2 client (GET -> SET EX on miss) ---
function encodeResp(...args) {
  let out = `*${args.length}\r\n`;
  for (const arg of args) {
    const buf = Buffer.from(String(arg), 'utf8');
    out += `$${buf.length}\r\n${buf.toString('utf8')}\r\n`;
  }
  return out;
}

function redisCommand(host, targetPort, cmdArgs, timeoutMs = 1500) {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ host, port: targetPort });
    let data = '';
    let settled = false;
    const finish = (err, val) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      if (err) reject(err);
      else resolve(val);
    };
    socket.setTimeout(timeoutMs);
    socket.once('timeout', () => finish(new Error('redis_timeout')));
    socket.once('error', (err) => finish(err));
    socket.once('connect', () => socket.write(encodeResp(...cmdArgs)));
    socket.on('data', (chunk) => {
      data += chunk.toString('utf8');
      if (data.endsWith('\r\n')) finish(null, data);
    });
  });
}

async function callRedis(host, targetPort, key) {
  const getResp = await redisCommand(host, targetPort, ['GET', key]);
  if (getResp.startsWith('$-1')) {
    const value = JSON.stringify({ service: serviceName, ts: Date.now() });
    await redisCommand(host, targetPort, ['SET', key, value, 'EX', '15']);
    return { target: `${host}:${targetPort}`, op: 'REDIS_MISS_SET', ok: true, status: 200 };
  }
  return { target: `${host}:${targetPort}`, op: 'REDIS_HIT', ok: true, status: 200 };
}

// --- Real Postgres v3 wire client with SCRAM-SHA-256 auth ---
function pgMsg(typeChar, payload) {
  const len = payload.length + 4;
  const buf = Buffer.alloc(1 + len);
  buf[0] = typeChar.charCodeAt(0);
  buf.writeInt32BE(len, 1);
  payload.copy(buf, 5);
  return buf;
}

function pgStartup(user, database) {
  const pairs = Buffer.from(`user\0${user}\0database\0${database}\0\0`, 'utf8');
  const buf = Buffer.alloc(8 + pairs.length);
  buf.writeInt32BE(8 + pairs.length, 0);
  buf.writeInt32BE(196608, 4); // protocol 3.0
  pairs.copy(buf, 8);
  return buf;
}

function scramHi(password, salt, iterations) {
  return crypto.pbkdf2Sync(password, salt, iterations, 32, 'sha256');
}

function xorBuf(a, b) {
  const out = Buffer.alloc(a.length);
  for (let i = 0; i < a.length; i++) out[i] = a[i] ^ b[i];
  return out;
}

function runPgQuery(host, targetPort, user, password, database, sql, timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ host, port: targetPort });
    let buf = Buffer.alloc(0);
    let settled = false;
    let clientNonce = '';
    let clientFirstBare = '';
    let serverSignature = null;
    let querySent = false;
    let rowText = '';

    const finish = (err, val) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      if (err) reject(err);
      else resolve(val);
    };

    const sendQuery = () => {
      if (querySent) return;
      querySent = true;
      const q = Buffer.from(`${sql}\0`, 'utf8');
      socket.write(pgMsg('Q', q));
    };

    socket.setTimeout(timeoutMs);
    socket.once('timeout', () => finish(new Error('pg_timeout')));
    socket.once('error', (err) => finish(err));
    socket.once('connect', () => socket.write(pgStartup(user, database)));

    socket.on('data', (chunk) => {
      buf = Buffer.concat([buf, chunk]);
      while (buf.length >= 5) {
        const type = String.fromCharCode(buf[0]);
        const len = buf.readInt32BE(1);
        if (buf.length < 1 + len) break;
        const body = buf.subarray(5, 1 + len);
        buf = buf.subarray(1 + len);

        if (type === 'E') {
          return finish(new Error('pg_error:' + body.toString('utf8').replace(/\0/g, ' ').trim()));
        }
        if (type === 'R') {
          const authCode = body.readInt32BE(0);
          if (authCode === 0) {
            // AuthenticationOk
          } else if (authCode === 10) {
            // AuthenticationSASL -> SCRAM-SHA-256
            clientNonce = crypto.randomBytes(18).toString('base64');
            clientFirstBare = `n=,r=${clientNonce}`;
            const clientFirst = Buffer.from(`n,,${clientFirstBare}`, 'utf8');
            const mech = Buffer.from('SCRAM-SHA-256\0', 'utf8');
            const lenBuf = Buffer.alloc(4);
            lenBuf.writeInt32BE(clientFirst.length, 0);
            socket.write(pgMsg('p', Buffer.concat([mech, lenBuf, clientFirst])));
          } else if (authCode === 11) {
            // AuthenticationSASLContinue
            const serverFirst = body.subarray(4).toString('utf8');
            const parts = Object.fromEntries(
              serverFirst.split(',').map((kv) => [kv[0], kv.slice(2)])
            );
            const salt = Buffer.from(parts.s, 'base64');
            const iterations = Number(parts.i);
            const salted = scramHi(password, salt, iterations);
            const clientKey = crypto.createHmac('sha256', salted).update('Client Key').digest();
            const storedKey = crypto.createHash('sha256').update(clientKey).digest();
            const clientFinalNoProof = `c=biws,r=${parts.r}`;
            const authMessage = `${clientFirstBare},${serverFirst},${clientFinalNoProof}`;
            const clientSig = crypto.createHmac('sha256', storedKey).update(authMessage).digest();
            const proof = xorBuf(clientKey, clientSig).toString('base64');
            const serverKey = crypto.createHmac('sha256', salted).update('Server Key').digest();
            serverSignature = crypto.createHmac('sha256', serverKey).update(authMessage).digest('base64');
            socket.write(pgMsg('p', Buffer.from(`${clientFinalNoProof},p=${proof}`, 'utf8')));
          } else if (authCode === 12) {
            // AuthenticationSASLFinal
            const serverFinal = body.subarray(4).toString('utf8');
            if (serverSignature && !serverFinal.includes(`v=${serverSignature}`)) {
              return finish(new Error('pg_scram_verify_failed'));
            }
          }
        } else if (type === 'D') {
          const cols = body.readInt16BE(0);
          if (cols > 0) {
            const colLen = body.readInt32BE(2);
            if (colLen > 0) {
              rowText = body.subarray(6, 6 + colLen).toString('utf8');
            }
          }
        } else if (type === 'Z') {
          if (!querySent) {
            sendQuery();
          } else {
            socket.write(pgMsg('X', Buffer.alloc(0)));
            return finish(null, rowText);
          }
        }
      }
    });
  });
}

async function ensurePgSchema(host, targetPort) {
  if (!pgSchemaPromise) {
    pgSchemaPromise = runPgQuery(
      host,
      targetPort,
      pgUser,
      pgPass,
      pgDb,
      'CREATE TABLE IF NOT EXISTS sim_hits (id serial primary key, svc text, created_at timestamptz default now());'
    ).catch((err) => {
      // If another API replica created the table concurrently, Postgres returns 23505 — treat as ready.
      if (String(err.message || '').includes('23505')) return;
      pgSchemaPromise = null;
      throw err;
    });
  }
  return pgSchemaPromise;
}

async function callPostgres(host, targetPort) {
  await ensurePgSchema(host, targetPort);
  const safeSvc = serviceName.replace(/[^a-z0-9_-]/gi, '');
  const sql = `INSERT INTO sim_hits (svc) VALUES ('${safeSvc}'); SELECT count(*) FROM sim_hits;`;
  const count = await runPgQuery(host, targetPort, pgUser, pgPass, pgDb, sql);
  return { target: `${host}:${targetPort}`, op: `PG_INSERT_COUNT=${count || '1'}`, ok: true, status: 200 };
}

// --- Real RabbitMQ HTTP Management API (declare queue + publish message) ---
async function callRabbitMq(host, targetPort) {
  const auth = Buffer.from(`${rabbitUser}:${rabbitPass}`).toString('base64');
  const headers = {
    authorization: `Basic ${auth}`,
    'content-type': 'application/json',
  };
  const mgmtBase = `http://${host}:15672`;
  let rmqErr = '';
  try {
    if (!rabbitQueueDeclared) {
      const qRes = await fetch(`${mgmtBase}/api/queues/%2F/sim_events`, {
        method: 'PUT',
        headers,
        body: JSON.stringify({ auto_delete: false, durable: true }),
        signal: AbortSignal.timeout(2500),
      });
      if (qRes.ok || qRes.status === 204) {
        rabbitQueueDeclared = true;
      } else {
        rmqErr = `q=${qRes.status}`;
      }
    }
    const pubRes = await fetch(`${mgmtBase}/api/exchanges/%2F/amq.default/publish`, {
      method: 'POST',
      headers,
      body: JSON.stringify({
        properties: {},
        routing_key: 'sim_events',
        payload: JSON.stringify({ service: serviceName, ts: Date.now() }),
        payload_encoding: 'string',
      }),
      signal: AbortSignal.timeout(2500),
    });
    if (pubRes.ok) {
      return { target: `${host}:${targetPort}`, op: 'RMQ_PUBLISH', ok: true, status: 200 };
    }
    rmqErr = `pub=${pubRes.status}`;
  } catch (err) {
    rmqErr = String(err.message || err);
  }
  const ok = await probeTcp(host, targetPort);
  return { target: `${host}:${targetPort}`, op: 'AMQP_TCP', ok, status: ok ? 200 : 503, error: rmqErr };
}

async function callDownstream(urlStr) {
  if (urlStr.startsWith('http://') || urlStr.startsWith('https://')) {
    const res = await fetch(urlStr, { signal: AbortSignal.timeout(2000) });
    return { target: urlStr, op: 'HTTP', ok: res.ok, status: res.status };
  }
  if (urlStr.startsWith('redis://')) {
    const [host, rawPort] = urlStr.slice('redis://'.length).split(':');
    const key = `sim:hot:${reqSeq % 5}`; // 5 hot keys so real cache hits occur!
    return callRedis(host, Number(rawPort || 6379), key);
  }
  if (urlStr.startsWith('pg://')) {
    const [host, rawPort] = urlStr.slice('pg://'.length).split(':');
    return callPostgres(host, Number(rawPort || 5432));
  }
  if (urlStr.startsWith('amqp://')) {
    const [host, rawPort] = urlStr.slice('amqp://'.length).split(':');
    return callRabbitMq(host, Number(rawPort || 5672));
  }
  const [host, rawPort] = urlStr.split(':');
  const ok = await probeTcp(host, Number(rawPort || 80));
  return { target: urlStr, op: 'TCP', ok, status: ok ? 200 : 503 };
}

const server = http.createServer(async (req, res) => {
  if (req.url === '/health') {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ status: 'ok', service: serviceName }));
    return;
  }

  reqSeq += 1;
  const reqStart = Date.now();
  await new Promise((r) => setTimeout(r, delayMs));
  if (Math.random() < errorRate) {
    console.log(`[${new Date().toISOString()}] ${req.method} ${req.url} -> 503 (${Date.now() - reqStart}ms) simulated_failure`);
    res.writeHead(503, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: 'simulated_failure', service: serviceName }));
    return;
  }

  const results = [];
  for (const url of downstreamUrls) {
    try {
      results.push(await callDownstream(url));
    } catch (err) {
      results.push({ target: url, op: 'ERR', ok: false, status: 503, error: String(err.message || err) });
    }
  }

  const failed = results.some((r) => !r.ok);
  const status = failed ? 502 : 200;
  const summary = results.map((r) => `${r.target}:${r.op}:${r.status || 'ERR'}${r.error ? `(${r.error})` : ''}`).join(',');
  console.log(`[${new Date().toISOString()}] ${req.method} ${req.url} -> ${status} (${Date.now() - reqStart}ms)${summary ? ` downstream=[${summary}]` : ''}`);
  res.writeHead(status, { 'content-type': 'application/json' });
  res.end(JSON.stringify({ service: serviceName, delayMs, downstream: results }));
});

server.listen(port, '0.0.0.0', () => {
  console.log(`${serviceName} listening on :${port}`);
});
