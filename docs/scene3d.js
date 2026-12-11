import * as THREE from 'https://cdn.jsdelivr.net/npm/three@0.170.0/build/three.module.min.js';

const REDUCED_MOTION = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
 * Generates a procedural studio softbox environment texture (no external HDR downloads)
 * so brushed titanium frames, glass screens, and 3D acoustic sculptures have crisp Apple-style reflections.
 */
function buildStudioEnvMap(renderer) {
  const pmrem = new THREE.PMREMGenerator(renderer);
  const envScene = new THREE.Scene();
  envScene.background = new THREE.Color(0x050608);

  const panels = [
    { pos: [0, 6, 4], rot: [Math.PI / 2.6, 0, 0], size: [10, 4], color: 0xffffff, intensity: 4.5 },
    { pos: [-7, 2, 3], rot: [0, Math.PI / 2.4, 0], size: [7, 7], color: 0xb8ffd0, intensity: 2.6 },
    { pos: [7, 1, 2], rot: [0, -Math.PI / 2.4, 0], size: [7, 6], color: 0xc2e7ff, intensity: 2.4 },
    { pos: [0, -5, 4], rot: [-Math.PI / 2.2, 0, 0], size: [10, 4], color: 0x1a3826, intensity: 1.5 },
    { pos: [0, 2, -7], rot: [0, 0, 0], size: [12, 6], color: 0x24d665, intensity: 1.8 },
  ];

  for (const p of panels) {
    const geo = new THREE.PlaneGeometry(p.size[0], p.size[1]);
    const mat = new THREE.MeshBasicMaterial({
      color: new THREE.Color(p.color).multiplyScalar(p.intensity),
      side: THREE.DoubleSide,
    });
    const mesh = new THREE.Mesh(geo, mat);
    mesh.position.set(...p.pos);
    mesh.rotation.set(...p.rot);
    envScene.add(mesh);
  }

  const rt = pmrem.fromScene(envScene, 0.04);
  pmrem.dispose();
  return rt.texture;
}

function roundedRectShape(w, h, r) {
  const s = new THREE.Shape();
  const x = -w / 2;
  const y = -h / 2;
  s.moveTo(x + r, y);
  s.lineTo(x + w - r, y);
  s.quadraticCurveTo(x + w, y, x + w, y + r);
  s.lineTo(x + w, y + h - r);
  s.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
  s.lineTo(x + r, y + h);
  s.quadraticCurveTo(x, y + h, x, y + h - r);
  s.lineTo(x, y + r);
  s.quadraticCurveTo(x, y, x + r, y);
  return s;
}

function roundedScreenGeometry(w, h, r) {
  const shape = roundedRectShape(w, h, r);
  const geo = new THREE.ShapeGeometry(shape, 24);
  const pos = geo.attributes.position;
  const uv = new Float32Array(pos.count * 2);
  for (let i = 0; i < pos.count; i++) {
    uv[i * 2] = (pos.getX(i) + w / 2) / w;
    uv[i * 2 + 1] = (pos.getY(i) + h / 2) / h;
  }
  geo.setAttribute('uv', new THREE.BufferAttribute(uv, 2));
  return geo;
}

/**
 * Builds a real extruded 3D Pixel flagship phone with brushed titanium chamfered chassis,
 * side buttons, rear camera visor bar, and clearcoat glass screen showing a real app screenshot.
 */
