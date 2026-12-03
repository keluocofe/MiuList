/* =========================================================
   MiuList 网页端 · 与手机之间的协议层（协议 v3）
   - 同源打开（页面就是手机 serve 的），所以不需要 discovery
   - 配对：DH → 手机确认 → 双方各自算出同一把会话密钥
   - 数据：/api/snapshot（加密） → toViewModel() → MiuUI.render()
   ========================================================= */

import {
  fromBase64Url,
  toBase64Url,
  randomBytes,
  utf8Bytes,
  deriveKeys,
  seal,
  open,
  signRequest,
  dhGenerateKeypair,
  dhSharedSecret,
  dhValidatePublicKey,
  pairCodeOf,
} from "./crypto.js";

const SESSION_KEY = "miulist.web.session.v1";
const PAIR_PROTOCOL_MIN = 5;

let session = null; // { secret, deviceId, deviceName, passcode }
let keys = null;
let pairing = null; // { priv, pub, requestId, timer }
let eventSource = null;
let refreshTimer = null;
let lastRevision = 0;
let lastSnapshot = null;
let clockTimer = null;

/* ---------- 小工具 ---------- */
const $ = (s) => document.querySelector(s);

function toast(text) {
  if (window.MiuUI && window.MiuUI.toast) window.MiuUI.toast(text);
}

function mm(v) {
  if (typeof v !== "number" || v < 0) return "--:--";
  const h = Math.floor(v / 60);
  const m = v % 60;
  return String(h).padStart(2, "0") + ":" + String(m).padStart(2, "0");
}

function todayISO() {
  const d = new Date();
  return (
    d.getFullYear() +
    "-" +
    String(d.getMonth() + 1).padStart(2, "0") +
    "-" +
    String(d.getDate()).padStart(2, "0")
  );
}

function nowMinuteOfDay() {
  const d = new Date();
  return d.getHours() * 60 + d.getMinutes();
}

