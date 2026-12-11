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
  viewer.querySelector = () => guidance;
  viewer.canActivateAR = capable;
  viewer.getDimensions = () => ({ x: 0.1, y: 0.2, z: 0.08 });
  let activations = 0, publications = 0, changedHeight;
  viewer.activateAR = async () => { activations += 1; };
  const fields = Object.fromEntries(['height', 'fixed', 'start', 'native', 'status', 'dimensions']
    .map(name => [`[data-ar-${name}]`, new Element()]));
  const panel = { querySelector: name => fields[name] };
  const modelUrl = () => publicModel ? 'https://waifu.example/f/token/model.glb?heightCm=20' : null;
  const options = {
    initialHeight: 20, publicModelUrl: modelUrl, shareUrl: () => 'https://waifu.example/f/token?heightCm=20',
    heightChanged: async value => { changedHeight = value; },
    publish: async () => { publications += 1; publicModel = true; viewer.emit('load'); },
  };
  const controller = context.WaifuAR.mount(viewer, panel, options);
  const field = name => fields[`[data-ar-${name}]`];
  return { api: context.WaifuAR, viewer, controller, field, guidance,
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
  assert.match(f.field('status').textContent, /Высота 20 см/);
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
  assert.equal(f.viewer.attributes.get('ar-scale'), 'auto');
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