function createFlagshipPhone3D(textureLoader, maxAniso, imageUrl) {
  const group = new THREE.Group();
  const w = 1.66;
  const h = 3.62;
  const radius = 0.24;
  const depth = 0.14;

  // 1. Extruded brushed-titanium chassis
  const bodyShape = roundedRectShape(w, h, radius);
  const bodyGeo = new THREE.ExtrudeGeometry(bodyShape, {
    depth,
    bevelEnabled: true,
    bevelThickness: 0.032,
    bevelSize: 0.026,
    bevelSegments: 6,
    curveSegments: 24,
  });
  bodyGeo.center();

  const titaniumMat = new THREE.MeshStandardMaterial({
    color: 0x26292e,
    metalness: 0.92,
    roughness: 0.22,
  });
  const chassis = new THREE.Mesh(bodyGeo, titaniumMat);
  group.add(chassis);

  // 2. Dark glass backplate + Pixel-inspired camera visor bar (visible when user orbits 360°)
  const backGeo = roundedScreenGeometry(w - 0.08, h - 0.08, radius - 0.03);
  const backMat = new THREE.MeshPhysicalMaterial({
    color: 0x101315,
    metalness: 0.25,
    roughness: 0.16,
    clearcoat: 1.0,
    clearcoatRoughness: 0.08,
  });
  const backPlate = new THREE.Mesh(backGeo, backMat);
  backPlate.position.z = -(depth / 2 + 0.033);
  backPlate.rotation.y = Math.PI;
  group.add(backPlate);

  const visorShape = roundedRectShape(w - 0.24, 0.34, 0.16);
  const visorGeo = new THREE.ExtrudeGeometry(visorShape, {
    depth: 0.06,
    bevelEnabled: true,
    bevelThickness: 0.015,
    bevelSize: 0.015,
    bevelSegments: 4,
  });
  visorGeo.center();
  const visor = new THREE.Mesh(visorGeo, new THREE.MeshStandardMaterial({
    color: 0x353941,
    metalness: 0.95,
    roughness: 0.16,
  }));
  visor.position.set(0, h * 0.27, -(depth / 2 + 0.06));
  group.add(visor);

  // 3. Side hardware buttons (power & volume)
  const btnMat = new THREE.MeshStandardMaterial({ color: 0x3f444c, metalness: 0.95, roughness: 0.18 });
  const powerBtn = new THREE.Mesh(new THREE.BoxGeometry(0.03, 0.28, 0.055), btnMat);
  powerBtn.position.set(w / 2 + 0.032, 0.56, 0);
  group.add(powerBtn);
  const volBtn = new THREE.Mesh(new THREE.BoxGeometry(0.03, 0.52, 0.055), btnMat);
  volBtn.position.set(w / 2 + 0.032, 0.04, 0);
  group.add(volBtn);

  // 4. Front black glass bezel
  const bezelGeo = roundedScreenGeometry(w - 0.04, h - 0.04, radius - 0.015);
  const bezelMat = new THREE.MeshPhysicalMaterial({
    color: 0x050506,
    metalness: 0.1,
    roughness: 0.08,
    clearcoat: 1.0,
    clearcoatRoughness: 0.06,
  });
  const bezel = new THREE.Mesh(bezelGeo, bezelMat);
  bezel.position.z = depth / 2 + 0.033;
  group.add(bezel);

  // 5. Crisp OLED screen texture
  const tex = textureLoader.load(imageUrl);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.anisotropy = Math.min(maxAniso, 16);
  tex.minFilter = THREE.LinearMipmapLinearFilter;
  tex.magFilter = THREE.LinearFilter;

  const screenGeo = roundedScreenGeometry(w - 0.12, h - 0.12, radius - 0.05);
  const screenMat = new THREE.MeshStandardMaterial({
    map: tex,
    emissive: new THREE.Color(0xffffff),
    emissiveMap: tex,
    emissiveIntensity: 0.88,
    roughness: 0.12,
    metalness: 0.04,
  });
  const screen = new THREE.Mesh(screenGeo, screenMat);
  screen.position.z = depth / 2 + 0.036;
  group.add(screen);

  // 6. Subtle glass specular sheen overlay on top of the screen
  const glassMat = new THREE.MeshPhysicalMaterial({
    color: 0xffffff,
    transparent: true,
    opacity: 0.07,
    roughness: 0.04,
    metalness: 0.1,
    clearcoat: 1.0,
    clearcoatRoughness: 0.04,
  });
  const glass = new THREE.Mesh(screenGeo, glassMat);
  glass.position.z = depth / 2 + 0.04;
  group.add(glass);

  return group;
}

/**
 * Hero 3D Studio Stage: 3 extruded titanium flagship phones + orbiting 3D glossy acoustic rings
 * and sculpted pearls. Scrubs smoothly with page scroll, responds to pointer parallax, and supports
 * click-and-drag 360° inspection.
 */
