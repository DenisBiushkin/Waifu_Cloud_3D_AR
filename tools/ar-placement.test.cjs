const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync(require('node:path').join(__dirname, '../src/main/resources/static/js/ar-placement.js'), 'utf8');

class Element extends EventTarget {
  constructor() { super(); this.attributes = new Map(); this.textContent = ''; this.disabled = false; this.value = ''; this.checked = true; }
  setAttribute(name, value) { this.attributes.set(name, value); }
  hasAttribute(name) { return this.attributes.has(name); }
  removeAttribute(name) { this.attributes.delete(name); }
  setCustomValidity(message) { this.validationMessage = message; }
  reportValidity() { this.reportedInvalid = true; }
  emit(name, detail) { const event = new Event(name); event.detail = detail; this.dispatchEvent(event); }
}

function fixture({ secure = true, publicModel = true, capable = true } = {}) {
  const context = {
    URL, URLSearchParams, navigator: { userAgent: 'Android Chrome' },
    location: { href: 'https://waifu.example/f/token', hash: '' }, isSecureContext: secure,
    addEventListener() {}, setTimeout() { return 1; }, clearTimeout() {},
  };
  vm.runInNewContext(source, context);
  const viewer = new Element();
  const guidance = new Element();
  const sizePanel = new Element();
  const sizeFields = Object.fromEntries(['live-height', 'live-footprint', 'live-slider', 'smaller', 'larger', 'reset-size']
    .map(name => [`[data-ar-${name}]`, new Element()]));
  sizePanel.querySelector = name => sizeFields[name];
  viewer.querySelector = selector => selector === '.ar-guidance' ? guidance : sizePanel;
  viewer.canActivateAR = capable;
  viewer.scale = '1 1 1';
  viewer.updateComplete = Promise.resolve();
  viewer.getDimensions = () => {
    const scale = Number(viewer.scale.split(' ')[0]);
    return { x: 0.1 * scale, y: 0.2 * scale, z: 0.08 * scale };
  };
  let activations = 0, publications = 0, changedHeight;
  viewer.activateAR = async () => { activations += 1; };
  const fields = Object.fromEntries(['height', 'fixed', 'start', 'native', 'status', 'dimensions']
    .map(name => [`[data-ar-${name}]`, new Element()]));
  fields['[data-ar-fixed]'].checked = false;
  const panel = { querySelector: name => fields[name] };
  const modelUrl = () => publicModel ? 'https://waifu.example/f/token/model.glb?heightCm=20' : null;
  const options = {
    initialHeight: 20, publicModelUrl: modelUrl, shareUrl: () => 'https://waifu.example/f/token?heightCm=20',
    heightChanged: async value => { changedHeight = value; },
    publish: async () => { publications += 1; publicModel = true; viewer.emit('load'); },
  };
  const controller = context.WaifuAR.mount(viewer, panel, options);
  const field = name => fields[`[data-ar-${name}]`];
  const size = name => sizeFields[`[data-ar-${name}]`];
  return { api: context.WaifuAR, viewer, controller, field, guidance, sizePanel, size,
    counts: () => ({ activations, publications }), changed: () => changedHeight };
}

const flush = () => new Promise(resolve => setImmediate(resolve));

test('size survives model/share URLs and native AR intent, without credentials or blobs', () => {
  const { api } = fixture();
  assert.equal(api.withHeight('/f/token?foo=bar', 30), 'https://waifu.example/f/token?foo=bar&heightCm=30');
  assert.equal(api.height('NaN'), 20);
  assert.equal(api.height(100), 100);
  const model = 'https://waifu.example/f/token/model.glb?heightCm=30';
  const intent = api.sceneViewerUrl(model, 'https://waifu.example/f/token?heightCm=30', true);
  assert.match(intent, /mode=ar_only/);
  assert.match(intent, /resizable=false/);
  assert.match(intent, /package=com.google.ar.core/);
  assert.ok(intent.includes(encodeURIComponent(model)));
  assert.ok(intent.includes(encodeURIComponent('https://waifu.example/f/token?heightCm=30#ar-unavailable')));
  assert.equal(api.sceneViewerUrl('http://localhost/model.glb', 'https://waifu.example/', true), null);
});

test('AR waits for model loading and reports dimensions in centimetres', () => {
  const f = fixture();
  assert.equal(f.field('start').disabled, true);
  f.viewer.emit('load');
  assert.equal(f.field('start').disabled, false);
  assert.match(f.field('dimensions').textContent, /10 × 20 × 8 см/);
  f.controller.loading();
  assert.equal(f.field('start').disabled, true);
  f.viewer.emit('error');
  assert.match(f.field('status').textContent, /не загрузилась/);
});

test('publishing and starting AR use separate taps, preserving the XR user gesture', async () => {
  const f = fixture({ publicModel: false });
  f.viewer.emit('load');
  assert.match(f.field('start').textContent, /Создать ссылку/);
  f.field('start').emit('click');
  await flush();
  assert.deepEqual(f.counts(), { activations: 0, publications: 1 });
  f.field('start').emit('click');
  await flush();
  assert.deepEqual(f.counts(), { activations: 1, publications: 1 });
});