/* ---------- 会话 ---------- */
function loadSession() {
  try {
    const raw = localStorage.getItem(SESSION_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (!parsed || !parsed.secret || !parsed.deviceId) return null;
    return parsed;
  } catch {
    return null;
  }
}

function saveSession(next) {
  session = next;
  try {
    localStorage.setItem(SESSION_KEY, JSON.stringify(next));
  } catch {
    /* 隐私模式下写不了，本次会话仍然可用 */
  }
}

function clearSession() {
  session = null;
  keys = null;
  localStorage.removeItem(SESSION_KEY);
}

function initKeys() {
  if (!session) return false;
  try {
    keys = deriveKeys(fromBase64Url(session.secret), session.passcode || "");
    return true;
  } catch {
    keys = null;
    return false;
  }
}

/* ---------- 请求 ---------- */
const enc = new TextEncoder();
const dec = new TextDecoder();

function sign(method, path, body) {
  const ts = Date.now();
  const nonce = toBase64Url(randomBytes(12));
  const sig = signRequest(keys, { method, path, ts, nonce, body: body || new Uint8Array(0) });
  return { ts, nonce, sig };
}

/**
 * 调一次接口。
 * @param {string} path 含 query 的路径（签名用不含 query 的部分）
 * @param {{method?:string, body?:any, auth?:boolean, plain?:boolean}} options
 */
async function api(path, options = {}) {
  const { method = "GET", body, auth = true, plain = false } = options;
  const headers = {};
  let payload;
  let raw = null;

  if (body !== undefined) {
    raw = utf8Bytes(JSON.stringify(body));
    if (plain) {
      headers["Content-Type"] = "application/json";
      payload = raw;
    } else {
      if (!keys) throw new Error("还没有配对");
      headers["X-ML-Enc"] = "1";
      headers["Content-Type"] = "application/octet-stream";
      payload = seal(keys, raw);
    }
  }

  const signed = auth && !plain;
  if (signed) {
    if (!keys) throw new Error("还没有配对");
    const { ts, nonce, sig } = sign(method, path.split("?")[0], raw);
    headers["X-ML-Device"] = session.deviceId;
    headers["X-ML-Ts"] = String(ts);
    headers["X-ML-Nonce"] = nonce;
    headers["X-ML-Sig"] = sig;
  }

  const res = await fetch(path, { method, headers, body: payload, cache: "no-store" });
  const text = await res.text();
  const encrypted = Boolean(res.headers.get("X-ML-Enc"));
  let data = text;

  if (encrypted) {
    try {
      data = dec.decode(open(keys, fromBase64Url(text)));
    } catch {
      throw new Error("解密失败：手机上的同步密码与这里填的不一致");
    }
  }
  if (!res.ok) {
    let detail = "";
    try {
      detail = JSON.parse(data)?.error || "";
    } catch {
      /* ignore */
    }
    const error = new Error(detail || `请求失败（${res.status}）`);
    error.status = res.status;
    throw error;
  }
  if (signed && !encrypted) throw new Error("返回的数据没有加密，已中止");
  try {
    return JSON.parse(data);
  } catch {
    return data;
  }
}

/* ---------- 配对 ---------- */
function setPairUI(state, code, message) {
  const btn = $("#pair-btn");
  const hint = $("#pair-hint");
  const codeEl = $("#pair-code");
  const errEl = $("#pair-error");

  if (errEl) errEl.textContent = message && state === "error" ? message : "";
  if (codeEl) {
    codeEl.textContent = code || "";
    codeEl.style.display = code ? "block" : "none";
  }
  if (btn) {
    btn.disabled = state === "busy" || state === "waiting";
    if (state === "busy") btn.innerHTML = '<span class="spinner"></span>正在连接';
    else if (state === "waiting") btn.textContent = "等待手机上确认";
    else btn.textContent = "与这台手机配对";
  }
  if (hint) {
    if (state === "waiting") {
      hint.textContent = code
        ? "手机上应该弹出了同一组 6 位配对码，核对后点「允许」。"
        : "正在等手机显示配对码…";
    } else if (state === "busy") {
      hint.textContent = "正在和手机协商密钥。";
    } else if (state === "error") {
      hint.textContent = message || "";
    } else {
      hint.textContent = "配对只在这台电脑与手机之间发生，密钥不会经过网络。";
    }
  }
}

export async function pair() {
  if (pairing) return;
  setPairUI("busy");

  const passInput = $("#pair-pass");
  const passcode = passInput ? passInput.value.trim() : "";

  try {
    const health = await fetch("/api/health", { cache: "no-store" }).then((r) => r.json());
    if (!health || !health.ok) throw new Error("这个地址上没有 MiuList 服务");
    if (Number(health.pairing || 0) < PAIR_PROTOCOL_MIN) {
      throw new Error("手机版本太旧，请更新 MiuList App");
    }

    const keypair = dhGenerateKeypair();
    const requestId = toBase64Url(randomBytes(16));
    pairing = {
      priv: keypair.priv,
      pub: keypair.pub,
      requestId,
      health,
      passcode,
      timer: null,
    };

    await api("/api/pair/request", {
      method: "POST",
      body: {
        requestId,
        deviceName: "浏览器（" + (navigator.platform || "Web") + "）",
        publicKey: toBase64Url(keypair.pub),
      },
      auth: false,
      plain: true,
    });

    setPairUI("waiting");
    pollPair();
  } catch (error) {
    pairing = null;
    setPairUI("error", "", error.message || "配对失败");
  }
}

function pollPair() {
  if (!pairing) return;
  let tries = 0;

  const tick = async () => {
    if (!pairing) return;
    tries += 1;
    if (tries > 80) {
      stopPolling();
      setPairUI("error", "", "配对码过期了，或手机一直没响应。");
      pairing = null;
      return;
    }
    try {
      const res = await api(
        "/api/pair/status?requestId=" + encodeURIComponent(pairing.requestId),
        { auth: false }
      );

      // 手机的公钥一到就能算出码（H(自己‖对方)）
      let code = null;
      if (res.publicKey) {
        try {
          const peer = fromBase64Url(res.publicKey);
          dhValidatePublicKey(peer);
          code = pairCodeOf(pairing.pub, peer);
        } catch {
          code = null;
        }
      }
      if (code) setPairUI("waiting", code);

      if (res.state === "approved" && res.deviceId) {
        stopPolling();
        if (!pairing) return;
        if (!code || (res.pairCode && res.pairCode !== code)) {
          setPairUI("error", "", "配对码对不上，已中止。请确认手机上显示的是同一组码。");
          pairing = null;
          return;
        }
        const peer = fromBase64Url(res.publicKey);
        const secret = toBase64Url(dhSharedSecret(pairing.priv, peer));
        saveSession({
          secret,
          deviceId: res.deviceId,
          deviceName: res.deviceName || "手机",
          passcode: pairing.passcode || "",
        });
        pairing = null;
        if (!initKeys()) throw new Error("密钥初始化失败");
        setPairUI("done");
        await enterApp();
        return;
      }

      if (res.state === "denied" || res.state === "expired") {
        stopPolling();
        pairing = null;
        setPairUI("error", "", res.state === "denied" ? "手机那边拒绝了这次配对。" : "配对码过期了，再试一次。");
        return;
      }

      pairing.timer = setTimeout(tick, 1500);
    } catch (error) {
      if (error.status === 409) {
        stopPolling();
        pairing = null;
        setPairUI("error", "", error.message || "这条配对请求已处理过，请重试");
        return;
      }
      pairing.timer = setTimeout(tick, 1500);
    }
  };

  tick();
}

function stopPolling() {
  if (pairing && pairing.timer) clearTimeout(pairing.timer);
  if (pairing) pairing.timer = null;
}

/* ---------- 快照 ---------- */
export async function fetchSnapshot() {
  const snap = await api("/api/snapshot");
  lastRevision = snap.revision || 0;
  lastSnapshot = snap;
  return snap;
}

/* ---------- 视图模型 ---------- */
function shortName(name) {
  return String(name || "")
    .replace(/（[^）]*）/g, "")
    .replace(/\([^)]*\)/g, "")
    .trim();
}

