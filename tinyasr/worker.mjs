import { spawnSync } from 'node:child_process';
import { parentPort } from 'node:worker_threads';
import { recognize, sampleRate, bytesPerSecond } from './engine.mjs';

if (spawnSync('ffmpeg', ['-version'], {windowsHide: true}).status !== 0)
  throw new Error('Falta FFmpeg en PATH');

const maxSeconds = 30;

// Decodifica un segundo extra para distinguir una nota demasiado larga de una de 30 s exactos.
function transcribe(audio) {
  const {status, stdout} = spawnSync('ffmpeg', [
    '-v', 'error', '-xerror', '-protocol_whitelist', 'pipe', '-f', 'ogg', '-i', 'pipe:0',
    '-map', '0:a:0', '-t', String(maxSeconds + 1), '-ac', '1', '-ar', String(sampleRate), '-f', 'f32le', 'pipe:1'
  ], {input: audio, timeout: 5000, maxBuffer: (maxSeconds + 2) * bytesPerSecond, windowsHide: true});
  if (status !== 0 || !stdout.length) return [422, {error: 'invalid_audio'}];
  if (stdout.length > maxSeconds * bytesPerSecond) return [413, {error: 'too_long'}];
  let words = recognize(stdout);
  // El detector puede descartar una palabra aislada que ocupa toda la nota.
  if (!words.length && stdout.length <= 3 * bytesPerSecond) {
    const margin = Buffer.alloc(bytesPerSecond / 4); // 250 ms de silencio a 16 kHz, float32
    words = recognize(Buffer.concat([margin, stdout, margin]));
  }
  const text = words.map(word => word.text).join(' ').trim();
  return [200, {text}];
}

// Devuelve una respuesta por nota, incluso si falla el motor, para no bloquear la cola HTTP.
parentPort.on('message', audio => {
  try {
    parentPort.postMessage(transcribe(audio));
  } catch {
    parentPort.postMessage([500, {error: 'recognition_failed'}]);
  }
});
parentPort.postMessage('ready');
