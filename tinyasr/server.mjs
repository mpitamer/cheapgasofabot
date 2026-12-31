import { createServer } from 'node:http';
import { Worker } from 'node:worker_threads';
import { once } from 'node:events';

const limit = 2 * 1024 * 1024;
const capacity = 4;

// En modo gestionado el servicio se cierra cuando ya no quedan bots ni notas pendientes.
export async function createService({ managed = false, graceMs = 3000 } = {}) {
  const worker = new Worker(new URL('./worker.mjs', import.meta.url));
  await once(worker, 'message');
  // Un único modelo compartido. El hilo HTTP sigue disponible durante la inferencia.
  const queue = [];
  const clients = new Set();
  let active = 0;
  // El lanzador necesita tiempo para arrancar y registrar el primer bot.
  let deadline = performance.now() + 15000;

  // La primera entrada sigue en la cola mientras el motor trabaja en ella.
  function next() {
    while (queue.length && queue[0].response.destroyed) queue.shift();
    if (queue.length) worker.postMessage(queue[0].audio);
  }
  worker.on('message', result => {
    queue.shift().reply(...result);
    next();
  });
  const server = createServer({requestTimeout: 10000, headersTimeout: 5000}, async (req, response) => {
    // Los errores usan códigos estables y nunca incluyen datos de la nota.
    function reply(status, body) {
      if (response.destroyed) return;
      response.writeHead(status, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'});
      response.end(JSON.stringify(body));
    }
    if (req.method === 'GET' && req.url === '/health') {
      // Evita cerrar entre la comprobación del lanzador y el registro del nuevo PID.
      if (req.headers['x-tinyasr-starting'] === '1') deadline = Math.max(deadline, performance.now() + graceMs);
      return reply(200, {ready: true});
    }
    const registration = /^\/v1\/clients\/([1-9][0-9]{0,9})$/.exec(req.url);
    if (req.method === 'POST' && registration) {
      const pid = Number(registration[1]);
      if (pid > 2147483647 || !isRunning(pid)) return reply(400, {error: 'invalid_pid'});
      if (managed) clients.add(pid);
      return reply(200, {managed});
    }
    if (req.method !== 'POST' || req.url !== '/v1/transcribe') return reply(404, {error: 'not_found'});
    if (req.headers['content-type']?.split(';')[0] !== 'audio/ogg') return reply(415, {error: 'expected_ogg'});
    if (+req.headers['content-length'] > limit) return reply(413, {error: 'too_large'});
    // Reserva antes de leer el cuerpo. Una nota desconectada puede seguir en el motor.
    if (active >= capacity || queue.length >= capacity) return reply(503, {error: 'busy'});
    active++;
    response.once('close', () => {
      active--;
      deadline = Math.max(deadline, performance.now() + graceMs);
    });
    let size = 0;
    const chunks = [];
    try {
      for await (const chunk of req) {
        size += chunk.length;
        if (size > limit) return reply(413, {error: 'too_large'});
        chunks.push(chunk);
      }
    } catch { return reply(400, {error: 'incomplete'}); }
    if (response.destroyed) return;
    if (queue.length >= capacity) return reply(503, {error: 'busy'});
    queue.push({audio: Buffer.concat(chunks), response, reply});
    if (queue.length === 1) next();
  });
  server.maxConnections = 32;
  if (managed) {
    const timer = setInterval(() => {
      for (const pid of clients) {
        if (!isRunning(pid)) {
          clients.delete(pid);
          deadline = performance.now() + graceMs;
        }
      }
      if (!clients.size && !active && !queue.length && performance.now() >= deadline) server.close();
    }, 500);
    server.once('close', () => clearInterval(timer));
  }
  server.on('close', () => worker.terminate());
  return server;
}

// La señal 0 solo comprueba si el proceso existe, sin detenerlo.
function isRunning(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error.code === 'EPERM';
  }
}

if (import.meta.main) {
  const server = await createService({managed: process.argv.includes('--managed')});
  server.listen(Number(process.env.TINYASR_PORT || 8787), '127.0.0.1', () =>
    console.log('TinyASR disponible en http://127.0.0.1:' + server.address().port));
}
