import { gunzipSync } from 'node:zlib';
import { read } from './setup.mjs';

// FFmpeg entrega muestras mono en coma flotante de 32 bits.
export const sampleRate = 16000;
const sampleBytes = Float32Array.BYTES_PER_ELEMENT;
export const bytesPerSecond = sampleRate * sampleBytes;
const chunkBytes = 5 * bytesPerSecond;

const { instance } = await WebAssembly.instantiate(read('tinyasr.wasm'), {env: {now: () => performance.now()}});
const x = instance.exports;
// La memoria puede crecer en cada llamada al motor. Renovar la vista al acceder.
function put(bytes) {
  const ptr = x.tinyasr_alloc(bytes.length);
  new Uint8Array(x.memory.buffer, ptr, bytes.length).set(bytes);
  return [ptr, bytes.length];
}

// Lee una cadena terminada en cero sin copiar toda la memoria del modelo.
function string(ptr) {
  const bytes = Buffer.from(x.memory.buffer);
  return bytes.toString('utf8', ptr, bytes.indexOf(0, ptr));
}
const error = x.tinyasr_alloc(512);
const language = put(Buffer.from('es\0'))[0];

// El modelo y el detector de voz se cargan una sola vez por trabajador.
function load() {
  const model = put(gunzipSync(read('model.gz')));
  const vad = put(gunzipSync(read('vad.gz')));
  const handle = x.tinyasr_load(...model, ...vad, error, 512);
  x.tinyasr_dealloc(...model);
  x.tinyasr_dealloc(...vad);
  if (!handle) throw new Error(string(error));
  return handle;
}
const model = load();

// Cada nota tiene su propio estado de reconocimiento y se procesa en bloques de cinco segundos.
export function recognize(pcm) {
  const file = x.tinyasr_file_new(model, language, 0, error, 512);
  if (!file) throw new Error(string(error));
  const words = [];
  // Un bloque puede producir varios segmentos o ninguno hasta que se indique el final.
  function drain() {
    for (let p; (p = x.tinyasr_file_next(file));)
      words.push(...JSON.parse(string(p)));
  }
  try {
    for (let offset = 0; offset < pcm.length; offset += chunkBytes) {
      const chunk = put(pcm.subarray(offset, offset + chunkBytes));
      try {
        x.tinyasr_file_push(file, chunk[0], chunk[1] / sampleBytes);
      } finally {
        x.tinyasr_dealloc(...chunk);
      }
      drain();
    }
    x.tinyasr_file_finish(file);
    drain();
    return words;
  } finally {
    x.tinyasr_file_free(file);
  }
}
