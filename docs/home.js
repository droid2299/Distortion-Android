const $ = (s) => document.querySelector(s),
  body = document.documentElement,
  art = $(".art"),
  phone = $(".phone"),
  rig = $(".rig"),
  reduce = matchMedia("(prefers-reduced-motion:reduce)"),
  names = [
    "Now playing",
    "Daily mixes",
    "Moods",
    "Headphone EQ",
    "Listening stats",
    "AI DJ",
    "Vibe Flow",
    "Sleep timer",
    "Encrypted backups",
    "Anonymous activity",
  ],
  images = [
    "now-playing",
    "daily-mixes",
    "moods",
    "auto-eq",
    "wrapped",
    "ai-dj",
    "vibe-flow",
    "sleep-timer",
    "encrypted-backup",
    "privacy-counter",
  ].map(
    (slug, i) =>
      "screenshots/" + (i ? "v1.3.0" : "v1.0.2") + "/" + slug + ".jpg",
  );
let index = 0,
  start = null,
  paused = reduce.matches;
function theme(dark) {
  body.classList.toggle("dark", dark);
  $("#theme").setAttribute("aria-pressed", String(dark));
}
const system = matchMedia("(prefers-color-scheme:dark)");
function syncTheme() {
  let saved;
  try {
    saved = localStorage.getItem("color-scheme");
  } catch {}
  theme(saved === "dark" || (saved !== "light" && system.matches));
}
syncTheme();
system.onchange = syncTheme;
window.addEventListener("storage", syncTheme);
$("#theme").onclick = () => {
  const dark = !body.classList.contains("dark");
  theme(dark);
  try {
    if (dark === system.matches) localStorage.removeItem("color-scheme");
    else localStorage.setItem("color-scheme", dark ? "dark" : "light");
  } catch {}
};
for (let n = 12; n; n--) {
  let edge = document.createElement("div");
  edge.className = "edge";
  edge.style.transform = "translateZ(-" + n + "px)";
  phone.prepend(edge);
}
const screens = images.map((src, i) => {
  let img = new Image();
  if (!i) img.src = src;
  img.alt = "Distortion — " + names[i];
  $(".screen").append(img);
  return img;
});
const bars = Array.from({ length: 145 }, () =>
  $(".wave").appendChild(document.createElement("b")),
);
function show(i, dir = 1) {
  index = (i + names.length) % names.length;
  screens.forEach((img, j) => {
    if (j === index && !img.hasAttribute("src")) img.src = images[j];
    img.style.opacity = j === index ? 1 : 0;
    img.style.transform =
      j === index ? "none" : "translateX(" + -dir * 25 + "%) scale(.9)";
    img.setAttribute("aria-hidden", j !== index);
  });
  $("#caption").textContent = names[index];
  $("#count").textContent =
    String(index + 1).padStart(2, "0") + " / " + names.length;
  bars.forEach((bar, j) => {
    bar.classList.toggle("on", j < (bars.length * (index + 1)) / names.length);
    bar.style.height =
      4 +
      Math.abs(Math.sin(j * 1.76 + i) * Math.cos(j * 0.074 + i)) * 33 +
      8 * Math.abs(Math.sin(j * 0.46)) +
      "px";
  });
  if (!reduce.matches && dir)
    phone.animate(
      [
        { rotate: "0deg" },
        { rotate: dir * 5 + "deg", offset: 0.35 },
        { rotate: "0deg" },
      ],
      { duration: 680, easing: "cubic-bezier(.23,.78,.22,1)" },
    );
}
show(0, 0);
$("#next").onclick = () => show(index + 1);
$("#prev").onclick = () => show(index - 1, -1);
function spin() {
  body.classList.toggle("paused", paused);
  $("#spin").setAttribute(
    "aria-label",
    (paused ? "Play" : "Pause") + " record animation",
  );
  $("#spin").innerHTML =
    '<svg viewBox="0 0 20 20" fill="currentColor"><path fill="currentColor" stroke="none" d="' +
    (paused ? "M5 2L18 10 5 18Z" : "M4 3H8V17H4ZM12 3H16V17H12Z") +
    '"/></svg>';
}
spin();
$("#spin").onclick = () => {
  paused = !paused;
  spin();
};
reduce.onchange = () => {
  paused = reduce.matches;
  spin();
};
new IntersectionObserver(([e]) =>
  art.classList.toggle("off", !e.isIntersecting),
).observe(art);
art.onpointerdown = (e) => {
  start = e.clientX;
  art.setPointerCapture(e.pointerId);
};
art.onpointermove = (e) => {
  if (reduce.matches || (e.pointerType === "touch" && start === null)) return;
  let r = art.getBoundingClientRect();
  rig.style.setProperty(
    "--ry",
    ((e.clientX - r.left) / r.width - 0.5) * 20 + "deg",
  );
  rig.style.setProperty(
    "--rx",
    (0.5 - (e.clientY - r.top) / r.height) * 14 + "deg",
  );
};
function reset() {
  start = null;
  rig.style.removeProperty("--ry");
  rig.style.removeProperty("--rx");
}
art.onpointerup = (e) => {
  if (start !== null && Math.abs(start - e.clientX) > 40) {
    let dir = Math.sign(start - e.clientX);
    show(index + dir, dir);
  }
  reset();
};
art.onpointercancel = reset;
art.onpointerleave = reset;
let items = [...document.querySelectorAll("details")],
  preview = $(".preview img");
preview.src = images[1];
items.forEach(
  (el, i) =>
    (el.querySelector("summary").onclick = (e) => {
      if (el.open) return;
      e.preventDefault();
      items.forEach((d) => (d.open = d === el));
      preview.src = images[i + 1];
      preview.alt = names[i + 1];
      if (!reduce.matches) {
        preview.animate(
          [
            { opacity: 0.1, transform: "translateY(28px) rotate(4deg)" },
            { opacity: 1, transform: "none" },
          ],
          { duration: 600, easing: "cubic-bezier(.2,.8,.2,1)" },
        );
        el.querySelector("p").animate([{ opacity: 0 }, { opacity: 1 }], {
          duration: 420,
        });
      }
    }),
);

function openAnchor() {
  const target = document.getElementById(location.hash.slice(1));
  if (target?.matches("details:not([open])")) target.querySelector("summary").click();
}
window.addEventListener("hashchange", openAnchor);
openAnchor();
async function loadBuilds() {
  const repo = "droid2299/Distortion-Android";
  try {
    const response = await fetch(
      "https://api.github.com/repos/" + repo + "/releases/latest",
    );
    if (!response.ok) return;
    const { assets, tag_name: tag } = await response.json();
    if (!/^v[0-9]+[.][0-9]+[.][0-9]+$/.test(tag)) return;
    for (const link of document.querySelectorAll("[data-build]")) {
      const filename =
        "Distortion-" + tag.slice(1) + "-" + link.dataset.build + ".apk";
      if (assets.some((asset) => asset.name === filename))
        link.href =
          "https://github.com/" +
          repo +
          "/releases/download/" +
          tag +
          "/" +
          filename;
    }
  } catch {
    /* Keep the GitHub release page available offline or when rate limited. */
  }
}
loadBuilds();
