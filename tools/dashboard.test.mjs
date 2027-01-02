import test from "node:test";
import assert from "node:assert/strict";
import { addUtcDays, monthMetrics, rollingAverage, validateSnapshot } from "../docs/stats-model.js";

const snapshot = {
  dau: {"2026-12-18":8, "2026-12-31":7, "2027-01-01":5},
  mau: {"2026-12":29, "2027-01":5},
  versions: {"2026-12:1.3":28},
  generated_at: "2027-01-01T21:55:10.702Z",
};
const now = Date.parse(snapshot.generated_at);
test("the ratio and peak use only the selected UTC month", () => {
  const dec = monthMetrics(validateSnapshot(snapshot, now), "2026-12");
  assert.equal(dec.day, "2026-12-31");
  assert.equal(dec.ratio.toFixed(1), "24.1");
  assert.equal(dec.peak, "2026-12-18");
  assert.equal(monthMetrics(snapshot, "2027-01").peak, "2027-01-01");
  assert.equal(monthMetrics(snapshot, "2026-11").ratio, null);
});

test("missing days differ from zero across leap day", () => {
  const end = "2024-03-01";
  const days = Object.fromEntries(Array.from({length:7}, (_,i) => [addUtcDays(end,-i), i]));
  assert.equal(rollingAverage(days,end),3);
  delete days["2024-02-29"];
  assert.equal(rollingAverage(days,end),null);
});

test("reject empty, stale, future, malformed and negative reports", () => {
  for (const patch of [{mau:[]},{versions:null},{dau:{"2026-02-30":2}},{mau:{"2026-12":-1}},
    {dau:{},mau:{}},{dau:{"2027-01-02":1}},{versions:{"2026-12:bad":2}},{generated_at:""}]) {
    assert.throws(() => validateSnapshot({...snapshot,...patch},now));
  }
  assert.throws(() => validateSnapshot({},now));
  assert.throws(() => validateSnapshot(snapshot,now+300001));
});

import { githubMetrics, monthlyChange } from "../docs/release-metrics.js";

test("month growth skips open, missing and zero baselines across years", () => {
  const mau = {"2026-12": 20, "2027-01": 25, "2027-02": 0, "2027-03": 2};
  assert.equal(monthlyChange(mau, "2027-01", "2027-02"),25);
  assert.equal(monthlyChange(mau, "2027-01", "2027-01"),null);
  assert.equal(monthlyChange(mau, "2026-12", "2027-01"),null);
  assert.equal(monthlyChange(mau, "2027-03", "2027-04"),null);
});

test("aggregate published stable APK assets across pages exactly once", async () => {
  const release = {tag_name:"v2", published_at:"2026-12-31T12:00:00Z", assets:[
    {name:"phone.apk",download_count:3},{name:"TV.APK",download_count:2},{name:"SHA256SUMS",download_count:99},
  ]};
  const replies = [
    {stargazers_count:5,forks_count:2},
    [release,...Array(99).fill({...release,prerelease:true})],
    [release,{...release,tag_name:"draft",draft:true},{...release,tag_name:"v1",published_at:"2026-12-01T12:00:00Z"}],
  ];
  const data = await githubMetrics(async () => Response.json(replies.shift()));
  assert.equal(data.downloads,10);
  assert.equal(data.stars,5);
  assert.equal(data.forks,2);
  assert.deepEqual(data.timeline.map(row => row.tag),["v2","v1"]);
});

test("GitHub errors never become zero downloads", async () => {
  await assert.rejects(githubMetrics(async () => new Response("",{status:403})));
  await assert.rejects(githubMetrics(async () => Response.json({})));
});