function formatRemaining(ms) {
  const min = Math.max(0, Math.round(ms / 60000));
  if (min >= 1440) {
    const d = Math.floor(min / 1440);
    const h = Math.round((min % 1440) / 60);
    return h ? d + " 天 " + h + " 小时" : d + " 天";
  }
  if (min >= 60) {
    const h = Math.floor(min / 60);
    const m = min % 60;
    return m ? h + " 小时 " + m + " 分" : h + " 小时";
  }
  return min + " 分";
}

/**
 * 截止文案：与 App 的 `getRelativeDueDescription` **逐条对齐**。
 *
 * 两边的判据必须同源，否则同一张卡在手边和在浏览器里读出来是两个说法
 * （App 说「已超时」，网页说「11月29日 23:59」，用户会以为网页端没刷新）。
 *
 * | 情形 | 文案 |
 * |---|---|
 * | 没设截止 | 不设截止 |
 * | 已经过去 | 已超时 |
 * | 同一天 | 今天 HH:MM |
 * | 次日 | 明天 HH:MM |
 * | 7 天内 | N天后 |
 * | 更远 | M月D日 |
 */
function dueTextOf(task) {
  const ts = Number(task.dueDateTimestamp || 0);
  // 哨兵：App 用 Long.MIN_VALUE 表示「不设截止」，JSON 里是一个巨大负数。
  if (!ts || ts <= 0) return "不设截止";

  const now = new Date();
  const due = new Date(ts);
  const diff = ts - now.getTime();

  const sameDay =
    now.getFullYear() === due.getFullYear() &&
    now.getMonth() === due.getMonth() &&
    now.getDate() === due.getDate();

  const tomorrow = new Date(now.getTime());
  tomorrow.setDate(tomorrow.getDate() + 1);
  const isTomorrow =
    tomorrow.getFullYear() === due.getFullYear() &&
    tomorrow.getMonth() === due.getMonth() &&
    tomorrow.getDate() === due.getDate();

  const hh = String(due.getHours()).padStart(2, "0");
  const mm2 = String(due.getMinutes()).padStart(2, "0");

  if (diff < 0) return "已超时";
  if (sameDay) return "今天 " + hh + ":" + mm2;
  if (isTomorrow) return "明天 " + hh + ":" + mm2;
  if (diff < 7 * 86400000) return Math.floor(diff / 86400000) + 1 + "天后";
  return due.getMonth() + 1 + "月" + due.getDate() + "日";
}

