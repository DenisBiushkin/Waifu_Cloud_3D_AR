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
  if (!authenticated) { render(null); return; }
  const response = await request('/api/me');
  if (!response.ok) throw new Error('Не удалось открыть профиль. Попробуй ещё раз.');
  render(await response.json());
}).catch(() => {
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

window.waifuApi = Object.freeze({ request });
