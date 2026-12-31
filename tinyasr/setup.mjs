import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const models = 'https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/';
const files = {
  'tinyasr.wasm': ['https://raw.githubusercontent.com/dkaraush/tinyasr/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/web/tinyasr.wasm',
    'feaf674f85b66ff80243397f3c10f103d5eef92ffae277490601ea45af2eb0e7'],
  'model.gz': [models + 'en-es-it-pt.tzf.gz', '7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20'],
  'vad.gz': [models + 'silero_vad.onnx.gz', '4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13']
};
const dir = new URL('./runtime/', import.meta.url);

// Comprueba la versión fijada antes de guardar o usar un archivo.
function verify(name, data) {
  if (createHash('sha256').update(data).digest('hex') !== files[name][1])
    throw new Error('SHA-256 incorrecto: ' + name);
  return data;
}

// El motor solo lee archivos locales verificados. Las descargas se hacen en la instalación.
export function read(name) {
  return verify(name, readFileSync(new URL(name, dir)));
}
if (import.meta.main) {
  mkdirSync(dir, {recursive: true});
  for (const [name, [url]] of Object.entries(files)) {
    try { read(name); continue; } catch { /* Descargar si falta o está dañado. */ }
    console.log('Descargando', name);
    const response = await fetch(url);
    if (!response.ok) throw new Error('HTTP ' + response.status);
    writeFileSync(new URL(name, dir), verify(name, Buffer.from(await response.arrayBuffer())));
  }
}