/**
 * 标题里裁掉开头的课程名。认得 App 的两种形状：
 * `【课程名】第3周预习`（现行）与 `课程名 第3周预习`（老数据）。
 * 裁不掉（用户自己写的标题、未关联课程）就原样返回。
 */
function displayTitleOf(title, courseName) {
  const name = String(courseName || "").trim();
  if (!name) return title;

  const bracketed = "【" + name + "】";
  if (title.startsWith(bracketed)) {
    const rest = title.slice(bracketed.length).trim();
    if (rest) return rest;
  }

  const prefixed = name + " ";
  if (title.startsWith(prefixed)) {
    const rest = title.slice(prefixed.length).trim();
    if (rest) return rest;
  }
  return title;
}

function periodTable(timetable) {
  const map = {};
  (timetable?.periods || []).forEach((p) => {
    map[p.period] = p;
  });
  return map;
}

/** 学期名：快照里带的是原始校历，学期在 termConfigs 里。 */
function termNameOf(cal) {
  if (!cal) return "本学期";
  const cfg = (cal.termConfigs || cal.TermConfigs || [])[0];
  if (!cfg) return "本学期";
  const year = cfg.Year || cfg.year;
  const term = cfg.Term != null ? cfg.Term : cfg.term;
  if (!year) return "本学期";
  const half = Number(term) === 0 ? "秋冬" : Number(term) === 4 ? "春夏" : "";
  return year + "学年" + (half ? " " + half + " " : " ") + "学期";
}

