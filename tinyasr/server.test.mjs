import { request } from 'node:http';
import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { execFileSync, spawn } from 'node:child_process';
import { setTimeout as wait } from 'node:timers/promises';
import { createService } from './server.mjs';

test('API local con FFmpeg y TinyASR reales', async t => {
  const server = await createService();
  t.after(() => server.close());
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const base = 'http://127.0.0.1:' + server.address().port;
  const manual = await fetch(base + '/v1/clients/' + process.pid, {method: 'POST'});
  assert.deepEqual(await manual.json(), {managed: false});
  const post = (body, type = 'audio/ogg') => fetch(base + '/v1/transcribe', {
    method: 'POST', headers: {'Content-Type': type}, body
  });
  const silence = seconds => execFileSync('ffmpeg', [
    '-v', 'error', '-f', 'lavfi', '-i', 'anullsrc=r=48000:cl=mono', '-t', String(seconds),
    '-c:a', 'libopus', '-f', 'ogg', 'pipe:1'
  ], {windowsHide: true});
  assert.deepEqual(await (await fetch(base + '/health')).json(), {ready: true});
  assert.equal((await post('bad', 'text/plain')).status, 415);
  assert.equal((await post('bad')).status, 422);
  assert.equal((await post(Buffer.alloc(2097153))).status, 413);
  assert.equal((await post(silence(31))).status, 413);
  const responses = await Promise.all([post(silence(1)), post(silence(1))]);
  for (const response of responses) assert.deepEqual(await response.json(), {text: ''});
});

test('rechaza la quinta nota mientras se están subiendo las cuatro primeras', {timeout: 10000}, async t => {
  const server = await createService();
  t.after(() => server.close());
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const url = 'http://127.0.0.1:' + server.address().port + '/v1/transcribe';
  const options = {method: 'POST', headers: {'Content-Type': 'audio/ogg'}};
  for (let i = 0; i < 4; i++) {
    const received = once(server, 'request');
    const req = request(url, options);
    req.on('error', () => {}); // La prueba corta expresamente las subidas pendientes.
    t.after(() => req.destroy());
    req.write('inicio');
    await received;
  }
  const response = await fetch(url, {...options, body: 'quinta'});
  assert.equal(response.status, 503);
  assert.deepEqual(await response.json(), {error: 'busy'});
});

test('el último bot cierra el servicio compartido incluso si termina de golpe', {timeout: 10000}, async t => {
  const server = await createService({managed: true, graceMs: 200});
  t.after(() => server.close());
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const base = 'http://127.0.0.1:' + server.address().port;
  const register = pid => fetch(base + '/v1/clients/' + pid, {method: 'POST'});
  assert.equal((await register(0)).status, 404);
  const clients = [];
  for (let i = 0; i < 2; i++) {
    const bot = spawn(process.execPath, ['-e', 'process.stdin.resume()'], {windowsHide: true});
    t.after(() => { if (bot.exitCode === null && bot.signalCode === null) bot.kill(); });
    await once(bot, 'spawn');
    assert.deepEqual(await (await register(bot.pid)).json(), {managed: true});
    clients.push(bot);
  }
  const firstExit = once(clients[0], 'exit');
  clients[0].stdin.end();
  await firstExit;
  await wait(1300);
  assert.equal((await fetch(base + '/health')).status, 200);
  const closed = once(server, 'close');
  clients[1].kill();
  await closed;
  assert.equal(server.listening, false);
});
