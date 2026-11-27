import Keycloak from './vendor/keycloak-26.2.5/keycloak.js';

const loginButton = document.querySelector('#account-button');
const logoutButton = document.querySelector('#logout-button');
const username = document.querySelector('#signed-in-user');
let keycloak;
let ready;

function message(text) {
  const toast = document.querySelector('#toast');
  toast.textContent = text;
  toast.hidden = false;
  setTimeout(() => { toast.hidden = true; }, 6000);
}

function render(user) {
  loginButton.hidden = Boolean(user);
  logoutButton.hidden = !user;
  username.hidden = !user;
  username.textContent = user?.displayName || user?.username || '';
}

async function request(path, options = {}) {
  await ready;
  if (!keycloak?.authenticated) throw new Error('Войди в студию, чтобы продолжить.');
  if (!path.startsWith('/api/')) throw new Error('Неверный адрес запроса.');
  try { await keycloak.updateToken(30); }
  catch {
    keycloak.clearToken(); render(null);
    throw new Error('Время входа истекло. Войди ещё раз.');
  }
  const headers = new Headers(options.headers);
  headers.set('Authorization', `Bearer ${keycloak.token}`);
  // Bearer tokens remain in adapter memory; no authentication cookies or localStorage.
  const response = await fetch(path, { ...options, headers, credentials: 'omit', cache: 'no-store' });
  if (response.status === 401) {
    keycloak.clearToken(); render(null);
    throw new Error('Время входа истекло. Войди ещё раз.');
  }
  if (response.status === 403) throw new Error('У аккаунта нет доступа к студии.');
  return response;
}

async function errorMessage(response) {
  const contentType = response.headers.get('content-type') || '';
  if (!contentType.includes('json')) return null;
  try {
    const payload = await response.json();
    if (payload == null) return null;
    if (typeof payload === 'string') return payload;
    const candidates = [payload.message, payload.errorMessage, payload.detail, payload.error];
    return candidates.find((value) => typeof value === 'string' && value.trim()) || null;
  } catch {
    return null;
  }
}

// Авторизованный GET с разбором JSON; при ошибке — сообщение из тела ответа.
async function requestJson(path, options = {}) {
  const response = await request(path, options);
  if (!response.ok) throw new Error((await errorMessage(response)) || `Запрос не удался (${response.status}).`);
  return response.json();
}

// Авторизованный GET бинарного файла (GLB модели) в виде Blob.
async function requestBlob(path) {
  const response = await request(path, { cache: 'no-store' });
  if (!response.ok) throw new Error((await errorMessage(response)) || `Не удалось загрузить модель (${response.status}).`);
  return response.blob();
}

// Multipart POST с полем `file` и Bearer-токеном; Content-Type выставляет браузер.
async function uploadMultipart(path, file) {
  if (!file) throw new Error('Фотография не выбрана.');
  const form = new FormData();
  form.append('file', file, file.name);
  const response = await request(path, { method: 'POST', body: form });
  if (!response.ok) throw new Error((await errorMessage(response)) || `Не удалось загрузить фотографию (${response.status}).`);
  return response.json();
}

// Текст ошибки из тела ответа: JSON-сообщение, а если тело не JSON —
// обычный текст (например, 400/413 при загрузке фото).
async function responseErrorText(response) {
  const message = await errorMessage(response);
  if (message) return message;
  try {
    const text = await response.text();
    if (text && text.trim()) return text.trim();
  } catch {
    // тело недоступно — вернём null
  }
  return null;
}

// Multipart POST с полем `files` (несколько частей, до 8 фото) и Bearer-токеном;
// Content-Type выставляет браузер. При 400/413 ошибка — текстом из тела ответа.
// Третий необязательный параметр fields — дополнительные form-поля (например, quality).
async function uploadMultipartMulti(path, files, fields = {}) {
  if (!Array.isArray(files) || files.length === 0) throw new Error('Фотографии не выбраны.');
  if (files.length > 8) throw new Error('Можно загрузить не больше 8 фотографий.');
  const form = new FormData();
  for (const file of files) form.append('files', file, file.name);
  if (fields && typeof fields === 'object') {
    for (const [key, value] of Object.entries(fields)) {
      if (value !== undefined && value !== null && value !== '') form.append(key, String(value));
    }
  }
  const response = await request(path, { method: 'POST', body: form });
  if (!response.ok) {
    const text = await responseErrorText(response);
    throw new Error(text || `Не удалось загрузить фотографии (${response.status}).`);
  }
  return response.json();
}

async function initialize() {
  const response = await fetch('/api/auth/config', { credentials: 'omit', cache: 'no-store' });
  if (!response.ok) throw new Error('Не удалось загрузить настройки входа.');
  const config = await response.json();
  const issuer = new URL(config.issuerUri);
  const split = issuer.pathname.lastIndexOf('/realms/');
  if (split < 0) throw new Error('Не удалось настроить вход в студию.');
  const realm = decodeURIComponent(issuer.pathname.slice(split + '/realms/'.length));
  issuer.pathname = issuer.pathname.slice(0, split);
  keycloak = new Keycloak({ url: issuer.toString(), realm, clientId: config.clientId });
  await keycloak.init({ pkceMethod: 'S256', checkLoginIframe: false, responseMode: 'query',
    redirectUri: `${window.location.origin}/` });
  keycloak.onAuthLogout = () => { render(null); window.dispatchEvent(new Event('waifu:logout')); };
  keycloak.onTokenExpired = () => keycloak.updateToken(30).catch(() => {
    keycloak.clearToken(); render(null); message('Время входа истекло. Войди ещё раз.');
  });
  return keycloak.authenticated;
}

ready = initialize();
ready.then(async (authenticated) => {
  window.dispatchEvent(new CustomEvent('waifu:auth', { detail: { authenticated: Boolean(authenticated) } }));
  if (!authenticated) { render(null); return; }
  const response = await request('/api/me');
  if (!response.ok) throw new Error('Не удалось открыть профиль. Попробуй ещё раз.');
  render(await response.json());
}).catch(() => {
  window.dispatchEvent(new CustomEvent('waifu:auth', { detail: { authenticated: false } }));
  render(null);
  message('Вход временно недоступен. Проверь подключение и обнови страницу.');
});

loginButton.addEventListener('click', async () => {
  loginButton.disabled = true;
  try { await ready; await keycloak.login({ redirectUri: `${window.location.origin}/` }); }
  catch { message('Не удалось открыть страницу входа. Обнови страницу и попробуй ещё раз.'); }
  finally { loginButton.disabled = false; }
});
logoutButton.addEventListener('click', async () => {
  logoutButton.disabled = true;
  try {
    await ready;
    window.dispatchEvent(new Event('waifu:logout'));
    await keycloak.logout({ redirectUri: `${window.location.origin}/` });
  } catch { message('Не удалось выйти. Попробуй ещё раз.'); }
  finally { logoutButton.disabled = false; }
});

window.waifuApi = Object.freeze({ request, requestJson, requestBlob, uploadMultipart, uploadMultipartMulti, ready });
