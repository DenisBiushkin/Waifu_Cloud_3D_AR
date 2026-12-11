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
  const QUALITY_LABELS = Object.freeze({ auto: 'Авто', fast: 'Быстрая', standard: 'Стандартная', high: 'Высокая', max: 'Максимум' });
  const DEFAULT_QUALITY = 'standard';

  const MAX_PHOTOS = 8;
  let selectedFiles = [];
  let previewUrls = [];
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

  function clearPhotos() {
    selectionVersion += 1;
    selectedFiles = [];
    for (const url of previewUrls) URL.revokeObjectURL(url);
    previewUrls = [];
    input.value = '';
    renderPreviews();
    updatePhotoCount();
    $('#processing-note').hidden = true;
    $('#upload-error').hidden = true;
  }

  function updatePhotoCount() {
    const count = selectedFiles.length;
    $('#photo-count').textContent = `${count}/${MAX_PHOTOS}`;
    preview.hidden = count === 0;
    generate.disabled = count === 0;
  }

  // Проверяет один файл: размер ≤10 МБ, magic-байты JPG/PNG, читаемость и разрешение.
  // Возвращает { ok:true, url } (objectURL в url освобождает вызывающий) либо { ok:false, message }.
  async function validatePhoto(file) {
    if (!file || !file.size) return { ok: false, message: `Пропущен пустой файл «${file ? file.name : ''}».` };
    if (file.size > MAX_BYTES) return { ok: false, message: `«${file.name}» больше 10 МБ. Выбери файл поменьше.` };
    const signature = new Uint8Array(await file.slice(0, 8).arrayBuffer());
    const png = [137, 80, 78, 71, 13, 10, 26, 10].every((value, index) => signature[index] === value);
    const jpeg = signature[0] === 255 && signature[1] === 216 && signature[2] === 255;
    if (!png && !jpeg) return { ok: false, message: `«${file.name}» не JPG или PNG. Поддерживаются только эти форматы.` };
    const candidateUrl = URL.createObjectURL(file);
    const image = new Image();
    image.src = candidateUrl;
    try {
      await image.decode();
      if (image.naturalWidth * image.naturalHeight > 40_000_000) {
        URL.revokeObjectURL(candidateUrl);
        return { ok: false, message: `«${file.name}» слишком большого разрешения. Уменьши фотографию до 40 мегапикселей.` };
      }
      return { ok: true, url: candidateUrl };
    } catch {
      URL.revokeObjectURL(candidateUrl);
      return { ok: false, message: `Не удалось прочитать «${file.name}». Возможно, файл повреждён.` };
    }
  }

  function renderPreviews() {
    const grid = $('#photo-thumbs');
    grid.textContent = '';
    const fragment = document.createDocumentFragment();
    selectedFiles.forEach((file, index) => {
      const item = document.createElement('li');
      item.className = 'photo-thumb';
      const image = document.createElement('img');
      image.src = previewUrls[index];
      image.alt = `Миниатюра: ${file.name}`;
      image.title = file.name;
      const name = document.createElement('span');
      name.className = 'photo-thumb-name';
      name.textContent = file.name;
      const remove = document.createElement('button');
      remove.type = 'button';
      remove.className = 'icon-button photo-remove';
      remove.setAttribute('aria-label', `Удалить «${file.name}» из набора`);
      remove.innerHTML = '<svg><use href="#i-close"/></svg>';
      remove.addEventListener('click', () => removePhoto(index));
      item.append(image, name, remove);
      fragment.append(item);
    });
    grid.append(fragment);
  }

  function removePhoto(index) {
    selectionVersion += 1;
    const file = selectedFiles.splice(index, 1)[0];
    const url = previewUrls.splice(index, 1)[0];
    if (url) URL.revokeObjectURL(url);
    renderPreviews();
    updatePhotoCount();
    announce(file ? `«${file.name}» удалена из набора.` : 'Фотография удалена из набора.');
  }

  // Добавляет выбранные (пикер или drag&drop) файлы к набору: лимит 8, проверка каждого.
  async function addPhotos(files) {
    const incoming = Array.from(files || []);
    if (!incoming.length) return;
    input.value = '';
    $('#upload-error').hidden = true;
    const version = ++selectionVersion;
    const room = MAX_PHOTOS - selectedFiles.length;
    if (room <= 0) {
      showError(`В наборе уже максимум — ${MAX_PHOTOS} фото. Удали лишнее, чтобы добавить новые.`);
      return;
    }
    let limitMessage = '';
    if (incoming.length > room) limitMessage = `Можно выбрать не больше ${MAX_PHOTOS} фото. Добавлены первые ${room}.`;
    let added = 0;
    let firstError = '';
    for (const file of incoming.slice(0, room)) {
      if (version !== selectionVersion) return;
      const result = await validatePhoto(file);
      if (version !== selectionVersion) {
        if (result.ok) URL.revokeObjectURL(result.url);
        return;
      }
      if (!result.ok) { if (!firstError) firstError = result.message; continue; }
      selectedFiles.push(file);
      previewUrls.push(result.url);
      added += 1;
    }
    renderPreviews();
    updatePhotoCount();
    if (firstError) showError(firstError);
    else if (limitMessage) showError(limitMessage);
    else if (added > 0) announce(selectedFiles.length >= MAX_PHOTOS ? `В наборе максимум — ${MAX_PHOTOS} фото.` : `Добавлено фото: ${added}. Всего в наборе: ${selectedFiles.length}.`);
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

  // ---------- Качество генерации ----------

  // Читаемое название пресета качества (auto|fast|standard|high|max) или ''.
  function qualityLabel(value) {
    return (value && QUALITY_LABELS[value]) || '';
  }

  // Значение селектора качества; если элемента нет или значение неизвестно — auto.
  function selectedQuality() {
    const select = $('#quality-select');
    return (select && QUALITY_LABELS[select.value]) ? select.value : DEFAULT_QUALITY;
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
    const qualityBadge = $('#job-quality');
    const qualityName = qualityLabel(job && job.quality);
    if (qualityName) {
      qualityBadge.textContent = `Качество: ${qualityName}`;
      qualityBadge.hidden = false;
    } else {
      qualityBadge.hidden = true;
    }
    const detail = $('#job-detail');
    const progress = $('#job-progress');
    const frame = $('#job-frame');
    const photoCount = job && Number.isInteger(job.photoCount) && job.photoCount > 0 ? job.photoCount : null;
    if (status === 'QUEUED') {
      const accepted = photoCount ? `Принято фото: ${photoCount}.` : 'Фото принято.';
      detail.textContent = job.attempt ? `${accepted} Ждём свободный воркер · попытка ${job.attempt}` : `${accepted} Ждём свободный воркер…`;
      progress.hidden = false;
      frame.hidden = true;
    } else if (status === 'RUNNING') {
      detail.textContent = job.attempt ? `Модель строится · попытка ${job.attempt}` : 'Модель строится. Обычно это занимает пару минут.';
      progress.hidden = false;
      frame.hidden = true;
    } else if (status === 'DONE') {
      detail.textContent = 'Модель готова! Загружаем её в просмотрщик…';
      progress.hidden = true;
      if (job.selectedOrdinal != null && Number.isInteger(job.selectedOrdinal)) {
        frame.textContent = photoCount ? `Кадр ${job.selectedOrdinal} из ${photoCount} использован для генерации` : `Кадр ${job.selectedOrdinal} использован для генерации`;
        frame.hidden = false;
      } else {
        frame.hidden = true;
      }
    } else {
      detail.textContent = 'Обработка завершилась с ошибкой.';
      progress.hidden = true;
      frame.hidden = true;
    }
    setJobVisible(true);
  }

  function renderJobError(message) {
    $('#job-badge').textContent = 'Ошибка';
    $('#job-badge').className = 'job-badge status-badge status-failed';
    $('#job-detail').textContent = '';
    $('#job-frame').hidden = true;
    $('#job-progress').hidden = true;
    $('#job-error').textContent = message;
    $('#job-error').hidden = false;
    setJobVisible(true);
  }

  // ---------- Загрузка фото и опрос статуса ----------

  async function uploadFigure() {
    if (!selectedFiles.length) return;
    generate.disabled = true;
    $('#upload-error').hidden = true;
    $('#processing-note').hidden = false;
    setJobVisible(false);
    const quality = selectedQuality();
    let created;
    try {
      created = await api().uploadMultipartMulti('/api/figures', selectedFiles, { quality });
    } catch (error) {
      $('#processing-note').hidden = true;
      generate.disabled = selectedFiles.length === 0;
      showError(error.message || 'Не удалось загрузить фотографии. Попробуй ещё раз.');
      return;
    }
    clearPhotos();
    trackedUpload = { figureId: created.figureId, jobId: created.jobId, quality };
    renderJobStatus({ status: created.status || 'QUEUED', attempt: null, mock: Boolean(created.mock), photoCount: created.photoCount, quality: created.quality || quality });
    $('#figure-section').hidden = false;
    try { await refreshFigures(); } catch { /* список обновится позже */ }
    announce('Фотографии отправлены. Статус обработки виден в студии.');
    trackJob(created.jobId, created.figureId);
  }

  async function trackJob(jobId, figureId) {
    const generation = ++trackerGeneration;
    const startedAt = Date.now();
    let consecutiveErrors = 0;
    while (trackerGeneration === generation) {
      if (Date.now() - startedAt > POLL_TIMEOUT_MS) {
        renderJobError('Обработка заняла больше десяти минут. Обнови страницу и проверь коллекцию.');
        break;
      }
      let job;
      try {
        job = await api().requestJson(`/api/jobs/${jobId}`);
        consecutiveErrors = 0;
      } catch (error) {
        // 512 на 16 ГБ может на время «подвесить» API/БД из-за свопа:
        // не сдаёмся на первом 500, а повторяем опрос ~20 секунд.
        consecutiveErrors += 1;
        if (consecutiveErrors < 10) {
          await sleep(POLL_INTERVAL_MS);
          continue;
        }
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

  function figurePhotosText(figure) {
    const parts = [];
    if (figure && Number.isInteger(figure.photoCount) && figure.photoCount > 0) {
      parts.push(`${figure.photoCount} фото`);
      if (figure.status === 'DONE' && figure.selectedOrdinal != null && Number.isInteger(figure.selectedOrdinal)) {
        parts.push(`кадр ${figure.selectedOrdinal}/${figure.photoCount}`);
      }
    }
    const quality = qualityLabel(figure && figure.quality);
    if (quality) parts.push(quality);
    return parts.join(' · ');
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

    li.append(head, row);
    const photos = figurePhotosText(figure);
    if (photos) {
      const meta = document.createElement('div');
      meta.className = 'figure-item-photos';
      meta.textContent = photos;
      li.append(meta);
    }
    li.append(actions);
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
    viewer.addEventListener('load', () => {
      if (customElements.get('model-viewer') && viewer.canActivateAR === false) {
        hint.textContent = 'На этом устройстве AR недоступно: открой ссылку в Chrome или Safari на телефоне с поддержкой AR. Модель можно вращать вручную.';
      }
    });
    new MutationObserver((mutations) => {
      for (const mutation of mutations) {
        if (mutation.attributeName === 'ar-status' && viewer.getAttribute('ar-status') === 'failed') {
          hint.textContent = 'AR не запустился. Попробуй ещё раз или открой ссылку в Chrome/Safari.';
        }
      }
    }).observe(viewer, { attributes: true, attributeFilter: ['ar-status'] });
    viewer.addEventListener('error', () => { hint.textContent = 'Не удалось открыть 3D. Обнови страницу, чтобы повторить.'; });
  }

  // ---------- Камера на странице (AR-оверлей без установки приложений) ----------

  function wireCameraMode(viewer, stage, button) {
    if (!button || !navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return;
    let active = false;
    const video = document.createElement('video');
    video.className = 'camera-feed';
    video.muted = true;
    video.autoplay = true;
    video.playsInline = true;
    video.setAttribute('playsinline', '');
    video.setAttribute('aria-hidden', 'true');

    function stopCamera() {
      if (video.srcObject) {
        video.srcObject.getTracks().forEach((track) => track.stop());
        video.srcObject = null;
      }
      video.remove();
      active = false;
      stage.classList.remove('camera-mode');
      viewer.shadowIntensity = 1;
      button.textContent = 'Смотреть через камеру';
      button.classList.remove('button-white');
      button.classList.add('button-primary');
    }

    button.addEventListener('click', async () => {
      if (active) { stopCamera(); return; }
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { facingMode: 'environment' },
          audio: false,
        });
        active = true;
        stage.classList.add('camera-mode');
        stage.insertBefore(video, stage.firstChild);
        video.srcObject = stream;
        await video.play().catch(() => {});
        viewer.shadowIntensity = 0;
        button.textContent = 'Закрыть камеру';
        button.classList.add('button-white');
        button.classList.remove('button-primary');
        announce('Наведи камеру на стол или полку. Фигурку можно двигать и приближать пальцами.');
      } catch (error) {
        announce(error && error.name === 'NotAllowedError'
          ? 'Доступ к камере не разрешён. Разреши камеру в настройках браузера или открой страницу в Chrome/Safari.'
          : 'Камера недоступна. Открой страницу в Chrome или Safari на телефоне.');
      }
    });
  }

  // ---------- События ----------

  input.addEventListener('change', () => { addPhotos(input.files).catch(() => showError('Не удалось прочитать файлы. Попробуй ещё раз.')); });
  dropZone.addEventListener('click', () => input.click());
  let dragDepth = 0;
  dropZone.addEventListener('dragenter', (event) => { event.preventDefault(); dragDepth += 1; dropZone.classList.add('dragging'); });
  dropZone.addEventListener('dragover', (event) => { event.preventDefault(); event.dataTransfer.dropEffect = 'copy'; });
  dropZone.addEventListener('dragleave', (event) => { event.preventDefault(); dragDepth -= 1; if (dragDepth <= 0) dropZone.classList.remove('dragging'); });
  dropZone.addEventListener('drop', (event) => {
    event.preventDefault(); dragDepth = 0; dropZone.classList.remove('dragging');
    addPhotos(event.dataTransfer.files).catch(() => showError('Не удалось прочитать файлы. Попробуй ещё раз.'));
  });
  window.addEventListener('dragover', (event) => { if (event.dataTransfer.types.includes('Files')) event.preventDefault(); });
  window.addEventListener('drop', (event) => { if (event.dataTransfer.types.includes('Files')) event.preventDefault(); });
  $('#remove-all-photos').addEventListener('click', () => { clearPhotos(); dropZone.focus(); });
  generate.addEventListener('click', () => { uploadFigure().catch(() => showError('Не удалось отправить фотографии. Попробуй ещё раз.')); });
  window.addEventListener('waifu:logout', () => { clearPhotos(); resetOwnerState(); });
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
  wireCameraMode(guestViewer, guestStage, $('#guest-cam'));
  wireCameraMode(figureViewer, figureStage, $('#figure-cam'));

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
    for (const url of previewUrls) URL.revokeObjectURL(url);
    if (modelObjectUrl) URL.revokeObjectURL(modelObjectUrl);
  });

  if (isGuest) initGuest();
  else initOwner();
})();
