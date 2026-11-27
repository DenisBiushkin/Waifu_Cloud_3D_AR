(() => {
  'use strict';
  const $ = (selector) => document.querySelector(selector);
  const $$ = (selector) => Array.from(document.querySelectorAll(selector));

  const input = $('#photo-input');
  const dropZone = $('#drop-zone');
  const preview = $('#photo-preview');
  const generate = $('#generate-button');
  const demoViewer = $('#demo-viewer');
  const demoStage = $('#model-stage');
  const demoHint = $('#viewer-hint');
  const figureViewer = $('#figure-viewer');
  const figureStage = $('#figure-stage');
  const figureHint = $('#figure-hint');
  const guestViewer = $('#guest-viewer');
  const guestStage = $('#guest-stage');
  const guestHint = $('#guest-hint');
  const dialog = $('#info-dialog');
  const MAX_BYTES = 10 * 1024 * 1024;
  const POLL_INTERVAL_MS = 2500;
  const LIST_POLL_INTERVAL_MS = 3000;
  const POLL_TIMEOUT_MS = 10 * 60 * 1000;
  const STATUS_LABELS = Object.freeze({ QUEUED: 'В очереди', RUNNING: 'Строим модель', DONE: 'Готово', FAILED: 'Ошибка' });
  const STATUS_CLASSES = Object.freeze({ QUEUED: 'status-queued', RUNNING: 'status-running', DONE: 'status-done', FAILED: 'status-failed' });

  let selectedFile = null;
  let previewUrl = null;
  let selectionVersion = 0;
  let toastTimer;
  let modelObjectUrl = null;
  let activeFigure = null;
  let trackedUpload = null;
  let trackerGeneration = 0;
  let listWatcherStarted = false;
  const figuresById = new Map();

  const guestToken = readShareToken();
  const isGuest = Boolean(guestToken);
  const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');

  // Гость приходит по /f/{token}: токен берём из шаблона (window.SHARE_CONTEXT) или из пути.
  function readShareToken() {
    if (window.SHARE_CONTEXT && window.SHARE_CONTEXT.shareToken) return window.SHARE_CONTEXT.shareToken;
    const match = window.location.pathname.match(/^\/f\/([^/?#]+)\/?$/);
    return match ? decodeURIComponent(match[1]) : null;
  }

  function announce(message) {
    const toast = $('#toast');
    toast.textContent = message;
    toast.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { toast.hidden = true; }, 5000);
  }

  function openInfo(title, message) {
    $('#dialog-title').textContent = title;
    $('#dialog-message').textContent = message;
    if (!dialog.open) dialog.showModal();
  }

  function showError(message) {
    $('#upload-error').textContent = message;
    $('#upload-error').hidden = false;
  }

  function clearPhoto() {
    selectionVersion += 1;
    selectedFile = null;
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null;
    input.value = '';
    $('#selected-photo').removeAttribute('src');
    preview.hidden = true;
    dropZone.hidden = false;
    generate.disabled = true;
    $('#processing-note').hidden = true;
    $('#upload-error').hidden = true;
  }

  async function selectPhoto(files) {
    if (!files.length) return;
    if (files.length !== 1) {
      showError('Выбери одну фотографию. Остальные можно будет загрузить отдельно.');
      return;
    }
    const file = files[0];
    const version = ++selectionVersion;
    $('#upload-error').hidden = true;
    if (!file.size || file.size > MAX_BYTES) {
      showError('Нужен непустой файл размером до 10 МБ.');
      input.value = '';
      return;
    }
    const signature = new Uint8Array(await file.slice(0, 8).arrayBuffer());
    if (version !== selectionVersion) return;
    const png = [137, 80, 78, 71, 13, 10, 26, 10].every((value, index) => signature[index] === value);
    const jpeg = signature[0] === 255 && signature[1] === 216 && signature[2] === 255;
    if (!png && !jpeg) {
      showError('Поддерживаются фотографии JPG и PNG. Выбери файл в одном из этих форматов.');
      input.value = '';
      return;
    }
    const candidateUrl = URL.createObjectURL(file);
    const image = new Image();
    image.src = candidateUrl;
    try {
      await image.decode();
      if (version !== selectionVersion) { URL.revokeObjectURL(candidateUrl); return; }
      if (image.naturalWidth * image.naturalHeight > 40_000_000) {
        URL.revokeObjectURL(candidateUrl);
        showError('Слишком большое разрешение. Уменьши фотографию до 40 мегапикселей.');
        input.value = '';
        return;
      }
      if (previewUrl) URL.revokeObjectURL(previewUrl);
      previewUrl = candidateUrl;
      selectedFile = file;
      $('#selected-photo').src = candidateUrl;
      $('#photo-name').textContent = file.name;
      $('#photo-size').textContent = `${image.naturalWidth} × ${image.naturalHeight} · ${(file.size / 1024 / 1024).toLocaleString('ru-RU', { maximumFractionDigits: 2 })} МБ`;
      preview.hidden = false;
      dropZone.hidden = true;
      generate.disabled = false;
      $('#processing-note').hidden = true;
      announce('Фотография выбрана. Она остаётся в браузере.');
    } catch {
      URL.revokeObjectURL(candidateUrl);
      if (version !== selectionVersion) return;
      showError('Не удалось прочитать фотографию. Возможно, файл повреждён.');
      input.value = '';
    }
  }

  // ---------- Авторизованный API (хелперы живут в auth.js) ----------

  function api() {
    const waifuApi = window.waifuApi;
    if (!waifuApi || typeof waifuApi.request !== 'function') {
      throw new Error('Соединение со студией ещё не готово. Попробуй через пару секунд.');
    }
    return waifuApi;
  }

  function whenAuthReady() {
    return new Promise((resolve) => {
      if (window.waifuApi && window.waifuApi.ready) {
        window.waifuApi.ready.then(resolve, () => resolve(false));
        return;
      }
      window.addEventListener('waifu:auth', (event) => {
        resolve(Boolean(event.detail && event.detail.authenticated));
      }, { once: true });
    });
  }

  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  // ---------- Статус задания ----------

  function setJobVisible(visible) {
    $('#job-status').hidden = !visible;
  }

  function renderJobStatus(job) {
    const status = job && job.status ? job.status : 'QUEUED';
    const badge = $('#job-badge');
    badge.textContent = STATUS_LABELS[status] || status;
    badge.className = `job-badge status-badge ${STATUS_CLASSES[status] || 'status-queued'}`;
    $('#job-mock-badge').hidden = !job || !job.mock;
    $('#job-error').hidden = true;
    const detail = $('#job-detail');
    const progress = $('#job-progress');
    if (status === 'QUEUED') {
      detail.textContent = job.attempt ? `Фото принято. Ждём свободный воркер · попытка ${job.attempt}` : 'Фото принято. Ждём свободный воркер…';
      progress.hidden = false;
    } else if (status === 'RUNNING') {
      detail.textContent = job.attempt ? `Модель строится · попытка ${job.attempt}` : 'Модель строится. Обычно это занимает пару минут.';
      progress.hidden = false;
    } else if (status === 'DONE') {
      detail.textContent = 'Модель готова! Загружаем её в просмотрщик…';
      progress.hidden = true;
    } else {
      detail.textContent = 'Обработка завершилась с ошибкой.';
      progress.hidden = true;
    }
    setJobVisible(true);
  }

  function renderJobError(message) {
    $('#job-badge').textContent = 'Ошибка';
    $('#job-badge').className = 'job-badge status-badge status-failed';
    $('#job-detail').textContent = '';
    $('#job-progress').hidden = true;
    $('#job-error').textContent = message;
    $('#job-error').hidden = false;
    setJobVisible(true);
  }

  // ---------- Загрузка фото и опрос статуса ----------

  async function uploadFigure() {
    if (!selectedFile) return;
    generate.disabled = true;
    $('#upload-error').hidden = true;
    $('#processing-note').hidden = false;
    setJobVisible(false);
    let created;
    try {
      created = await api().uploadMultipart('/api/figures', selectedFile);
    } catch (error) {
      $('#processing-note').hidden = true;
      generate.disabled = false;
      showError(error.message || 'Не удалось загрузить фотографию. Попробуй ещё раз.');
      return;
    }
    clearPhoto();
    trackedUpload = { figureId: created.figureId, jobId: created.jobId };
    renderJobStatus({ status: created.status || 'QUEUED', attempt: null, mock: Boolean(created.mock) });
    $('#figure-section').hidden = false;
    try { await refreshFigures(); } catch { /* список обновится позже */ }
    announce('Фотография отправлена. Статус обработки виден в студии.');
    trackJob(created.jobId, created.figureId);
  }

  async function trackJob(jobId, figureId) {
    const generation = ++trackerGeneration;
    const startedAt = Date.now();
    while (trackerGeneration === generation) {
      if (Date.now() - startedAt > POLL_TIMEOUT_MS) {
        renderJobError('Обработка заняла больше десяти минут. Обнови страницу и проверь коллекцию.');
        break;
      }
      let job;
      try {
        job = await api().requestJson(`/api/jobs/${jobId}`);
      } catch (error) {
        renderJobError(error.message || 'Не удалось узнать статус обработки.');
        break;
      }
      if (trackerGeneration !== generation) break;
      renderJobStatus(job);
      if (job.status === 'DONE') {
        await handleFigureDone(figureId);
        break;
      }
      if (job.status === 'FAILED') {
        renderJobError(job.errorMessage || 'Не удалось построить модель. Попробуй другую фотографию — например, с более простым фоном.');
        try { await refreshFigures(); } catch { /* ignore */ }
        break;
      }
      await sleep(POLL_INTERVAL_MS);
    }
    if (hasPendingFigures()) watchFigures().catch(() => {});
  }

  async function handleFigureDone(figureId) {
    try { await refreshFigures(); } catch { /* ignore */ }
    const figure = figuresById.get(figureId);
    if (!figure || figure.status !== 'DONE') return;
    const isTracked = Boolean(trackedUpload && trackedUpload.figureId === figureId);
    const alreadyOpened = Boolean(activeFigure && activeFigure.figureId === figureId && activeFigure.opened);
    if (alreadyOpened) return;
    if (!isTracked && activeFigure && activeFigure.opened) return;
    await openFigure(figure);
  }

  // Фоновый наблюдатель: если страницу перезагрузили во время обработки,
  // статус отслеживается по списку фигур (jobId после перезагрузки неизвестен).
  async function watchFigures() {
    if (listWatcherStarted) return;
    listWatcherStarted = true;
    const startedAt = Date.now();
    while (hasPendingFigures() && Date.now() - startedAt <= POLL_TIMEOUT_MS) {
      await sleep(LIST_POLL_INTERVAL_MS);
      try { await refreshFigures(); } catch { continue; }
      if (!activeFigure || !activeFigure.opened) {
        const ready = sortedFigures().find((f) => f.status === 'DONE');
        if (ready) await openFigure(ready).catch(() => {});
      }
    }
    listWatcherStarted = false;
  }

  // ---------- Список фигур ----------

  async function refreshFigures() {
    const payload = await api().requestJson('/api/figures');
    figuresById.clear();
    for (const item of payload || []) {
      if (item && item.figureId) figuresById.set(item.figureId, item);
    }
    renderFiguresList();
    return payload || [];
  }

  function sortedFigures() {
    return Array.from(figuresById.values()).sort((a, b) => String(b.createdAt || '').localeCompare(String(a.createdAt || '')));
  }

  function hasPendingFigures() {
    return Array.from(figuresById.values()).some((f) => f.status === 'QUEUED' || f.status === 'RUNNING');
  }

  function formatDate(value) {
    const date = value ? new Date(value) : null;
    if (!date || Number.isNaN(date.getTime())) return '';
    return date.toLocaleString('ru-RU', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  }

  function renderFiguresList() {
    const list = $('#figures-list');
    list.textContent = '';
    const figures = sortedFigures();
    $('#figures-empty').hidden = figures.length > 0;
    for (const figure of figures) list.append(buildFigureItem(figure));
  }

  function buildFigureItem(figure) {
    const li = document.createElement('li');
    li.className = 'figure-item';

    const head = document.createElement('div');
    head.className = 'figure-item-head';
    const badge = document.createElement('span');
    badge.className = `status-badge ${STATUS_CLASSES[figure.status] || 'status-queued'}`;
    badge.textContent = STATUS_LABELS[figure.status] || figure.status;
    const date = document.createElement('span');
    date.className = 'figure-date';
    date.textContent = formatDate(figure.createdAt);
    head.append(badge, date);

    const row = document.createElement('div');
    row.className = 'figure-item-row';
    const title = document.createElement('span');
    title.className = 'figure-item-title';
    title.textContent = `Фигурка · ${String(figure.figureId).slice(0, 8)}`;
    row.append(title);
    if (figure.mock) {
      const mock = document.createElement('span');
      mock.className = 'figure-mock';
      mock.textContent = 'демо-модель';
      row.append(mock);
    }

    const actions = document.createElement('div');
    actions.className = 'figure-item-actions';
    const open = document.createElement('button');
    open.type = 'button';
    open.className = 'button button-white button-small';
    open.textContent = 'Открыть';
    open.disabled = figure.status !== 'DONE';
    open.addEventListener('click', () => { openFigure(figure).catch(() => {}); });
    const share = document.createElement('button');
    share.type = 'button';
    share.className = 'button button-white button-small';
    share.textContent = (figure.shareToken || figure.shareUrl) ? 'Скопировать ссылку' : 'Создать ссылку';
    share.disabled = figure.status !== 'DONE';
    share.addEventListener('click', async () => {
      activeFigure = figure;
      if (figure.shareToken || figure.shareUrl) {
        showSharePanel(figure);
        await copyShareUrl();
      } else {
        await createShareLink();
      }
    });
    actions.append(open, share);

    li.append(head, row, actions);
    return li;
  }

  // ---------- Открытие фигуры и загрузка GLB с токеном ----------

  async function openFigure(figure) {
    if (!figure || figure.status !== 'DONE') {
      announce('Эта модель ещё не готова. Дождись окончания обработки.');
      return;
    }
    figure.opened = true;
    activeFigure = figure;
    $('#figure-section').hidden = false;
    $('#figure-card').hidden = false;
    $('#figure-mock-badge').hidden = !figure.mock;
    $('#figure-subtitle').textContent = figure.mock ? 'Демо-модель · тестовый режим сервера' : 'Результат обработки фотографии';
    $('#figure-label').textContent = figure.mock ? 'ТВОЯ ФИГУРКА · ДЕМО' : 'ТВОЯ ФИГУРКА';
    $('#figure-share-label').textContent = (figure.shareToken || figure.shareUrl) ? 'Скопировать ссылку' : 'Создать ссылку';
    $('#figure-status-note').textContent = '';
    if (figure.shareToken || figure.shareUrl) showSharePanel(figure);
    else $('#share-panel').hidden = true;
    try {
      await loadAuthorizedModel(figure.figureId);
      figureStage.scrollIntoView({ behavior: reducedMotion.matches ? 'instant' : 'smooth', block: 'center' });
      announce(figure.mock ? 'Готова демо-модель — сервер работает в тестовом режиме.' : 'Твоя фигурка готова!');
    } catch (error) {
      $('#figure-status-note').textContent = error.message || 'Не удалось загрузить модель.';
    }
  }

  // model-viewer не умеет слать Authorization, поэтому качаем GLB через fetch
  // с Bearer-токеном и отдаём blob objectURL; старые URL освобождаем.
  async function loadAuthorizedModel(figureId) {
    const blob = await api().requestBlob(`/api/figures/${figureId}/model.glb`);
    const url = URL.createObjectURL(blob);
    if (modelObjectUrl) URL.revokeObjectURL(modelObjectUrl);
    modelObjectUrl = url;
    figureViewer.src = url;
    if (typeof figureViewer.dismissPoster === 'function') {
      try { figureViewer.dismissPoster(); } catch { /* ignore */ }
    }
  }

  // ---------- Ссылка и QR ----------

  async function createShareLink() {
    const figure = activeFigure;
    if (!figure) { announce('Сначала открой готовую фигурку.'); return; }
    if (figure.status !== 'DONE') { announce('Ссылку можно создать, когда модель будет готова.'); return; }
    const button = $('#figure-share-button');
    button.disabled = true;
    try {
      const payload = await api().requestJson(`/api/figures/${figure.figureId}/share`, { method: 'POST' });
      figure.shareToken = payload.shareToken;
      figure.shareUrl = payload.shareUrl || shareUrlFor(figure.shareToken);
      showSharePanel(figure);
      renderFiguresList();
      announce('Ссылка создана. Отправь её другу.');
    } catch (error) {
      const message = String(error.message || '');
      if (message.includes('409') || /не готов/i.test(message)) {
        announce('Модель ещё не готова — попробуй через пару секунд.');
      } else {
        openInfo('Не удалось создать ссылку', error.message || 'Попробуй ещё раз через пару секунд.');
      }
    } finally {
      button.disabled = false;
    }
  }

  function shareUrlFor(token) {
    return `${window.location.origin}/f/${token}`;
  }

  function showSharePanel(figure) {
    $('#share-url').value = figure.shareUrl || shareUrlFor(figure.shareToken);
    $('#share-qr').src = `/f/${figure.shareToken}/qr.png`;
    $('#share-panel').hidden = false;
    $('#figure-share-label').textContent = 'Скопировать ссылку';
  }

  async function copyShareUrl() {
    const inputEl = $('#share-url');
    const url = inputEl.value;
    if (!url) return;
    try {
      await navigator.clipboard.writeText(url);
      announce('Ссылка скопирована.');
    } catch {
      inputEl.focus();
      inputEl.select();
      try { document.execCommand('copy'); announce('Ссылка скопирована.'); }
      catch { announce('Выдели ссылку и скопируй её вручную.'); }
    }
  }

  // ---------- Гостевой режим ----------

  function initGuest() {
    document.body.classList.add('guest-mode');
    $('#guest-section').hidden = false;
    $('#guest-badge').hidden = false;
    const controls = document.querySelector('.account-controls');
    if (controls) controls.hidden = true;
    const hero = $('#hero');
    const studio = $('#studio');
    const how = document.querySelector('.how-section');
    if (hero) hero.hidden = true;
    if (studio) studio.hidden = true;
    if (how) how.hidden = true;
    const skipLink = document.querySelector('.skip-link');
    if (skipLink) skipLink.setAttribute('href', '#guest-section');
    guestViewer.src = `/f/${guestToken}/model.glb`;
    $('#guest-qr').src = `/f/${guestToken}/qr.png`;
    const url = `${window.location.origin}/f/${guestToken}`;
    $('#guest-share-url').value = url;
    $('#guest-copy').addEventListener('click', async () => {
      try { await navigator.clipboard.writeText(url); announce('Ссылка скопирована.'); }
      catch { $('#guest-share-url').focus(); $('#guest-share-url').select(); announce('Выдели ссылку и скопируй её вручную.'); }
    });
  }

  // ---------- Режим владельца ----------

  async function initOwner() {
    const authenticated = await whenAuthReady();
    if (!authenticated) return;
    try {
      const figures = await refreshFigures();
      $('#figure-section').hidden = false;
      const ready = sortedFigures().find((f) => f.status === 'DONE');
      if (ready) await openFigure(ready).catch(() => {});
      if (hasPendingFigures()) watchFigures().catch(() => {});
    } catch (error) {
      $('#figure-section').hidden = false;
      $('#figures-error').textContent = error.message || 'Не удалось загрузить коллекцию. Обнови страницу.';
      $('#figures-error').hidden = false;
    }
  }

  function resetOwnerState() {
    trackerGeneration += 1;
    trackedUpload = null;
    activeFigure = null;
    figuresById.clear();
    if (modelObjectUrl) { URL.revokeObjectURL(modelObjectUrl); modelObjectUrl = null; }
    figureViewer.removeAttribute('src');
    $('#figure-card').hidden = true;
    $('#share-panel').hidden = true;
    $('#figure-section').hidden = true;
    setJobVisible(false);
    renderFiguresList();
  }

  // ---------- Управление 3D-сценами ----------

  function wireStageControls(viewer, stage, rotateButton, expandButton, hint) {
    if (reducedMotion.matches) {
      viewer.removeAttribute('auto-rotate');
      rotateButton.setAttribute('aria-pressed', 'false');
      rotateButton.setAttribute('aria-label', 'Включить вращение');
    }
    rotateButton.addEventListener('click', () => {
      if (!customElements.get('model-viewer')) { announce('3D-просмотрщик ещё загружается.'); return; }
      const enabled = !viewer.hasAttribute('auto-rotate');
      viewer.toggleAttribute('auto-rotate', enabled);
      rotateButton.setAttribute('aria-pressed', String(enabled));
      rotateButton.setAttribute('aria-label', enabled ? 'Остановить вращение' : 'Включить вращение');
    });
    expandButton.addEventListener('click', async () => {
      try {
        if (document.fullscreenElement) await document.exitFullscreen();
        else if (stage.requestFullscreen) await stage.requestFullscreen();
        else announce('На этом устройстве можно увеличить фигурку жестом внутри окна.');
      } catch { announce('Полный экран недоступен. Фигурку можно приближать в окне просмотра.'); }
    });
    viewer.addEventListener('error', () => { hint.textContent = 'Не удалось открыть 3D. Обнови страницу, чтобы повторить.'; });
  }

  // ---------- События ----------

  input.addEventListener('change', () => { selectPhoto(input.files).catch(() => showError('Не удалось прочитать файл. Попробуй ещё раз.')); });
  dropZone.addEventListener('click', () => input.click());
  let dragDepth = 0;
  dropZone.addEventListener('dragenter', (event) => { event.preventDefault(); dragDepth += 1; dropZone.classList.add('dragging'); });
  dropZone.addEventListener('dragover', (event) => { event.preventDefault(); event.dataTransfer.dropEffect = 'copy'; });
  dropZone.addEventListener('dragleave', (event) => { event.preventDefault(); dragDepth -= 1; if (dragDepth <= 0) dropZone.classList.remove('dragging'); });
  dropZone.addEventListener('drop', (event) => {
    event.preventDefault(); dragDepth = 0; dropZone.classList.remove('dragging');
    selectPhoto(event.dataTransfer.files).catch(() => showError('Не удалось прочитать файл. Попробуй ещё раз.'));
  });
  window.addEventListener('dragover', (event) => { if (event.dataTransfer.types.includes('Files')) event.preventDefault(); });
  window.addEventListener('drop', (event) => { if (event.dataTransfer.types.includes('Files')) event.preventDefault(); });
  $('#remove-photo').addEventListener('click', () => { clearPhoto(); dropZone.focus(); });
  generate.addEventListener('click', () => { uploadFigure().catch(() => showError('Не удалось отправить фотографию. Попробуй ещё раз.')); });
  window.addEventListener('waifu:logout', () => { clearPhoto(); resetOwnerState(); });
  $('#share-button').addEventListener('click', () => openInfo('Это демо-персонаж', 'Луна — готовый пример, а не результат обработки. Загрузи свою фотографию: после готовности появится кнопка «Создать ссылку» с QR-кодом для друга.'));
  $('#dialog-close').addEventListener('click', () => dialog.close());
  $('#dialog-ok').addEventListener('click', () => dialog.close());
  dialog.addEventListener('click', (event) => { if (event.target === dialog) { const r = dialog.getBoundingClientRect(); if (event.clientX < r.left || event.clientX > r.right || event.clientY < r.top || event.clientY > r.bottom) dialog.close(); } });
  $('#hero-demo').addEventListener('click', () => {
    demoStage.scrollIntoView({ behavior: reducedMotion.matches ? 'instant' : 'smooth', block: 'center' });
    announce('Это Луна — готовая 3D-модель для знакомства со студией.');
  });
  $('#figure-share-button').addEventListener('click', async () => {
    const figure = activeFigure;
    if (!figure) { announce('Сначала открой готовую фигурку.'); return; }
    if (figure.shareToken || figure.shareUrl) { showSharePanel(figure); await copyShareUrl(); }
    else await createShareLink();
  });
  $('#copy-share').addEventListener('click', () => { copyShareUrl().catch(() => {}); });
  document.addEventListener('fullscreenchange', () => {
    const label = document.fullscreenElement ? 'Выйти из полноэкранного просмотра' : 'Развернуть 3D-просмотр';
    $$('.viewer-tools .icon-button[title="Полный экран"]').forEach((button) => button.setAttribute('aria-label', label));
  });
  wireStageControls(demoViewer, demoStage, $('#rotate-button'), $('#expand-button'), demoHint);
  wireStageControls(figureViewer, figureStage, $('#figure-rotate'), $('#figure-expand'), figureHint);
  wireStageControls(guestViewer, guestStage, $('#guest-rotate'), $('#guest-expand'), guestHint);

  // Сохраняем постер и остальную страницу работоспособными, когда CDN недоступен.
  const component = document.createElement('script');
  component.type = 'module';
  component.src = 'https://cdn.jsdelivr.net/npm/@google/model-viewer@4.0.0/dist/model-viewer.min.js';
  component.addEventListener('error', () => {
    const message = 'Статичный пример · для 3D нужен доступ к интернету';
    $$('.stage-instruction').forEach((el) => { el.textContent = message; });
  });
  document.head.append(component);

  window.addEventListener('pagehide', () => {
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    if (modelObjectUrl) URL.revokeObjectURL(modelObjectUrl);
  });

  if (isGuest) initGuest();
  else initOwner();
})();
