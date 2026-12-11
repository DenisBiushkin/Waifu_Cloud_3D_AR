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
    const sizePanel = viewer.querySelector('[data-ar-size-panel]');
    const sizeOutput = sizePanel.querySelector('[data-ar-live-height]');
    const footprint = sizePanel.querySelector('[data-ar-live-footprint]');
    const slider = sizePanel.querySelector('[data-ar-live-slider]');
    const smaller = sizePanel.querySelector('[data-ar-smaller]');
    const larger = sizePanel.querySelector('[data-ar-larger]');
    const resetSize = sizePanel.querySelector('[data-ar-reset-size]');
    const android = /Android/i.test(root.navigator.userAgent);
    let loaded = false;
    let busy = false;
    let failed = false;
    let session = false;
    let placed = false;
    let restoreRotation = false;
    let capabilityTimer;
    let currentHeight = height(options.initialHeight);
    let baseSize = null;
    let liveHeight = currentHeight;
    let scaleGeneration = 0;
    input.value = currentHeight;
    // Own scale controls keep the label exact. Native AR pinch doesn't expose
    // its scale through model-viewer's public API. Public `scale` changes do.
    viewer.setAttribute('ar-scale', 'fixed');

    const centimetres = (metres) => (metres * 100).toLocaleString('ru-RU', { maximumFractionDigits: 1 });

    function renderSize(size) {
      if (!size) return;
      sizeOutput.textContent = `${centimetres(size.y)} см`;
      footprint.textContent = `Ш ${centimetres(size.x)} · Г ${centimetres(size.z)} см`;
      dimensions.textContent = `Ш × В × Г: ${centimetres(size.x)} × ${centimetres(size.y)} × ${centimetres(size.z)} см`;
    }

    function refreshSizeControls() {
      slider.value = liveHeight;
      slider.disabled = !session || fixed.checked || !baseSize;
      smaller.disabled = slider.disabled || liveHeight <= 5;
      larger.disabled = slider.disabled || liveHeight >= 100;
      resetSize.disabled = slider.disabled || liveHeight === currentHeight;
    }

    function resizeInAR(value) {
      if (!session || fixed.checked || !baseSize) return;
      const requested = Math.round(Number(value));
      if (!Number.isFinite(requested)) return;
      liveHeight = Math.max(5, Math.min(100, requested));
      const factor = liveHeight / (baseSize.y * 100);
      const generation = ++scaleGeneration;
      viewer.scale = `${factor} ${factor} ${factor}`;
      refreshSizeControls();
      // Wait for the public scene-graph transform before reporting dimensions.
      Promise.resolve(viewer.updateComplete).then(() => {
        if (session && generation === scaleGeneration) renderSize(viewer.getDimensions());
      });
    }

    function finishResize() {
      scaleGeneration += 1;
      viewer.scale = '1 1 1';
      if (liveHeight === currentHeight) { renderSize(baseSize); return; }
      currentHeight = liveHeight;
      input.value = liveHeight;
      loading();
      // Persist through the existing sized URL/QR only after leaving AR.
      // No model replacement or network request interrupts camera tracking.
      Promise.resolve(options.heightChanged(liveHeight)).catch(() => {
        loaded = false; failed = true; refresh();
      });
    }

    sizePanel.addEventListener('beforexrselect', (event) => event.preventDefault());
    sizePanel.addEventListener('pointerdown', (event) => event.stopPropagation());
    sizePanel.addEventListener('pointerup', (event) => event.stopPropagation());
    slider.addEventListener('input', () => resizeInAR(slider.value));
    smaller.addEventListener('click', () => resizeInAR(liveHeight - 1));
    larger.addEventListener('click', () => resizeInAR(liveHeight + 1));
    resetSize.addEventListener('click', () => resizeInAR(currentHeight));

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
      scaleGeneration += 1;
      viewer.scale = '1 1 1';
      baseSize = null;
      dimensions.textContent = '';
      refresh();
    }

    viewer.addEventListener('load', () => {
      loaded = true;
      failed = false;
      baseSize = viewer.getDimensions?.();
      liveHeight = currentHeight;
      renderSize(baseSize);
      refreshSizeControls();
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
      const wasInSession = session;
      session = state === 'session-started' || state === 'object-placed';
      placed = state === 'object-placed';
      input.disabled = session;
      fixed.disabled = session;
      if (state === 'session-started') {
        liveHeight = currentHeight;
        renderSize(baseSize);
        say('Медленно подвигай телефон над столом или полкой, затем коснись места для фигурки.');
      }
      if (state === 'object-placed') say(fixed.checked
        ? `Фигурка размещена. Высота ${height(input.value)} см. Перетаскивай и поворачивай её пальцами.`
        : 'Фигурка размещена. Меняй высоту ползунком или кнопками справа. Перемещай и поворачивай пальцами.');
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
      refreshSizeControls();
      if (wasInSession && !session) finishResize();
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
      refreshSizeControls();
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