test('tracks searching, placement, loss of tracking and ending the AR session', () => {
  const f = fixture();
  f.viewer.emit('load');
  f.viewer.emit('ar-status', { status: 'session-started' });
  assert.equal(f.field('height').disabled, true);
  assert.match(f.guidance.textContent, /коснись места/);
  f.viewer.emit('ar-status', { status: 'object-placed' });
  assert.match(f.field('status').textContent, /кнопками справа/);
  f.viewer.emit('ar-tracking', { status: 'not-tracking' });
  assert.match(f.guidance.textContent, /потеряла поверхность/);
  f.viewer.emit('ar-tracking', { status: 'tracking' });
  assert.match(f.guidance.textContent, /продолжить примерку/);
  f.viewer.emit('ar-status', { status: 'not-presenting' });
  assert.equal(f.field('height').disabled, false);
});

test('validates height before reloading and switches between fixed and free scaling', async () => {
  const f = fixture();
  f.viewer.emit('load');
  f.field('height').value = '020';
  f.field('height').emit('change');
  await flush();
  assert.equal(f.changed(), undefined);
  assert.equal(f.field('start').disabled, false);
  f.field('height').value = '0';
  f.field('height').emit('change');
  await flush();
  assert.equal(f.changed(), undefined);
  assert.equal(f.field('height').reportedInvalid, true);
  f.field('height').value = '35';
  f.field('height').emit('change');
  await flush();
  assert.equal(f.changed(), 35);
  f.viewer.emit('load');
  f.field('fixed').checked = false;
  f.field('fixed').emit('change');
  assert.equal(f.viewer.attributes.get('ar-scale'), 'fixed');
  assert.match(f.field('native').href, /resizable=true/);
});

test('unsupported XR offers native Google AR; insecure pages do not start a camera session', () => {
  const unsupported = fixture({ capable: false });
  unsupported.viewer.emit('load');
  assert.equal(unsupported.field('start').disabled, true);
  assert.equal(unsupported.field('native').hidden, false);
  const insecure = fixture({ secure: false });
  insecure.viewer.emit('load');
  assert.equal(insecure.field('start').disabled, true);
  assert.equal(insecure.field('native').hidden, true);
  assert.match(insecure.field('status').textContent, /HTTPS/);
});

test('primary AR button does not silently launch Scene Viewer', () => {
  const html = fs.readFileSync(require('node:path').join(__dirname, '../src/main/resources/templates/index.html'), 'utf8');
  for (const id of ['guest-viewer', 'figure-viewer']) {
    const tag = html.match(new RegExp(`<model-viewer id="${id}"[^>]*>`))?.[0];
    assert.ok(tag, id);
    assert.match(tag, /ar-modes="webxr quick-look"/);
  }
});

test('failed browser AR keeps explicit Google AR recovery and restores rotation', async () => {
  const f = fixture();
  f.viewer.setAttribute('auto-rotate', '');
  f.viewer.activateAR = async () => { throw new Error('XR session rejected'); };
  f.viewer.emit('load');
  f.field('start').emit('click');
  await flush();
  assert.match(f.field('status').textContent, /Не удалось открыть AR/);
  assert.equal(f.viewer.hasAttribute('auto-rotate'), true);
  assert.equal(f.field('native').hidden, false);
  assert.match(f.field('native').href, /^intent:/);
});

test('resizes during AR without reloading and updates all dimensions beside the model', async () => {
  const f = fixture();
  f.viewer.emit('load');
  f.viewer.emit('ar-status', { status: 'session-started' });
  f.viewer.emit('ar-status', { status: 'object-placed' });
  f.size('live-slider').value = '40';
  f.size('live-slider').emit('input');
  await flush();
  assert.equal(f.viewer.scale, '2 2 2');
  assert.equal(f.size('live-height').textContent, '40 см');
  assert.match(f.size('live-footprint').textContent, /Ш 20 · Г 16 см/);
  assert.equal(f.changed(), undefined, 'camera session must not reload the model');
  f.size('smaller').emit('click');
  await flush();
  assert.equal(f.size('live-height').textContent, '39 см');
  f.size('larger').emit('click');
  await flush();
  assert.equal(f.size('live-height').textContent, '40 см');
  f.viewer.emit('ar-status', { status: 'not-presenting' });
  await flush();
  assert.equal(f.viewer.scale, '1 1 1');
  assert.equal(f.field('height').value, 40);
  assert.equal(f.changed(), 40, 'persist to sized URL and QR only after AR ends');
});

test('size limits, locking, resetting and unchanged exit keep dimensions consistent', async () => {
  const f = fixture();
  f.viewer.emit('load');
  f.viewer.emit('ar-status', { status: 'session-started' });
  f.size('live-slider').value = '200';
  f.size('live-slider').emit('input');
  await flush();
  assert.equal(f.size('live-height').textContent, '100 см');
  assert.equal(f.size('larger').disabled, true);
  f.field('fixed').checked = true;
  f.field('fixed').emit('change');
  f.size('smaller').emit('click');
  await flush();
  assert.equal(f.size('live-height').textContent, '100 см');
  assert.equal(f.size('live-slider').disabled, true);
  f.field('fixed').checked = false;
  f.field('fixed').emit('change');
  f.size('live-slider').value = '1';
  f.size('live-slider').emit('input');
  await flush();
  assert.equal(f.size('smaller').disabled, true);
  assert.equal(f.size('live-height').textContent, '5 см');
  f.size('reset-size').emit('click');
  await flush();
  assert.equal(f.size('live-height').textContent, '20 см');
  assert.equal(f.size('reset-size').disabled, true);
  f.viewer.emit('ar-status', { status: 'not-presenting' });
  assert.equal(f.changed(), undefined);
});

test('XR touch on size controls does not place or move the model', () => {
  const f = fixture();
  const event = new Event('beforexrselect', { cancelable: true });
  f.sizePanel.dispatchEvent(event);
  assert.equal(event.defaultPrevented, true);
});
