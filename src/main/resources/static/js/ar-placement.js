/* Shelf/table placement. No camera overlay: spatial tracking is handled by WebXR/Google AR. */
((root) => {
  'use strict';
  const DEFAULT_HEIGHT = 20;

  function height(value) {
    const number = Number(value);
    return Number.isInteger(number) && number >= 5 && number <= 100 ? number : DEFAULT_HEIGHT;
  }

  function withHeight(url, value, base = root.location.href) {
    const result = new URL(url, base);
    result.searchParams.set('heightCm', String(height(value)));
    return result.href;
  }

  function sceneViewerUrl(model, fallback, fixed) {
    const file = new URL(model);
    if (file.protocol !== 'https:') return null;
    const params = new URLSearchParams({ file: file.href, mode: 'ar_only',
      resizable: fixed ? 'false' : 'true', title: 'Waifu Cloud' });
    const returnUrl = new URL(fallback);
    returnUrl.hash = 'ar-unavailable';
    return `intent://arvr.google.com/scene-viewer/1.0?${params}#Intent;scheme=https;package=com.google.ar.core;action=android.intent.action.VIEW;S.browser_fallback_url=${encodeURIComponent(returnUrl.href)};end;`;
  }

  function mount(viewer, panel, options) {
    const input = panel.querySelector('[data-ar-height]');
    const fixed = panel.querySelector('[data-ar-fixed]');
    const button = panel.querySelector('[data-ar-start]');
    const native = panel.querySelector('[data-ar-native]');
    const status = panel.querySelector('[data-ar-status]');
    const dimensions = panel.querySelector('[data-ar-dimensions]');
    const guidance = viewer.querySelector('.ar-guidance');
    const android = /Android/i.test(root.navigator.userAgent);
    let loaded = false;
    let busy = false;
    let failed = false;
    let session = false;
    let placed = false;
    let restoreRotation = false;
    let capabilityTimer;
    let currentHeight = height(options.initialHeight);
    input.value = currentHeight;

    function say(message) {
      status.textContent = message;
      if (guidance) guidance.textContent = message;
    }

    function refresh() {
      const publicModel = options.publicModelUrl();
      const link = publicModel && sceneViewerUrl(publicModel, options.shareUrl(), fixed.checked);
      native.hidden = !(loaded && android && root.isSecureContext && link);
      if (link) native.href = link;
      if (session) return;
      input.disabled = busy;
      fixed.disabled = busy;
      button.textContent = publicModel ? 'Поставить на стол или полку' : 'Создать ссылку для примерки';
      button.disabled = busy || !loaded;
      if (busy) { say('Подготавливаем модель…'); return; }
      if (!loaded) { say(failed ? 'Модель не загрузилась. Обнови страницу, чтобы повторить.' : 'Загружаем 3D-модель…'); return; }
      if (!publicModel) {
        say('Для примерки будет создана гостевая ссылка. Открыть модель по ней можно без входа.');
        return;
      }
      if (!root.isSecureContext) {
        button.disabled = true;
        say('Для AR открой публичную HTTPS-ссылку на телефоне. Локальный адрес компьютера для этого не подходит.');
      } else if (viewer.canActivateAR !== true) {
        button.disabled = true;
        if (!failed) say(android ? 'AR в этом браузере недоступен. Открой ссылку в Chrome на Android или нажми «Открыть в Google AR». Нужен телефон с поддержкой ARCore.'
          : 'Открой эту ссылку или QR-код на телефоне. На Android используй Chrome.');
      } else if (!failed) {
        say('Наведи камеру на освещённый стол или полку, медленно подвигай телефон и коснись выбранного места.');
      }
    }

    function loading() {
      loaded = false;
      failed = false;
      dimensions.textContent = '';
      refresh();
    }

    viewer.addEventListener('load', () => {
      loaded = true;
      failed = false;
      const size = viewer.getDimensions?.();
      if (size) {
        const format = (number) => (number * 100).toLocaleString('ru-RU', { maximumFractionDigits: 1 });
        dimensions.textContent = `Ш × В × Г: ${format(size.x)} × ${format(size.y)} × ${format(size.z)} см`;
      }
      if (root.location.hash === '#ar-unavailable') {
        failed = true;
        say('Google AR не открылся. Обнови Google Play Сервисы для AR и проверь поддержку ARCore на телефоне. Можно повторить запуск в Chrome.');
      }
      refresh();
      clearTimeout(capabilityTimer);
      capabilityTimer = setTimeout(refresh, 1000);
    });
    viewer.addEventListener('error', () => { loaded = false; failed = true; refresh(); });
    viewer.addEventListener('ar-status', (event) => {
      const state = event.detail.status;
      session = state === 'session-started' || state === 'object-placed';
      placed = state === 'object-placed';
      input.disabled = session;
      fixed.disabled = session;
      if (state === 'session-started') say('Медленно подвигай телефон над столом или полкой, затем коснись места для фигурки.');
      if (state === 'object-placed') say(fixed.checked
        ? `Фигурка размещена. Высота ${height(input.value)} см. Перетаскивай и поворачивай её пальцами.`
        : 'Фигурка размещена. Можно перемещать, поворачивать и менять масштаб жестами.');
      if (state === 'failed') {
        failed = true;
        if (restoreRotation) viewer.setAttribute('auto-rotate', '');
        restoreRotation = false;
        say('AR не запустился. Разреши доступ к камере в Chrome или попробуй «Открыть в Google AR».');
      }
      if (state === 'not-presenting') {
        if (restoreRotation) viewer.setAttribute('auto-rotate', '');
        restoreRotation = false;
        failed = false;
      }
      refresh();
    });
    viewer.addEventListener('ar-tracking', (event) => {
      if (event.detail.status === 'not-tracking') say('Камера потеряла поверхность. Добавь света и медленно наведи телефон на стол.');
      else if (event.detail.status === 'tracking' && session) say(placed
        ? 'Поверхность найдена. Можно продолжить примерку: перемещай и поворачивай фигурку.'
        : 'Поверхность найдена. Коснись места на столе или полке, чтобы поставить фигурку.');
    });

    input.addEventListener('change', async () => {
      const value = Number(input.value);
      if (!Number.isInteger(value) || value < 5 || value > 100) {
        input.setCustomValidity('Укажи высоту от 5 до 100 см целым числом.');
        input.reportValidity();
        return;
      }
      input.setCustomValidity('');
      input.value = value;
      if (value === currentHeight) return;
      currentHeight = value;
      loading();
      try { await options.heightChanged(value); }
      catch { failed = true; refresh(); }
    });
    input.addEventListener('input', () => input.setCustomValidity(''));
    fixed.addEventListener('change', () => {
      viewer.setAttribute('ar-scale', fixed.checked ? 'fixed' : 'auto');
      refresh();
    });
    button.addEventListener('click', async () => {
      if (button.disabled) return;
      if (!options.publicModelUrl()) {
        busy = true;
        refresh();
        try { await options.publish(); }
        catch { say('Не удалось создать ссылку. Попробуй ещё раз.'); }
        finally { busy = false; refresh(); }
        // A separate tap preserves the user gesture needed by WebXR.
        return;
      }
      restoreRotation = viewer.hasAttribute('auto-rotate');
      viewer.removeAttribute('auto-rotate');
      failed = false;
      try { await viewer.activateAR(); }
      catch {
        failed = true;
        if (restoreRotation) viewer.setAttribute('auto-rotate', '');
        restoreRotation = false;
        say('Не удалось открыть AR. Проверь разрешение камеры или нажми «Открыть в Google AR».');
        refresh();
      }
    });
    root.addEventListener('pageshow', () => {
      if (!session && restoreRotation) {
        viewer.setAttribute('auto-rotate', '');
        restoreRotation = false;
      }
      refresh();
    });
    root.addEventListener('pagehide', () => clearTimeout(capabilityTimer));
    refresh();
    return { loading, refresh, fail: () => { loaded = false; failed = true; refresh(); },
      height: () => height(input.value) };
  }

  const api = Object.freeze({ height, withHeight, sceneViewerUrl, mount });
  root.WaifuAR = api;
  if (typeof module !== 'undefined') module.exports = api;
})(globalThis);
