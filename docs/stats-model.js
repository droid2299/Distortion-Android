// UTC calendar dates are sortable. Absence means unknown, including before tracking began.
export function addUtcDays(day, delta) {
  const date = new Date(day + "T00:00:00Z");
  date.setUTCDate(date.getUTCDate() + delta);
  return date.toISOString().slice(0, 10);
}

export function validateSnapshot(data, now = Date.now()) {
  const stamp = data?.generated_at;
  const time = Date.parse(stamp);
  if (!Number.isFinite(time) || new Date(time).toISOString() !== stamp ||
      time > now + 120000 || now - time > 300000) {
    throw new Error("Missing or outdated timestamp");
  }
  const end = stamp.slice(0, 10);
  for (const section of ["dau", "mau", "versions"]) {
    const map = data[section];
    if (!map || typeof map !== "object" || Array.isArray(map)) throw new Error("Missing " + section);
    for (const [key, count] of Object.entries(map)) {
      const day = section === "dau" ? key : key.slice(0, 7) + "-01";
      if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || day > end || addUtcDays(day, 0) !== day ||
          (section === "mau" && key.length !== 7) ||
          (section === "versions" && !/^\d{4}-\d{2}:\d{1,3}\.\d{1,3}$/.test(key)) ||
          !Number.isSafeInteger(count) || count < 0) throw new Error("Invalid " + section);
    }
  }
  if (!Object.keys(data.mau).length && !Object.keys(data.dau).length) throw new Error("No reports yet");
  return data;
}

export function monthMetrics(data, month) {
  const dates = Object.keys(data.dau).filter(day => day.startsWith(month + "-")).sort();
  const day = dates.at(-1);
  const peak = dates.reduce((best, d) => data.dau[d] > data.dau[best] ? d : best, dates[0]);
  const daily = data.dau[day];
  const monthly = data.mau[month];
  return { day, daily, monthly, peak, ratio: day && monthly ? daily / monthly * 100 : null };
}

export function rollingAverage(dau, day) {
  let sum = 0;
  for (let i = 0; i < 7; i++) {
    const n = dau[addUtcDays(day, -i)];
    if (n === undefined) return null;
    sum += n;
  }
  return sum / 7;
}
