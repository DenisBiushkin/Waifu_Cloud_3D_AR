(() => {
  'use strict';
  const $ = (selector) => document.querySelector(selector);
  const input = $('#photo-input');
  const dropZone = $('#drop-zone');
  const preview = $('#photo-preview');
  const generate = $('#generate-button');
  const viewer = $('#figure-viewer');
  const dialog = $('#info-dialog');
  const MAX_BYTES = 10 * 1024 * 1024;
  let selectedFile = null;
  let previewUrl = null;
  let selectionVersion = 0;
  let toastTimer;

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

  function showError(message) {
    $('#upload-error').textContent = message;
    $('#upload-error').hidden = false;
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
  generate.addEventListener('click', () => {
    if (!selectedFile) return;
    $('#processing-note').hidden = false;
    // This frontend preview intentionally makes no upload or generation requests.
  });
  $('#account-button').addEventListener('click', () => openInfo('Твоя коллекция скоро здесь', 'Вход и личные задания появятся после подключения сервера. Сейчас можно выбрать фотографию и рассмотреть демонстрационную фигурку.'));
  $('#share-button').addEventListener('click', () => openInfo('У фигурки будет своя ссылка', 'После генерации здесь появятся ссылка и QR-код. Друг сможет открыть твою фигурку без входа. Сейчас справа показан готовый демонстрационный персонаж.'));
  $('#dialog-close').addEventListener('click', () => dialog.close());
  $('#dialog-ok').addEventListener('click', () => dialog.close());
  dialog.addEventListener('click', (event) => { if (event.target === dialog) { const r = dialog.getBoundingClientRect(); if (event.clientX < r.left || event.clientX > r.right || event.clientY < r.top || event.clientY > r.bottom) dialog.close(); } });
  $('#hero-demo').addEventListener('click', () => {
    $('#model-stage').scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'center' });
    announce('Это Луна — готовая 3D-модель для знакомства со студией.');
  });
  const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
  if (reducedMotion.matches) { viewer.removeAttribute('auto-rotate'); $('#rotate-button').setAttribute('aria-pressed', 'false'); $('#rotate-button').setAttribute('aria-label', 'Включить вращение'); }
  $('#rotate-button').addEventListener('click', () => {
    if (!customElements.get('model-viewer')) { announce('3D-просмотрщик ещё загружается.'); return; }
    const enabled = !viewer.hasAttribute('auto-rotate');
    viewer.toggleAttribute('auto-rotate', enabled);
    $('#rotate-button').setAttribute('aria-pressed', String(enabled));
    $('#rotate-button').setAttribute('aria-label', enabled ? 'Остановить вращение' : 'Включить вращение');
  });
  $('#expand-button').addEventListener('click', async () => {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else if ($('#model-stage').requestFullscreen) await $('#model-stage').requestFullscreen();
      else announce('На этом устройстве можно увеличить фигурку жестом внутри окна.');
    } catch { announce('Полный экран недоступен. Фигурку можно приближать в окне просмотра.'); }
  });
  document.addEventListener('fullscreenchange', () => $('#expand-button').setAttribute('aria-label', document.fullscreenElement ? 'Выйти из полноэкранного просмотра' : 'Развернуть 3D-просмотр'));
  viewer.addEventListener('error', () => { $('#viewer-hint').textContent = 'Не удалось открыть 3D. Обнови страницу, чтобы повторить.'; });

  // Keep the poster and the rest of the page usable when the CDN is unavailable.
  const component = document.createElement('script');
  component.type = 'module';
  component.src = 'https://cdn.jsdelivr.net/npm/@google/model-viewer@4.0.0/dist/model-viewer.min.js';
  component.addEventListener('error', () => { $('#viewer-hint').textContent = 'Статичный пример · для 3D нужен доступ к интернету'; });
  document.head.append(component);
  window.addEventListener('pagehide', () => { if (previewUrl) URL.revokeObjectURL(previewUrl); });
})();