function initHero3D() {
  const stage = document.getElementById('hero-stage');
  const canvas = document.getElementById('hero-3d-canvas');
  if (!stage || !canvas) return;

  let renderer;
  try {
    renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: 'high-performance' });
  } catch {
    return; // Graceful fallback to 2D CSS phones
  }
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.08;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  scene.environment = buildStudioEnvMap(renderer);

  const camera = new THREE.PerspectiveCamera(32, 1, 0.1, 100);
  camera.position.set(0, 0.1, 8.6);

  // Studio 3-point lighting
  scene.add(new THREE.AmbientLight(0xffffff, 0.35));
  const keyLight = new THREE.DirectionalLight(0xffffff, 1.9);
  keyLight.position.set(3, 5, 6);
  scene.add(keyLight);
  const rimGreen = new THREE.PointLight(0x1ed760, 7, 16);
  rimGreen.position.set(-4.2, 2.2, 2.5);
  scene.add(rimGreen);
  const rimCool = new THREE.PointLight(0x7be0ff, 5, 16);
  rimCool.position.set(4.5, -1.5, 2.2);
  scene.add(rimCool);

  const rig = new THREE.Group();
  scene.add(rig);

  const loader = new THREE.TextureLoader();
  const maxAniso = renderer.capabilities.getMaxAnisotropy();

  const centerPhone = createFlagshipPhone3D(loader, maxAniso, 'screenshots/v1.3.0/daily-mixes.jpg');
  const leftPhone = createFlagshipPhone3D(loader, maxAniso, 'screenshots/v1.3.0/wrapped.jpg');
  const rightPhone = createFlagshipPhone3D(loader, maxAniso, 'screenshots/v1.3.0/ai-dj.jpg');

  leftPhone.scale.setScalar(0.84);
  rightPhone.scale.setScalar(0.84);

  rig.add(centerPhone, leftPhone, rightPhone);

  // Orbiting 3D glossy acoustic torus rings & sculpted pearls
  const ringMatA = new THREE.MeshPhysicalMaterial({
    color: 0x26e870,
    metalness: 0.78,
    roughness: 0.14,
    clearcoat: 1.0,
    transparent: true,
    opacity: 0.72,
  });
  const ringMatB = new THREE.MeshPhysicalMaterial({
    color: 0x9de6ff,
    metalness: 0.85,
    roughness: 0.12,
    clearcoat: 1.0,
    transparent: true,
    opacity: 0.55,
  });

  const ringA = new THREE.Mesh(new THREE.TorusGeometry(2.65, 0.032, 24, 128), ringMatA);
  ringA.position.set(0, -0.1, -1.2);
  ringA.rotation.set(1.25, 0.25, 0.3);
  rig.add(ringA);

  const ringB = new THREE.Mesh(new THREE.TorusGeometry(3.25, 0.022, 24, 128), ringMatB);
  ringB.position.set(0, 0.15, -1.5);
  ringB.rotation.set(1.05, -0.45, -0.2);
  rig.add(ringB);

  const orbGeo = new THREE.IcosahedronGeometry(0.24, 3);
  const orbMatEmerald = new THREE.MeshPhysicalMaterial({
    color: 0x1ed760,
    metalness: 0.3,
    roughness: 0.1,
    clearcoat: 1.0,
    clearcoatRoughness: 0.05,
  });
  const orbMatSilver = new THREE.MeshPhysicalMaterial({
    color: 0xd8f5e5,
    metalness: 0.92,
    roughness: 0.12,
    clearcoat: 1.0,
  });
  const orbMatCyan = new THREE.MeshPhysicalMaterial({
    color: 0x8be4ff,
    metalness: 0.4,
    roughness: 0.1,
    clearcoat: 1.0,
  });

  const orbs = [
    { mesh: new THREE.Mesh(orbGeo, orbMatEmerald), base: [-2.85, 1.45, 0.65], amp: 0.18, speed: 1.15, phase: 0 },
    { mesh: new THREE.Mesh(orbGeo, orbMatSilver),  base: [2.95, 1.25, 0.55],  amp: 0.22, speed: 0.95, phase: 1.8 },
    { mesh: new THREE.Mesh(orbGeo, orbMatCyan),    base: [1.65, -1.35, 1.15], amp: 0.14, speed: 1.35, phase: 3.1 },
  ];
  orbs[1].mesh.scale.setScalar(0.75);
  orbs[2].mesh.scale.setScalar(0.55);
  orbs.forEach((o) => {
    o.mesh.position.set(...o.base);
    rig.add(o.mesh);
  });

  // Resize handler
  function resize() {
    const rect = stage.getBoundingClientRect();
    const w = Math.max(1, rect.width);
    const h = Math.max(1, rect.height);
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    // Pull back slightly on narrow mobile viewports so all phones stay framed cleanly
    const compact = w < 640;
    camera.position.z = compact ? 10.6 : 9.0;
    leftPhone.visible = !compact;
    rightPhone.visible = !compact;
    camera.updateProjectionMatrix();
  }
  resize();
  window.addEventListener('resize', resize, { passive: true });

  // Pointer parallax + interactive 360° drag-to-spin on the hero stage
  let targetPointerX = 0;
  let targetPointerY = 0;
  let pointerX = 0;
  let pointerY = 0;
  let dragging = false;
  let dragStartX = 0;
  let dragRotY = 0;
  let targetDragRotY = 0;

  window.addEventListener('pointermove', (e) => {
    if (dragging) {
      targetDragRotY += (e.clientX - dragStartX) * 0.008;
      dragStartX = e.clientX;
      return;
    }
    targetPointerX = (e.clientX / window.innerWidth - 0.5) * 2;
    targetPointerY = (e.clientY / window.innerHeight - 0.5) * 2;
  }, { passive: true });

  canvas.addEventListener('pointerdown', (e) => {
    dragging = true;
    dragStartX = e.clientX;
    canvas.setPointerCapture?.(e.pointerId);
  });
  const endDrag = () => {
    dragging = false;
    // Smoothly spring back to the hero front angle after inspecting the 3D titanium back
    targetDragRotY = 0;
  };
  canvas.addEventListener('pointerup', endDrag);
  canvas.addEventListener('pointercancel', endDrag);

  // Scroll progress through the hero (0 at top -> 1 scrolled past)
  let scrollProgress = 0;
  function updateScroll() {
    const rect = stage.getBoundingClientRect();
    const vh = window.innerHeight || 800;
    scrollProgress = THREE.MathUtils.clamp((vh - rect.top) / (vh + rect.height), 0, 1);
  }
  updateScroll();
  window.addEventListener('scroll', updateScroll, { passive: true });

  let inView = true;
  const io = new IntersectionObserver((entries) => {
    inView = entries[0]?.isIntersecting ?? true;
  }, { threshold: 0.02 });
  io.observe(stage);

  let firstFramePainted = false;
  const clock = new THREE.Clock();

  function animate() {
    requestAnimationFrame(animate);
    if (!inView) return;

    const t = REDUCED_MOTION() ? 0 : clock.getElapsedTime();
    pointerX += (targetPointerX - pointerX) * 0.06;
    pointerY += (targetPointerY - pointerY) * 0.06;
    dragRotY += (targetDragRotY - dragRotY) * 0.09;

    // Scroll-scrubbed choreography (AirPods Pro hero feel)
    const s = scrollProgress;
    centerPhone.position.set(0, -0.35 + s * 0.45 + Math.sin(t * 1.1) * 0.06, 0.45 + s * 0.25);
    centerPhone.rotation.set(
      0.08 - s * 0.1 + pointerY * 0.08,
      -0.18 + s * 0.24 + pointerX * 0.14 + dragRotY,
      -0.02 + Math.sin(t * 0.7) * 0.015
    );

    const spread = 1.98 + s * 0.55;
    leftPhone.position.set(-spread, -0.58 + s * 0.2 + Math.sin(t * 1.0 + 1.2) * 0.08, -0.82 + s * 0.35);
    leftPhone.rotation.set(0.06 + pointerY * 0.06, 0.38 - s * 0.14 + pointerX * 0.1 + dragRotY * 0.35, 0.07);

    rightPhone.position.set(spread, -0.52 + s * 0.22 + Math.sin(t * 1.0 + 2.6) * 0.08, -0.82 + s * 0.35);
    rightPhone.rotation.set(0.06 + pointerY * 0.06, -0.38 + s * 0.14 + pointerX * 0.1 + dragRotY * 0.35, -0.07);

    ringA.rotation.z = 0.3 + t * 0.18 + s * 0.8;
    ringA.rotation.x = 1.25 + Math.sin(t * 0.6) * 0.08;
    ringB.rotation.z = -0.2 - t * 0.14 - s * 0.6;
    ringB.rotation.y = -0.45 + Math.cos(t * 0.5) * 0.1;

    for (const o of orbs) {
      o.mesh.position.y = o.base[1] + Math.sin(t * o.speed + o.phase) * o.amp;
      o.mesh.rotation.x = t * 0.45 + o.phase;
      o.mesh.rotation.y = t * 0.6 + o.phase;
    }

    renderer.render(scene, camera);
    if (!firstFramePainted) {
      firstFramePainted = true;
      stage.classList.add('webgl-ready');
    }
  }
  animate();
}