export function toViewModel(snap) {
  const today = snap.today || todayISO();
  const weekday = snap.weekday || (((new Date().getDay() + 6) % 7) + 1);
  const tt = snap.timetable || null;
  const table = periodTable(tt);
  const nowMinute = nowMinuteOfDay();

  const courseMap = {};
  (snap.courses || []).forEach((c) => {
    courseMap[c.key] = {
      name: c.name,
      short: shortName(c.name),
      color: c.colorHex || "#93C5FD",
      teacher: c.teacher || "",
      room: c.classroom || "",
    };
  });

  // 今日课程：state **本地按当前时刻重算**（页面开久了也不会停在旧状态），
  // 服务端给的 state 只在拿不到作息表时兜底。
  const todayCourses = (snap.todayCourses || []).map((c) => {
    const start = table[c.startPeriod];
    const end = table[c.endPeriod];
    const startMinute = start ? start.startMinute : null;
    const endMinute = end ? end.endMinute : null;

    let state = c.state || "future";
    if (startMinute != null && endMinute != null) {
      if (nowMinute >= startMinute && nowMinute < endMinute) state = "now";
      else if (nowMinute >= endMinute) state = "past";
      else state = "future";
    }

    let percent = null;
    if (state === "now" && startMinute != null && endMinute != null) {
      const span = Math.max(1, endMinute - startMinute);
      percent = Math.max(0, Math.min(100, Math.round(((nowMinute - startMinute) / span) * 100)));
    }

    let countdown = "";
    if (state === "future" && startMinute != null) {
      countdown = "还有 " + formatRemaining((startMinute - nowMinute) * 60000);
    }

    return {
      name: c.name,
      room: c.classroom || "",
      teacher: c.teacher || "",
      color: c.colorHex || "#93C5FD",
      start: c.startPeriod,
      end: c.endPeriod,
      timeText: c.timeText || "",
      state,
      percent,
      countdown,
      // 右栏那个数字跟着「下课/开课」走：正在上的报下课时间，没开始的报开课时间。
      // 一律报下课时间会出现「下一节 · 开课 15:05」——而 15:05 是那节课的**下课**点钟，
      // 用户按它去教室会迟到一整个课时。
      clockTime: (state === "now" ? endMinute : startMinute) != null
        ? mm(state === "now" ? endMinute : startMinute)
        : "",
    };
  });

  // 组头文案：与 App 的 todayStatusLabel 同口径
  let todayStatus = "今天没有课";
  if (todayCourses.length) {
    const now = todayCourses.find((c) => c.state === "now");
    const next = todayCourses.find((c) => c.state === "future");
    if (now) {
      const end = table[now.end];
      todayStatus = end ? "还有 " + formatRemaining((end.endMinute - nowMinute) * 60000) + " 下课" : "正在上课";
    } else if (next) {
      const start = table[next.start];
      todayStatus = start
        ? "下节课还有 " + formatRemaining((start.startMinute - nowMinute) * 60000) + " 开始"
        : "下一节";
    } else {
      todayStatus = "课都上完啦，休息一下吧~";
    }
  }

  // 待办
  const tasks = (snap.tasks || []).map((t) => {
    const due = t.dueDateTimestamp || 0;
    const overdue = !t.isCompleted && due > 0 && due < Date.now();
    const courseName = t.courseName || "";
    return {
      uid: t.syncUid,
      // 课程名已经写在 meta 行里了，标题上再带一遍是同一句话说两遍。
      // 与 App 的 taskDisplayTitle 同一套裁法（见 web/app-ui.js 的 displayTitle）。
      title: displayTitleOf(t.title || "(无标题)", courseName),
      note: t.description || "",
      dueText: dueTextOf(t),
      overdue,
      courseName,
      color: t.courseColorHex || "#93C5FD",
      typeLabel: t.taskTypeLabel || "未分类",
      star: t.priority === "STAR",
      done: Boolean(t.isCompleted),
      wire: t,
    };
  });
  tasks.sort((a, b) => {
    if (a.done !== b.done) return a.done ? 1 : -1;
    if (a.star !== b.star) return a.star ? -1 : 1;
    const da = a.wire.dueDateTimestamp || 0;
    const db = b.wire.dueDateTimestamp || 0;
    if (da && db) return da - db;
    if (da) return -1;
    if (db) return 1;
    return 0;
  });

  // 本周课时
  let weekMinutes = 0;
  if (tt && tt.weeks) {
    const week = tt.weeks.find((w) => w.week === (tt.currentWeek || 1)) || tt.weeks[0];
    if (week) {
      week.days.forEach((day) => {
        (day.slotIndexes || []).forEach((i) => {
          const slot = tt.slotList[i];
          if (!slot) return;
          const a = table[slot.startPeriod];
          const b = table[slot.endPeriod];
          if (a && b) weekMinutes += b.endMinute - a.startMinute;
        });
      });
    }
  }

  // 顶栏学期名：手机填过就用手机的那一串（与 App 顶栏同源），没填才从校历拼。
  const termName = (snap.semesterName || "").trim() || termNameOf(snap.calendar);

  return {
    today,
    weekday,
    termName,
    week: tt?.currentWeek || 1,
    // 手机那边「今天是第几周」：翻周之后网页端要能判断自己还在不在本周
    currentWeek: tt?.currentWeek || 1,
    totalWeeks: tt?.totalWeeks || 20,
    courseCount: (snap.courses || []).length,
    weekHours: Math.round((weekMinutes / 60) * 10) / 10,
    todayStatus,
    todayCourses,
    tasks,
    timetable: tt,
    courseMap,
    nowMinute,
  };
}

/* ---------- 写回 ---------- */
async function patchTask(wire) {
  const res = await api("/api/snapshot/apply", {
    method: "POST",
    body: {
      mode: "merge",
      snapshot: {
        protocol: 3,
        tasks: [wire],
        // 三块护栏：不带课程 / 考试 / 分类，手机那边原样保留
        hasCourses: false,
        hasExams: false,
        hasTaskTypes: false,
      },
    },
  });
  if (res && res.error) throw new Error(res.error);
  return res;
}

