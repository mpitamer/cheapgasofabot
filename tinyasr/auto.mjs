import { execFileSync, spawn } from 'node:child_process';
import { setTimeout as wait } from 'node:timers/promises';

const port = Number(process.env.TINYASR_PORT?.trim() || 8787);
const base = `http://127.0.0.1:${port}`;

// Solo una conexión rechazada indica que se puede intentar iniciar otro servicio.
async function ready() {
  try {
    const response = await fetch(base + '/health', {
      headers: {'X-TinyASR-Starting': '1'}, signal: AbortSignal.timeout(1000), redirect: 'error'
    });
    if (response.ok && (await response.json()).ready === true) return true;
    throw new Error(`El puerto ${port} no responde como TinyASR.`);
  } catch (error) {
    if (error.cause?.code === 'ECONNREFUSED') return false;
    throw error;
  }
}

// Vuelve a comprobar el puerto tras instalar por si otro bot se ha adelantado.
async function start() {
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('TINYASR_PORT no válido.');
  if (await ready()) {
    console.log(`TinyASR ya disponible en el puerto ${port}.`);
    return;
  }
  console.log('Preparando TinyASR...');
  const env = {...process.env, TINYASR_PORT: String(port)};
  delete env.TELEGRAM_BOT_TOKEN;
  const options = { cwd: import.meta.dirname, windowsHide: true, env };
  execFileSync(process.execPath, ['setup.mjs'], { ...options, stdio: 'inherit', timeout: 120000 });
  if (await ready()) return;

  const child = spawn(process.execPath, ['server.mjs', '--managed'], {
    ...options, detached: true, stdio: 'ignore'
  });
  let failure;
  child.on('error', error => { failure = error; });
  child.unref();
  for (let attempt = 0; attempt < 60; attempt++) {
    await wait(250);
    if (await ready()) {
      console.log(`TinyASR disponible en el puerto ${port}.`);
      return;
    }
    if (failure) throw failure;
    if (child.exitCode !== null || child.signalCode !== null) break;
  }
  throw new Error('Comprueba FFmpeg y ejecuta tinyasr/iniciar.bat para ver el error.');
}

// Registra el proceso del bot para que el servidor detecte también cierres inesperados.
async function register(pid) {
  const response = await fetch(`${base}/v1/clients/${pid}`, {
    method: 'POST', signal: AbortSignal.timeout(2000), redirect: 'error'
  });
  if (response.status === 404) {
    console.warn('TinyASR anterior sin cierre automatico. Reinicia el servicio para actualizarlo.');
    return;
  }
  if (!response.ok) throw new Error('No se pudo registrar el bot en TinyASR.');
  await response.json();
}

// Con -- se vigila el proceso real del bot. Sin argumentos se registra el proceso que nos llama.
const command = process.argv[2] === '--' ? process.argv.slice(3) : [];
let available = false;
try {
  await start();
  available = true;
} catch (error) {
  console.error('TinyASR:', error.message);
  if (!command.length) process.exitCode = 1;
  else console.warn('El bot continuara sin voz.');
}

if (command.length) {
  // Si el puerto no era de TinyASR, no le enviamos las notas del usuario.
  const env = {...process.env, TINYASR_PORT: available ? String(port) : '0'};
  const bot = spawn(command[0], command.slice(1), {stdio: 'inherit', env});
  bot.on('error', error => {
    console.error('No se pudo iniciar el bot:', error.message);
    process.exitCode = 1;
  });
  bot.on('exit', code => { process.exitCode = code ?? 1; });
  if (available && bot.pid) await register(bot.pid).catch(error => console.warn(error.message));
} else if (available) {
  await register(process.ppid);
}