/**
 * Interactive 3D Spatial Acoustics Sculpture in the Acoustic Craft chapter:
 * Real-time harmonic vertex-displaced glossy metallic core + 6 pulsing 3D soundwave rings +
 * orbiting spatial spheres. Switches live between Auto-EQ, Spatial Audio, and Sleep Wind-Down modes.
 */
function initAcoustics3D() {
  const wrap = document.getElementById('acoustics-3d-wrap');
  const canvas = document.getElementById('acoustics-3d-canvas');
  if (!wrap || !canvas) return;

  let renderer;
  try {
    renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: 'high-performance' });
  } catch {
    return;
  }
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.12;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  scene.environment = buildStudioEnvMap(renderer);

  const camera = new THREE.PerspectiveCamera(38, 1, 0.1, 100);
  camera.position.set(0, 0.3, 6.2);

  scene.add(new THREE.AmbientLight(0xffffff, 0.4));
  const key = new THREE.DirectionalLight(0xffffff, 2.0);
  key.position.set(4, 5, 5);
  scene.add(key);
  const accentLight = new THREE.PointLight(0x1ed760, 12, 18);
  accentLight.position.set(-3, 2, 3);
  scene.add(accentLight);
  const fillLight = new THREE.PointLight(0x64d2ff, 8, 18);
  fillLight.position.set(3.5, -2, 2.5);
  scene.add(fillLight);

  const rig = new THREE.Group();
  scene.add(rig);

  // Deformable metallic harmonic core
  const coreGeo = new THREE.IcosahedronGeometry(1.02, 5);
  const basePositions = Float32Array.from(coreGeo.attributes.position.array);
  const coreMat = new THREE.MeshPhysicalMaterial({
    color: 0x1ed760,
    metalness: 0.72,
    roughness: 0.14,
    clearcoat: 1.0,
    clearcoatRoughness: 0.06,
  });
  const core = new THREE.Mesh(coreGeo, coreMat);
  rig.add(core);

  // 6 concentric 3D soundwave rings
  const rings = [];
  for (let i = 0; i < 6; i++) {
    const r = 1.48 + i * 0.28;
    const tube = 0.026 - i * 0.0022;
    const mat = new THREE.MeshPhysicalMaterial({
      color: i % 2 === 0 ? 0x3ef080 : 0x8be4ff,
      metalness: 0.85,
      roughness: 0.12,
      clearcoat: 1.0,
      transparent: true,
      opacity: 0.82 - i * 0.09,
    });
    const mesh = new THREE.Mesh(new THREE.TorusGeometry(r, Math.max(0.012, tube), 20, 120), mat);
    rig.add(mesh);
    rings.push({ mesh, mat, index: i });
  }

  // 4 orbiting spatial sound-source pearls
  const satellites = [];
  const satGeo = new THREE.SphereGeometry(0.11, 24, 24);
  const satMat = new THREE.MeshPhysicalMaterial({
    color: 0xffffff,
    metalness: 0.9,
    roughness: 0.1,
    clearcoat: 1.0,
  });
  for (let i = 0; i < 4; i++) {
    const m = new THREE.Mesh(satGeo, satMat);
    rig.add(m);
    satellites.push({ mesh: m, angleOffset: (Math.PI / 2) * i, radius: 2.35 + (i % 2) * 0.45 });
  }

  // Acoustic modes
  const MODES = {
    eq: {
      coreColor: new THREE.Color(0x1ed760),
      lightColor: new THREE.Color(0x1ed760),
      amp: 0.17,
      freq: 2.8,
      speed: 2.1,
      ringSpread: 0.42,
      caption: 'Per-Headphone Auto-EQ — custom frequency & bass curves recalled per output device.',
    },
    spatial: {
      coreColor: new THREE.Color(0x38d6ff),
      lightColor: new THREE.Color(0x64d2ff),
      amp: 0.12,
      freq: 3.6,
      speed: 1.7,
      ringSpread: 1.15,
      caption: 'Adaptive Spatial Width — wider acoustic staging tuned cleanly for headphones and speakers.',
    },
    sleep: {
      coreColor: new THREE.Color(0x8be3b5),
      lightColor: new THREE.Color(0x6ad99b),
      amp: 0.055,
      freq: 1.5,
      speed: 0.75,
      ringSpread: 0.22,
      caption: 'Smart Sleep Wind-Down — gentle low-pass roll-off softens highs as the timer fades out.',
    },
  };

  let activeMode = MODES.eq;
  const captionEl = document.getElementById('acoustics-3d-caption');
  document.querySelectorAll('[data-acoustic-mode]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const key = btn.dataset.acousticMode;
      if (!MODES[key]) return;
      activeMode = MODES[key];
      document.querySelectorAll('[data-acoustic-mode]').forEach((b) => {
        b.setAttribute('aria-pressed', b === btn ? 'true' : 'false');
      });
      if (captionEl) captionEl.textContent = activeMode.caption;
    });
  });

  // Drag-to-orbit on the acoustics stage
  let drag = false;
  let lastX = 0;
  let lastY = 0;
  let rotX = 0.28;
  let rotY = 0;
  let targetRotX = 0.28;
  let targetRotY = 0;

  canvas.addEventListener('pointerdown', (e) => {
    drag = true;
    lastX = e.clientX;
    lastY = e.clientY;
    canvas.setPointerCapture?.(e.pointerId);
  });
  window.addEventListener('pointermove', (e) => {
    if (!drag) return;
    targetRotY += (e.clientX - lastX) * 0.01;
    targetRotX = THREE.MathUtils.clamp(targetRotX + (e.clientY - lastY) * 0.008, -1.1, 1.1);
    lastX = e.clientX;
    lastY = e.clientY;
  }, { passive: true });
  window.addEventListener('pointerup', () => { drag = false; });

  function resize() {
    const rect = wrap.getBoundingClientRect();
    const w = Math.max(1, rect.width);
    const h = Math.max(1, rect.height);
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.position.z = w < 600 ? 7.6 : 6.1;
    camera.updateProjectionMatrix();
  }
  resize();
  window.addEventListener('resize', resize, { passive: true });

  let inView = false;
  const io = new IntersectionObserver((entries) => {
    inView = entries[0]?.isIntersecting ?? false;
  }, { rootMargin: '240px 0px', threshold: 0.01 });
  io.observe(wrap);

  // Paint initial frame immediately so the sculpture is already crisp the instant it scrolls in.
  renderer.render(scene, camera);

  let curAmp = activeMode.amp;
  let curSpread = activeMode.ringSpread;
  const clock = new THREE.Clock();

  function animate() {
    requestAnimationFrame(animate);
    if (!inView) return;

    const dt = Math.min(clock.getDelta(), 0.05);
    const t = REDUCED_MOTION() ? 0 : clock.elapsedTime;

    coreMat.color.lerp(activeMode.coreColor, 0.06);
    accentLight.color.lerp(activeMode.lightColor, 0.06);
    curAmp += (activeMode.amp - curAmp) * 0.06;
    curSpread += (activeMode.ringSpread - curSpread) * 0.06;

    // Harmonic vertex displacement on the metallic 3D core
    const pos = coreGeo.attributes.position;
    const freq = activeMode.freq;
    const spd = activeMode.speed;
    for (let i = 0; i < pos.count; i++) {
      const ix = i * 3;
      const bx = basePositions[ix];
      const by = basePositions[ix + 1];
      const bz = basePositions[ix + 2];
      const wave =
        Math.sin(bx * freq + t * spd) *
        Math.cos(by * freq - t * spd * 0.8) *
        Math.sin(bz * freq + t * spd * 0.6);
      const scale = 1 + wave * curAmp;
      pos.setXYZ(i, bx * scale, by * scale, bz * scale);
    }
    pos.needsUpdate = true;
    coreGeo.computeVertexNormals();

    if (!drag && !REDUCED_MOTION()) {
      targetRotY += dt * 0.25;
    }
    rotX += (targetRotX - rotX) * 0.08;
    rotY += (targetRotY - rotY) * 0.08;
    rig.rotation.set(rotX, rotY, 0);

    rings.forEach(({ mesh, index }) => {
      const phase = index * 0.55;
      mesh.rotation.x = Math.PI / 2 + Math.sin(t * 0.8 + phase) * curSpread;
      mesh.rotation.y = Math.cos(t * 0.65 + phase) * curSpread;
      const pulse = 1 + Math.sin(t * spd - phase) * 0.045;
      mesh.scale.setScalar(pulse);
    });

    satellites.forEach((s, idx) => {
      const a = s.angleOffset + t * (0.65 + idx * 0.12);
      s.mesh.position.set(
        Math.cos(a) * s.radius,
        Math.sin(a * 1.4) * (0.7 * curSpread + 0.25),
        Math.sin(a) * s.radius
      );
    });

    renderer.render(scene, camera);
  }
  animate();
}

initHero3D();
initAcoustics3D();