export async function setTaskDone(task, done, onDone) {
  const wire = {
    ...task.wire,
    isCompleted: done,
    completedAt: done ? Date.now() : null,
    updatedAt: Date.now(),
  };
  try {
    await patchTask(wire);
    task.done = done;
    if (done) task.overdue = false; // 完成之后不再标红
    task.wire = wire;
    if (window.MiuUI) window.MiuUI.rerender();
    toast(done ? "已完成 · " + task.title : "已恢复为待完成");
    if (onDone) onDone();
  } catch (error) {
    toast("改不动：" + (error.message || "请重新配对"));
  }
}

export async function setTaskStar(task, star) {
  const wire = {
    ...task.wire,
    priority: star ? "STAR" : "",
    updatedAt: Date.now(),
  };
  try {
    await patchTask(wire);
    task.star = star;
    task.wire = wire;
    if (window.MiuUI) window.MiuUI.rerender();
  } catch (error) {
    toast("改不动：" + (error.message || "请重新配对"));
  }
}

/* ---------- 变更推送 ---------- */
function connectEvents() {
  if (!session || !keys) return;
  stopEvents();
  try {
    const path = "/api/events";
    const { ts, nonce, sig } = sign("GET", path, new Uint8Array(0));
    const url =
      path +
      "?device=" + encodeURIComponent(session.deviceId) +
      "&ts=" + ts +
      "&nonce=" + encodeURIComponent(nonce) +
      "&sig=" + encodeURIComponent(sig);
    eventSource = new EventSource(url);
    eventSource.addEventListener("change", () => {
      clearTimeout(refreshTimer);
      refreshTimer = setTimeout(refresh, 400);
    });
    eventSource.onerror = () => {
      stopEvents();
      setTimeout(connectEvents, 6000);
    };
  } catch {
    /* 推送不可用不影响主动刷新 */
  }
}

function stopEvents() {
  if (eventSource) {
    eventSource.close();
    eventSource = null;
  }
}

/* ---------- 主流程 ---------- */

/** 每 30 秒按当前时刻重算一次「还有多久下课」—— 与 App 的心跳同一个节奏。 */
function startClock() {
  if (clockTimer) return;
  clockTimer = setInterval(() => {
    if (lastSnapshot && window.MiuUI) {
      window.MiuUI.render(toViewModel(lastSnapshot));
    }
  }, 30000);
}

export async function refresh() {
  try {
    const snap = await fetchSnapshot();
    const model = toViewModel(snap);
    window.MiuUI.render(model);
    startClock();
    window.MiuUI.setConnection({
      online: true,
      deviceName: snap.deviceName || session.deviceName,
      appVersion: snap.appVersion || "—",
      revision: snap.revision,
      syncedAt: new Date().toLocaleTimeString("zh-CN", { hour12: false }),
    });
    window.MiuUI.showConnect(false);
    return true;
  } catch (error) {
    const message = error.message || "";
    // 401 = 手机删了这台设备；解密失败 = 同步密码对不上。两种都只能重配。
    if (error.status === 401 || /解密失败|同步密码/.test(message)) {
      clearSession();
      setPairUI("error", "", error.status === 401 ? "配对已失效，需要重新配对。" : message);
      window.MiuUI.setConnection({ online: false });
      window.MiuUI.showConnect(true);
      return false;
    }
    toast(message || "拉取失败");
    return false;
  }
}

async function enterApp() {
  window.MiuUI.showConnect(false);
  const ok = await refresh();
  if (ok) connectEvents();
}

export async function boot() {
  const stored = loadSession();
  if (stored) {
    session = stored;
    if (initKeys()) {
      const ok = await refresh();
      if (ok) {
        connectEvents();
        return;
      }
    } else {
      clearSession();
    }
  }
  setPairUI("idle");
  window.MiuUI.setConnection({ online: false });
  window.MiuUI.showConnect(true);
}

/* ---------- 接线 ---------- */
document.addEventListener("DOMContentLoaded", () => {
  const btn = $("#pair-btn");
  if (btn) btn.addEventListener("click", pair);

  const rep = $("#reconnect-btn");
  if (rep) {
    rep.addEventListener("click", () => {
      clearSession();
      location.reload();
    });
  }

  const sync = $("#refresh-btn");
  if (sync) sync.addEventListener("click", refresh);

  boot();
});

window.MiuSync = { setTaskDone, setTaskStar, refresh, pair };
