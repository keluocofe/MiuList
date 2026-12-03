/* =========================================================
   MiuList 网页端 · 与 App 同源的移动界面
   - 数据由 app-sync.js 通过 MiuUI.render(model) 注入
   - 离线预览时由构建脚本注入 MIUMOCK
   ========================================================= */

(function () {
  "use strict";

  var $ = function (s, r) {
    return (r || document).querySelector(s);
  };
  var $$ = function (s, r) {
    return Array.prototype.slice.call((r || document).querySelectorAll(s));
  };

  /* 当前渲染用的数据。结构见 app-sync.js 的 toViewModel()。 */
  var DATA = {
    today: "",
    weekday: 0,
    termName: "本学期",
    week: 1,
    currentWeek: 1,
    totalWeeks: 16,
    courseCount: 0,
    weekHours: 0,
    todayStatus: "",
    todayCourses: [],
    tasks: [],
    timetable: null,
    courseMap: {},
    nowMinute: 0
  };

  var ICON = {
    check:
      '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><use href="#i-check"/></svg>',
    star:
      '<svg width="21" height="21" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"><use href="#i-star"/></svg>',
    starFill:
      '<svg width="21" height="21" viewBox="0 0 24 24" fill="currentColor" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round"><use href="#i-star"/></svg>'
  };

  function esc(s) {
    return String(s == null ? "" : s).replace(/[&<>"]/g, function (c) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c];
    });
  }

  /* =========================================================
     课程块的两档状态色 —— 与 App 的 Color.kt 逐函数对应

     课表格子只有两档，且**两档同源**：先从课程主题色压出一档「深」
     （这门课还有没做完的待办），再由它推白成「浅」（没有未完成待办）。
     所以同一门课深浅不同、色相严格一致，换档时不会像换了一门课。

     这几个函数是从 Kotlin 侧一比一搬过来的，包括二分次数（20）和
     那几段暖色修正。**不要"顺手简化"成 sRGB 线性插值** —— 压深是在
     HSL 明度上二分出来的，换成色值插值后，橙黄两门课会立刻变成泥色。
     ========================================================= */

  /** 课程块上的白字。与 App 同值，不用纯白是为了和浅档的深字同一色温。 */
  var CELL_ON_PENDING = "#FCFCF8";
  /** 浅档（无未完成待办）的课程名颜色：压在粉彩底上「刚好看得见」。 */
  var CELL_ON_IDLE = "#8E9390";
  /** 调亮旋钮：把深档朝白色推到某个固定亮度，浅档底色因此可预期。 */
  var KHAKI_META_ON_IDLE = "#565A4C";

  var HUE_LO = 15;
  var HUE_HI = 55;

  function hexToRgb(hex) {
    var h = String(hex || "").replace("#", "").trim();
    if (h.length === 3) {
      h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
    }
    if (h.length !== 6 || /[^0-9a-fA-F]/.test(h)) return { r: 0.58, g: 0.77, b: 0.99 };
    return {
      r: parseInt(h.slice(0, 2), 16) / 255,
      g: parseInt(h.slice(2, 4), 16) / 255,
      b: parseInt(h.slice(4, 6), 16) / 255
    };
  }

  function rgbToHex(c) {
    var f = function (v) {
      var n = Math.round(Math.max(0, Math.min(1, v)) * 255);
      return (n < 16 ? "0" : "") + n.toString(16);
    };
    return "#" + f(c.r) + f(c.g) + f(c.b);
  }

  function hueOf(c, maxC, minC) {
    var d = maxC - minC;
    var raw;
    if (maxC === c.r) raw = (c.g - c.b) / d + (c.g < c.b ? 6 : 0);
    else if (maxC === c.g) raw = (c.b - c.r) / d + 2;
    else raw = (c.r - c.g) / d + 4;
    return (((raw / 6) % 1) + 1) % 1;
  }

  function fromHsl(h, s, l) {
    var c = (1 - Math.abs(2 * l - 1)) * s;
    var hp = h * 6;
    var x = c * (1 - Math.abs((hp % 2) - 1));
    var m = l - c / 2;
    var r, g, b;
    if (hp < 1) { r = c; g = x; b = 0; }
    else if (hp < 2) { r = x; g = c; b = 0; }
    else if (hp < 3) { r = 0; g = c; b = x; }
    else if (hp < 4) { r = 0; g = x; b = c; }
    else if (hp < 5) { r = x; g = 0; b = c; }
    else { r = c; g = 0; b = x; }
    return {
      r: Math.max(0, Math.min(1, r + m)),
      g: Math.max(0, Math.min(1, g + m)),
      b: Math.max(0, Math.min(1, b + m))
    };
  }

  /** 橙黄色相在压深时的色相微调：15°–55° 内下推，两端平滑归零。 */
  function hueCorrectForDeepen(h) {
    var deg = h * 360;
    if (deg < HUE_LO || deg > HUE_HI) return h;
    var shift;
    if (deg <= 30) {
      shift = ((deg - HUE_LO) / (30 - HUE_LO)) * 11;
    } else if (deg <= 50) {
      shift = 11 - ((deg - 30) / 20) * 4.5;
    } else {
      shift = 6.5 * (1 - (deg - 50) / (HUE_HI - 50));
    }
    return Math.max(0, Math.min(1, (deg - shift) / 360));
  }

  function deepenCourse(c, lightnessScale, satBoost) {
    var maxC = Math.max(c.r, c.g, c.b);
    var minC = Math.min(c.r, c.g, c.b);
    if (maxC === minC) return c; // 纯灰没有色相可加深

    var l = (maxC + minC) / 2;
    var d = (maxC - minC) / 2;
    var denom = l > 0.5 ? 2 - maxC - minC : maxC + minC;
    var s = denom <= 0 ? 0 : d / denom;
    var h = hueOf(c, maxC, minC);
    var hDeg = h * 360;

    var boost = hDeg >= HUE_LO && hDeg <= HUE_HI ? 1.6 : satBoost;
    var tL = Math.max(0, Math.min(1, l * lightnessScale));
    var tS = Math.max(0, Math.min(1, s * boost));
    return fromHsl(hueCorrectForDeepen(h), tS, tL);
  }

  function channelLin(v) {
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  }

  function relativeLuminance(c) {
    return 0.2126 * channelLin(c.r) + 0.7152 * channelLin(c.g) + 0.0722 * channelLin(c.b);
  }

  function contrastRatio(a, b) {
    var la = relativeLuminance(a);
    var lb = relativeLuminance(b);
    return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
  }

  function warmHueTargetAdjust(c, target) {
    var maxC = Math.max(c.r, c.g, c.b);
    var minC = Math.min(c.r, c.g, c.b);
    if (maxC === minC) return target;
    var hDeg = hueOf(c, maxC, minC) * 360;
    if (hDeg < HUE_LO || hDeg > HUE_HI) return target;
    var drop;
    if (hDeg <= 30) {
      drop = ((hDeg - HUE_LO) / (30 - HUE_LO)) * 1.45;
    } else if (hDeg <= 50) {
      drop = 1.45 + ((hDeg - 30) / 20) * 0.75;
    } else {
      drop = 2.2 * (1 - (hDeg - 50) / (HUE_HI - 50));
    }
    return target - drop;
  }

  /** 压到「白字站得住」的深度：在明度比例上二分，取仍达标的最亮档。 */
  function deepEnoughForWhite(color, target, satBoost) {
    var base = typeof color === "string" ? hexToRgb(color) : color;
    var tgt = target == null ? 3.8 : target;
    var boost = satBoost == null ? 1.45 : satBoost;
    var effective = warmHueTargetAdjust(base, tgt);
    var white = hexToRgb(CELL_ON_PENDING);
    if (contrastRatio(base, white) >= effective) return base;

    var lo = 0.04;
    var hi = 1.0;
    for (var i = 0; i < 20; i++) {
      var mid = (lo + hi) / 2;
      if (contrastRatio(deepenCourse(base, mid, boost), white) >= effective) lo = mid;
      else hi = mid;
    }
    return deepenCourse(base, lo, boost);
  }

  /** 按 alpha「保留原色」的比例与白混合。alpha=1 是原色，0 是纯白。 */
  function overWhite(c, alpha) {
    var a = Math.max(0, Math.min(1, alpha));
    return {
      r: c.r * a + (1 - a),
      g: c.g * a + (1 - a),
      b: c.b * a + (1 - a)
    };
  }

  /** 把底色推白到「前景色还能读」为止，收敛出保住最多原色的那一档。 */
  function pushAwayFrom(bg, fgHex, target) {
    var fg = hexToRgb(fgHex);
    var tgt = target == null ? 4.5 : target;
    if (contrastRatio(bg, fg) >= tgt) return bg;
    var lo = 1;
    var hi = 0;
    for (var i = 0; i < 20; i++) {
      var mid = (lo + hi) / 2;
      if (contrastRatio(overWhite(bg, mid), fg) >= tgt) hi = mid;
      else lo = mid;
    }
    return overWhite(bg, hi);
  }

  /**
   * 一格课的两档外观。pending = 这门课还有几条没做完的待办。
   * 没挂过待办、和挂了但全做完，走的是同一个浅档（App 也是如此）。
   */
  function cellPalette(colorHex, pending) {
    var deep = deepEnoughForWhite(colorHex);
    if (pending > 0) {
      return { bg: rgbToHex(deep), ink: CELL_ON_PENDING, deep: true };
    }
    var light = pushAwayFrom(deep, KHAKI_META_ON_IDLE);
    return { bg: rgbToHex(light), ink: CELL_ON_IDLE, deep: false };
  }

  /* ---------- 日期 / 时间 ---------- */
  var WEEK_CN = ["一", "二", "三", "四", "五", "六", "日"];

  function parseDate(iso) {
    var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso || "");
    if (!m) return new Date();
    return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
  }

  function fmtDateCn(d) {
    return d.getFullYear() + "年" + (d.getMonth() + 1) + "月" + d.getDate() + "日 星期" + WEEK_CN[(d.getDay() + 6) % 7];
  }

  function fmtRange(days) {
    if (!days || !days.length) return "";
    var a = parseDate(days[0].date);
    var b = parseDate(days[days.length - 1].date);
    // 与 App 同一种写法：11/30 - 12/6（斜杠、不补零）
    var f = function (x) { return x.getMonth() + 1 + "/" + x.getDate(); };
    return f(a) + " - " + f(b);
  }

  function mmToHHmm(m) {
    if (typeof m !== "number" || m < 0) return "--:--";
    var h = Math.floor(m / 60);
    var mi = m % 60;
    return (h < 10 ? "0" : "") + h + ":" + (mi < 10 ? "0" : "") + mi;
  }

  /* ---------- 主卡 ---------- */
  function renderHero() {
    var d = parseDate(DATA.today);
    var chip = $("#week-chip");
    if (chip) chip.textContent = "第 " + (DATA.week || 1) + " 周";
    var settingWeek = $("#setting-week");
    if (settingWeek) settingWeek.textContent = "第 " + (DATA.week || 1) + " 周";
    var drawerTerm = $("#drawer-term-name");
    if (drawerTerm) drawerTerm.textContent = DATA.termName || "本学期";
    var drawerCount = $("#drawer-course-count");
    if (drawerCount) drawerCount.textContent = "本学期课程 · " + (DATA.courseCount || 0);
    var term = $("#term-name");
    if (term) term.textContent = DATA.termName || "本学期";
    var topTerm = $("#topbar-term");
    if (topTerm) topTerm.textContent = DATA.termName || "本学期";
    var date = $("#hero-date");
    if (date) date.textContent = fmtDateCn(d);
    var sub = $("#hero-sub");
    if (sub) {
      sub.textContent = DATA.courseCount
        ? DATA.courseCount + " 门课 · " + DATA.weekHours + " 小时"
        : "还没有课表";
    }
    var wx = $("#hero-weather");
    if (wx) wx.style.display = "none"; // 快照协议里不含天气
  }

  /* ---------- 待办卡 ---------- */
  function taskCard(t) {
    var el = document.createElement("div");
    el.className = "task-card" + (t.done ? " done" : "");
    el.style.setProperty("--c", t.color || "#93C5FD");

    var meta = '<span class="due' + (t.overdue ? " overdue" : "") + '">' + esc(t.dueText || "无截止") + "</span>";
    if (t.courseName) {
      meta += '<span class="meta-dot"></span><span class="course">' + esc(t.courseName) + "</span>";
    }
    if (t.typeLabel && t.typeLabel !== "未分类") {
      var blue = /实验|报告/.test(t.typeLabel);
      meta += '<span class="meta-dot"></span><span class="type-badge' + (blue ? " blue" : "") + '">' + esc(t.typeLabel) + "</span>";
    }

    el.innerHTML =
      '<span class="check" role="checkbox" aria-checked="' + (t.done ? "true" : "false") + '">' + ICON.check + "</span>" +
      '<div class="task-main">' +
      '<div class="task-title">' + esc(t.title) + "</div>" +
      '<div class="task-meta">' + meta + "</div>" +
      "</div>" +
      '<button class="star' + (t.star ? " on" : "") + '" aria-label="标星">' + (t.star ? ICON.starFill : ICON.star) + "</button>";

    el.addEventListener("click", function (e) {
      if (e.target.closest(".check")) {
        if (window.MiuSync && window.MiuSync.setTaskDone) {
          window.MiuSync.setTaskDone(t, !t.done);
        } else {
          t.done = !t.done;
          renderTasks();
        }
        return;
      }
      if (e.target.closest(".star")) {
        if (window.MiuSync && window.MiuSync.setTaskStar) {
          window.MiuSync.setTaskStar(t, !t.star);
        } else {
          t.star = !t.star;
          renderTasks();
        }
        return;
      }
      openTaskSheet(t);
    });

    return el;
  }

  function renderDashboardTasks() {
    var box = $("#dash-tasks");
    if (!box) return;
    box.innerHTML = "";
    var pending = DATA.tasks.filter(function (t) { return !t.done; });
    if (!pending.length) {
      box.innerHTML = '<div class="empty-note">没有待办，休息一下 ~</div>';
    } else {
      pending.forEach(function (t) { box.appendChild(taskCard(t)); });
    }
    var head = $("#dash-task-count");
    if (head) head.textContent = "待办清单 · " + pending.length;
  }

  /* 清单页的筛选状态。与 App 的 MainUiState 对应：分组单选、状态多选、类型单选。 */
  var FILTER = {
    grouping: "BY_URGENCY",
    status: new Set(["PENDING"]),
    typeKey: ""
  };

  /** 收起的分组（App 里也是点组头收起的）。 */
  var COLLAPSED = {};

  /** 「按截止」的桶，顺序即展示顺序 —— 与 App 的 URGENCY_ORDER 一致。 */
  var URGENCY_ORDER = ["已逾期", "今天截止", "明天截止", "本周截止", "较远", "不设截止", "已完成"];

  function urgencyBucket(t) {
    if (t.done) return "已完成";
    var ts = Number((t.wire && t.wire.dueDateTimestamp) || 0);
    if (!ts || ts <= 0) return "不设截止";

    var due = new Date(ts);
    var now = new Date();
    if (ts < now.getTime()) return "已逾期";

    var startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate());
    var dayDiff = Math.round(
      (new Date(due.getFullYear(), due.getMonth(), due.getDate()) - startOfToday) / 86400000
    );
    if (dayDiff === 0) return "今天截止";
    if (dayDiff === 1) return "明天截止";
    if (dayDiff < 7) return "本周截止";
    return "较远";
  }

  function groupKeyOf(t) {
    if (FILTER.grouping === "BY_URGENCY") return urgencyBucket(t);
    if (FILTER.grouping === "BY_COURSE") return t.courseName || "未关联";
    if (FILTER.grouping === "BY_TYPE") return t.typeLabel || "未分类";
    return t.star ? "已标星" : "未标星";
  }

  function renderChecklist() {
    var box = $("#checklist-body");
    if (!box) return;
    box.innerHTML = "";

    if (!DATA.tasks.length) {
      box.innerHTML = '<div class="empty-note">还没有待办，去手机上添加一条</div>';
      return;
    }

    // 1) 筛选：状态（待完成 / 已完成）与类型
    var visible = DATA.tasks.filter(function (t) {
      if (!FILTER.status.has(t.done ? "COMPLETED" : "PENDING")) return false;
      if (FILTER.typeKey && (t.typeLabel || "") !== FILTER.typeKey) return false;
      return true;
    });

    if (!visible.length) {
      box.innerHTML = '<div class="empty-note">这组筛选下没有待办</div>';
      return;
    }

    // 2) 分组
    var groups = [];
    var index = {};
    visible.forEach(function (t) {
      var key = groupKeyOf(t);
      if (!(key in index)) {
        index[key] = groups.length;
        groups.push({ key: key, items: [] });
      }
      groups[index[key]].items.push(t);
    });

    // 「按截止」的桶按 URGENCY_ORDER 排，不按出现顺序 —— 逾期必须永远在最上面
    if (FILTER.grouping === "BY_URGENCY") {
      groups.sort(function (a, b) {
        return URGENCY_ORDER.indexOf(a.key) - URGENCY_ORDER.indexOf(b.key);
      });
    }

    // 3) 画
    groups.forEach(function (g) {
      var head = document.createElement("div");
      head.className = "group-head";

      var open = g.items.filter(function (t) { return !t.done; }).length;
      var closed = g.items.length - open;
      // 组头右侧报的是**这一组里还有几条没做完**；全都做完了就报总数，
      // 免得出现「已完成组 · 0 条待完成」这种读起来像空组的句子。
      var countText = open > 0 ? open : g.items.length;

      var collapsed = Boolean(COLLAPSED[FILTER.grouping + "/" + g.key]);
      head.innerHTML =
        '<span class="gh-title">' + esc(g.key) + "</span>" +
        '<span class="gh-count">' + countText + "</span>" +
        '<svg class="gh-chev' + (collapsed ? " collapsed" : "") + '" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><use href="#i-chevron-down"/></svg>';

      head.addEventListener("click", function () {
        var k = FILTER.grouping + "/" + g.key;
        COLLAPSED[k] = !COLLAPSED[k];
        renderChecklist();
      });

      box.appendChild(head);
      if (collapsed) return;
      g.items.forEach(function (t) { box.appendChild(taskCard(t)); });
      // 组尾留一点气口，不然下一组的组头会贴着上一组的卡片
      var gap = document.createElement("div");
      gap.className = "group-gap";
      box.appendChild(gap);
    });

    void closed;
  }

  function renderTasks() {
    renderDashboardTasks();
    renderChecklist();
  }

  /* ---------- 今日课程 ---------- */
  function courseCard(c, featured) {
    var el = document.createElement("div");
    el.className = "course-card";
    el.style.setProperty("--c", c.color || "#93C5FD");

    var isNow = c.state === "now";
    var chip = isNow
      ? '<span class="state-chip now">现在</span>'
      : featured
        ? '<span class="state-chip">下一节</span>'
        : "";

    var room = c.room
      ? '<div class="room-row">' +
        '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><use href="#i-pin"/></svg>' +
        "<span>" + esc(c.room) + "</span></div>"
      : "";

    var bottom = "";
    if (isNow && c.percent != null) {
      bottom =
        '<div class="progress-row"><div class="progress-track"><div class="progress-fill" style="width:' +
        c.percent + '%"></div></div><span class="progress-text">已上 ' + c.percent + "%</span></div>";
    } else if (c.countdown) {
      bottom = '<div class="countdown">' + esc(c.countdown) + "</div>";
    }

    el.innerHTML =
      '<div class="rail"></div>' +
      '<div class="course-body">' +
      '<div class="course-title-row">' + chip + '<span class="course-name">' + esc(c.name) + "</span></div>" +
      room +
      '<div class="course-meta">第 ' + c.start + "-" + c.end + " 节 (" + esc(c.timeText) + ")" +
      (c.teacher ? " · " + esc(c.teacher) : "") + "</div>" +
      bottom +
      "</div>" +
      '<div class="course-divider"></div>' +
      '<div class="clock"><span class="clock-label">' + (isNow ? "下课" : "开课") + "</span>" +
      '<span class="clock-value">' + esc(c.clockTime || "") + "</span></div>";

    el.addEventListener("click", function () { openCourseSheet(c); });
    return el;
  }

  function firstFuture() {
    for (var i = 0; i < DATA.todayCourses.length; i++) {
      if (DATA.todayCourses[i].state === "future") return i;
    }
    return -1;
  }

  function renderTodayCourses() {
    var box = $("#today-courses");
    if (!box) return;
    box.innerHTML = "";

    var head = $("#today-status");
    if (head) {
      head.textContent = DATA.todayStatus || (DATA.todayCourses.length ? "今日课程" : "今天没有课");
    }

    if (!DATA.todayCourses.length) {
      box.innerHTML = '<div class="empty-card">今天没有要上的课</div>';
      return;
    }

    var hasNow = DATA.todayCourses.some(function (x) { return x.state === "now"; });
    var next = firstFuture();
    DATA.todayCourses.forEach(function (c, i) {
      var featured = c.state === "now" || (!hasNow && i === next);
      box.appendChild(courseCard(c, featured));
    });
  }

  /* ---------- 课表 ---------- */
  function scheduleDays() {
    var tt = DATA.timetable;
    if (!tt || !tt.weeks || !tt.weeks.length) return null;
    var week = tt.weeks.filter(function (w) { return w.week === DATA.week; })[0] || tt.weeks[0];
    return week ? week.days : null;
  }

  function periodCount() {
    var tt = DATA.timetable;
    return tt && tt.periodsPerDay ? tt.periodsPerDay : 13;
  }

  function periodStart(p) {
    var tt = DATA.timetable;
    if (!tt || !tt.periods) return null;
    var hit = tt.periods.filter(function (x) { return x.period === p; })[0];
    return hit ? hit.startMinute : null;
  }

  function periodEnd(p) {
    var tt = DATA.timetable;
    if (!tt || !tt.periods) return null;
    var hit = tt.periods.filter(function (x) { return x.period === p; })[0];
    return hit ? hit.endMinute : null;
  }

  function renderGrid() {
    var body = $("#grid-body");
    if (!body) return;
    body.innerHTML = "";

    var rows = periodCount();
    var rowH = 46;

    var pcol = document.createElement("div");
    pcol.className = "col";
    for (var p = 1; p <= rows; p++) {
      var lab = document.createElement("div");
      lab.className = "period-label";
      lab.textContent = p;
      pcol.appendChild(lab);
    }
    body.appendChild(pcol);

    var days = scheduleDays();
    var tt = DATA.timetable;

    // 每门课挂了几条**未完成**待办：课表格子靠它选深浅档、写徽标。
    // 与 App 同口径 —— 只有未完成的才把格子压进深档。
    var pendingByCourse = {};
    (DATA.tasks || []).forEach(function (t) {
      var key = t.courseName || "";
      if (!key) return;
      if (!pendingByCourse[key]) pendingByCourse[key] = { pending: 0, total: 0 };
      pendingByCourse[key].total += 1;
      if (!t.done) pendingByCourse[key].pending += 1;
    });

    for (var d = 1; d <= 7; d++) {
      var col = document.createElement("div");
      col.className = "col";
      var line = document.createElement("div");
      line.className = "grid-col-line";
      col.appendChild(line);
      for (var i = 0; i < rows; i++) {
        var cell = document.createElement("div");
        cell.className = "grid-cell-bg";
        col.appendChild(cell);
      }

      var day = days && days[d - 1];
      if (day && tt && day.slotIndexes && day.slotIndexes.length) {
        day.slotIndexes.forEach(function (idx) {
          var slot = tt.slotList[idx];
          if (!slot) return;
          var course = DATA.courseMap[slot.courseKey] || {};
          var linked = pendingByCourse[course.name || ""] || { pending: 0, total: 0 };
          var palette = cellPalette(course.color || "#93C5FD", linked.pending);

          var b = document.createElement("div");
          b.className = "course-block" + (palette.deep ? " deep" : "");
          b.style.background = palette.bg;
          b.style.color = palette.ink;
          b.style.top = (slot.startPeriod - 1) * rowH + 2 + "px";
          b.style.height = (slot.endPeriod - slot.startPeriod + 1) * rowH - 4 + "px";

          // 徽标：有未完成待办报数目，全都做完了只给一枚 ✓ —— 不写"已结清"。
          var badge = "";
          if (linked.total > 0) {
            badge = linked.pending > 0
              ? '<span class="cb-badge">' + linked.pending + " 待办</span>"
              : '<span class="cb-badge done">' + ICON.check + "</span>";
          }

          b.innerHTML =
            '<div class="cb-name">' + esc(course.short || course.name || "课程") + "</div>" +
            '<div class="cb-room">' + esc((slot.classroom || course.room || "").replace(/^紫金港\s*/, "")) + "</div>" +
            badge;
          b.addEventListener("click", function () {
            openCourseSheet({
              name: course.name,
              room: slot.classroom || course.room || "",
              teacher: course.teacher || "",
              start: slot.startPeriod,
              end: slot.endPeriod,
              timeText: mmToHHmm(periodStart(slot.startPeriod)) + "-" + mmToHHmm(periodEnd(slot.endPeriod)),
              color: course.color
            });
          });
          col.appendChild(b);
        });
      }

      body.appendChild(col);
    }

    // 周导航一行说完：「第 12 周 · 11/30 - 12/6」。下面那行只在当前周写「本周」，
    // 翻到别的周就空着 —— 写「第 11 周」是把上面那行又说一遍。
    var week =
      (DATA.timetable && DATA.timetable.weeks
        ? DATA.timetable.weeks.filter(function (w) { return w.week === DATA.week; })[0]
        : null) || null;
    var range = fmtRange(week ? week.days : days);

    var head = $("#week-label");
    if (head) head.textContent = "第 " + (DATA.week || 1) + " 周" + (range ? " · " + range : "");

    var sub = $("#week-sub");
    if (sub) sub.textContent = (DATA.week || 1) === (DATA.currentWeek || 1) ? "本周" : "";

    var todayDow = DATA.weekday || ((new Date().getDay() + 6) % 7 + 1);
    $$(".grid-head .gh-cell").forEach(function (c, i) {
      c.classList.toggle("today", i === todayDow);
    });

    var prev = $("#week-prev");
    var next = $("#week-next");
    if (prev) {
      prev.disabled = DATA.week <= 1;
      prev.style.opacity = prev.disabled ? 0.35 : 1;
    }
    if (next) {
      next.disabled = DATA.week >= (DATA.totalWeeks || 20);
      next.style.opacity = next.disabled ? 0.35 : 1;
    }
  }

  function renderDayList() {
    var box = $("#day-list");
    if (!box) return;
    box.innerHTML = "";

    var days = scheduleDays();
    var tt = DATA.timetable;
    if (!days) {
      box.innerHTML = '<div class="empty-note">还没有课表</div>';
      return;
    }

    days.forEach(function (day) {
      var items = (day.slotIndexes || [])
        .map(function (i) { return tt.slotList[i]; })
        .filter(Boolean);
      if (!items.length) return;
      items.sort(function (a, b) { return a.startPeriod - b.startPeriod; });

      var isToday = day.date === DATA.today;
      var wrap = document.createElement("div");
      wrap.className = "day-group";
      var head = document.createElement("div");
      head.className = "day-title" + (isToday ? " today" : "");
      var dt = parseDate(day.date);
      head.innerHTML =
        '<span class="dt-main">周' + WEEK_CN[day.dayOfWeek - 1] + " · " + (dt.getMonth() + 1) + "月" + dt.getDate() + "日</span>" +
        '<span class="dt-sub">' + items.length + " 节课" + (isToday ? " · 今天" : "") + "</span>";
      wrap.appendChild(head);

      items.forEach(function (slot) {
        var course = DATA.courseMap[slot.courseKey] || {};
        var it = document.createElement("div");
        it.className = "timeline-item";
        it.style.setProperty("--c", course.color || "#93C5FD");
        it.innerHTML =
          '<div class="tl-time">' + mmToHHmm(periodStart(slot.startPeriod)) + "<span>" +
          mmToHHmm(periodEnd(slot.endPeriod)) + "</span></div>" +
          '<div class="tl-card"><div class="tlc-name">' + esc(course.name || "课程") + "</div>" +
          '<div class="tlc-meta">' + esc(slot.classroom || "") + " · 第 " + slot.startPeriod + "-" +
          slot.endPeriod + " 节" + (course.teacher ? " · " + esc(course.teacher) : "") + "</div></div>";
        wrap.appendChild(it);
      });
      box.appendChild(wrap);
    });

    if (!box.children.length) {
      box.innerHTML = '<div class="empty-note">这一周没有课</div>';
    }
  }

  /* ---------- 页签 ---------- */
  var currentTab = "dashboard";
  var lastContentTab = "dashboard";

  function setTab(tab) {
    if (tab !== "settings") lastContentTab = tab;
    currentTab = tab;
    $$(".page").forEach(function (p) {
      p.classList.toggle("active", p.id === "page-" + tab);
    });

    var order = ["dashboard", "schedule", "checklist"];
    var idx = order.indexOf(tab);
    $$("#island button").forEach(function (b) {
      var on = b.dataset.tab === tab;
      b.classList.toggle("on", on);
      var use = b.querySelector("use");
      if (b.dataset.tab === "dashboard") use.setAttribute("href", on ? "#i-dashboard-fill" : "#i-dashboard");
      if (b.dataset.tab === "checklist") use.setAttribute("href", on ? "#i-checklist-fill" : "#i-checklist");
    });

    var thumb = $("#island-thumb");
    if (idx >= 0) {
      thumb.style.display = "block";
      thumb.style.left = 12 + idx * 82 + "px";
    } else {
      thumb.style.display = "none";
    }

    var fab = $("#fab");
    if (fab) fab.classList.toggle("show", tab === "checklist" || tab === "schedule");
    if (tab === "schedule") sizeSegThumb();

    // 设置是「推进来的一屏」，不是浮岛上的第四个页签：进来之后顶栏和浮岛都收掉，
    // 只留左上角的返回。手机上就是这条路（顶栏抽屉 → 网页同步/设置）。
    var chrome = tab === "settings" ? "hidden" : "visible";
    var topbar = $("#topbar");
    if (topbar) topbar.style.visibility = chrome;
    var island = $("#island");
    if (island) island.style.visibility = chrome;
    if (fab && tab === "settings") fab.classList.remove("show");
  }

  $("#settings-back").addEventListener("click", function () { setTab(lastContentTab); });

  function sizeSegThumb() {
    var seg = $("#sched-seg");
    if (!seg) return;
    var on = seg.querySelector("button.on");
    if (!on) return;
    $("#seg-thumb").style.left = on.offsetLeft + "px";
    $("#seg-thumb").style.width = on.offsetWidth + "px";
  }

  $$("#sched-seg button").forEach(function (b) {
    b.addEventListener("click", function () {
      $$("#sched-seg button").forEach(function (x) { x.classList.remove("on"); });
      b.classList.add("on");
      sizeSegThumb();
      var grid = b.dataset.view === "grid";
      $("#view-grid").style.display = grid ? "block" : "none";
      $("#view-list").style.display = grid ? "none" : "block";
    });
  });

  $$("#island button").forEach(function (b) {
    b.addEventListener("click", function () { setTab(b.dataset.tab); });
  });

  /* ---------- 遮罩 / 抽屉 / 弹层 ---------- */
  var scrim = $("#scrim");

  function openDrawer() {
    $("#drawer").classList.add("show");
    scrim.classList.add("show");
  }

  function closeAll() {
    $("#drawer").classList.remove("show");
    $$(".sheet").forEach(function (s) { s.classList.remove("show"); });
    scrim.classList.remove("show");
  }

  scrim.addEventListener("click", closeAll);
  $("#topbar").addEventListener("click", openDrawer);
  $$("[data-close]").forEach(function (b) { b.addEventListener("click", closeAll); });

  /** 抽屉里这些行只有「设置」在网页端有对应页面，其余一律回手机操作。 */
  var DRAWER_NEEDS_PHONE = {
    zju: "学在浙大绑定",
    shaoda: "校历导入",
    import: "添加课程表",
    semester: "修改学期",
    generate: "一键生成规则",
    cats: "课程分类",
    widget: "桌面小组件",
    websync: "网页同步开关"
  };

  $$(".drawer-row").forEach(function (b) {
    b.addEventListener("click", function () {
      var action = b.dataset.action;
      closeAll();
      if (action === "settings") {
        setTab("settings");
        return;
      }
      toast((DRAWER_NEEDS_PHONE[action] || "这项") + " · 在手机上操作");
    });
  });

  var drawerClose = $("#drawer-close");
  if (drawerClose) {
    drawerClose.addEventListener("click", function (e) {
      e.stopPropagation();
      closeAll();
    });
  }

  $("#btn-search").addEventListener("click", function (e) {
    e.stopPropagation();
    setTab("checklist");
    toast("搜索在手机上更完整（网页端暂为只读）");
  });

  /* 筛选 chip：分组方式单选、状态筛选多选、类型单选 —— 全部落到 FILTER 上再重画。
     之前的版本只切高亮不做二次过滤，用户点完发现列表没动，会以为网页端坏了。 */
  $$(".chip-row").forEach(function (row) {
    row.addEventListener("click", function (e) {
      var chip = e.target.closest(".chip");
      if (!chip) return;

      if (chip.dataset.group) {
        FILTER.grouping = chip.dataset.group;
      } else if (chip.dataset.status) {
        var k = chip.dataset.status;
        if (FILTER.status.has(k)) FILTER.status.delete(k);
        else FILTER.status.add(k);
        // 两个都关掉等于什么都不显示，把用户挡在一个空列表前没有意义
        if (FILTER.status.size === 0) FILTER.status.add(k);
      } else if (chip.dataset.type !== undefined) {
        FILTER.typeKey = chip.dataset.type;
      } else if (chip.textContent.trim().charAt(0) === "+") {
        toast("新建分类在手机上操作");
        return;
      } else {
        return;
      }
      syncChips();
      renderChecklist();
    });
  });

  /** 把 FILTER 的状态刷回 chip 的选中态（分组与类型单选，状态多选）。 */
  function syncChips() {
    $$("#chips-row1 .chip").forEach(function (c) {
      if (c.dataset.group) c.classList.toggle("on", c.dataset.group === FILTER.grouping);
      if (c.dataset.status) c.classList.toggle("on", FILTER.status.has(c.dataset.status));
    });
    $$("#chips-row2 .chip").forEach(function (c) {
      if (c.dataset.type !== undefined) {
        c.classList.toggle("on", (c.dataset.type || "") === FILTER.typeKey);
      }
    });
  }

  /** 第二行类型 chip 跟着真实数据重建：手机上删了/改了分类，这里也跟着变。 */
  function renderTypeChips() {
    var row = $("#chips-row2");
    if (!row) return;
    var seen = {};
    var labels = [];
    (DATA.tasks || []).forEach(function (t) {
      var l = (t.typeLabel || "").trim();
      if (!l || seen[l]) return;
      seen[l] = true;
      labels.push(l);
    });
    row.innerHTML =
      '<button class="chip' + (FILTER.typeKey ? "" : " on") + '" data-type="">全部分类</button>' +
      labels
        .map(function (l) {
          return (
            '<button class="chip" data-type="' + esc(l) + '">' + esc(l) + "</button>"
          );
        })
        .join("") +
      '<button class="chip">+ 新建</button>';
  }

  /* 设置行：网页端只展示，修改留给手机 */
  $$(".setting-row").forEach(function (row) {
    row.addEventListener("click", function () {
      var name = row.querySelector(".setting-name");
      toast((name ? name.textContent : "这项设置") + " · 在手机上修改");
    });
  });

  /* ---------- 详情弹层 ---------- */
  function openTaskSheet(t) {
    $("#ts-title").textContent = t.title;
    $("#ts-due").textContent = t.dueText || "不设截止";
    $("#ts-course").textContent = t.courseName || "未关联课程";
    $("#ts-type").textContent = t.typeLabel || "未分类";

    // 备注只在真有内容时出现：留一块空的说明框，读起来像「这里本该有东西」。
    var note = (t.note || "").trim();
    $("#ts-note").textContent = note || "暂无备注";
    var block = $("#ts-note-block");
    if (block) {
      block.textContent = note;
      block.style.display = note ? "" : "none";
    }
    var btn = $("#ts-done");
    btn.textContent = t.done ? "恢复为待完成" : "标记完成";
    btn.onclick = function () {
      if (window.MiuSync && window.MiuSync.setTaskDone) {
        window.MiuSync.setTaskDone(t, !t.done, function () { closeAll(); });
      } else {
        t.done = !t.done;
        renderTasks();
        closeAll();
      }
    };
    $("#task-sheet").classList.add("show");
    scrim.classList.add("show");
  }

  function openCourseSheet(c) {
    $("#ts-title").textContent = c.name || "课程";
    $("#ts-due").textContent = "第 " + c.start + "-" + c.end + " 节";
    $("#ts-course").textContent = c.room || "未填写教室";
    $("#ts-type").textContent = c.timeText || "";
    $("#ts-note").textContent = c.teacher ? "任课教师：" + c.teacher : "课程详情在手机上更完整。";
    $("#ts-done").textContent = "知道了";
    $("#ts-done").onclick = closeAll;
    $("#task-sheet").classList.add("show");
    scrim.classList.add("show");
  }

  var fab = $("#fab");
  if (fab) {
    fab.addEventListener("click", function () {
      toast("新建与循环设置在手机上操作");
    });
  }

  /* ---------- 周切换 ---------- */
  $("#week-prev").addEventListener("click", function () {
    if (DATA.week <= 1) return;
    DATA.week -= 1;
    renderGrid();
    renderDayList();
  });
  $("#week-next").addEventListener("click", function () {
    if (DATA.week >= (DATA.totalWeeks || 20)) return;
    DATA.week += 1;
    renderGrid();
    renderDayList();
  });

  /* ---------- Toast ---------- */
  var toastTimer = null;
  function toast(text) {
    var el = $("#toast");
    if (!el) return;
    el.textContent = text;
    el.classList.add("show");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.classList.remove("show"); }, 1900);
  }

  /* ---------- 对外 ---------- */
  /**
   * 设置页里**网页端真的知道**的几行。
   *
   * 其余行（壁纸、图标、提醒、天气、学在浙大…）的状态只存在手机本地，
   * 不在这份快照里 —— 与其显示一个编出来的「杭州 · 中国 AQI」，
   * 不如留一个「—」，用户点一下就知道要回手机改。
   */
  function renderSettings(info) {
    var week = $("#setting-week");
    if (week) {
      week.textContent = DATA.week
        ? "第 " + DATA.week + " 周" + (DATA.totalWeeks ? " · 共 " + DATA.totalWeeks + " 周" : "")
        : "—";
    }
    var sync = $("#set-sync");
    if (sync) sync.textContent = info && info.online ? "已连接" : "未连接";
    var about = $("#set-about");
    if (about && info && info.appVersion) about.textContent = info.appVersion;
  }

  function render(model) {
    DATA = Object.assign(DATA, model || {});
    renderHero();
    renderTodayCourses();
    renderTypeChips();
    syncChips();
    renderTasks();
    renderGrid();
    renderDayList();
    setTab(currentTab);
  }

  function setConnection(info) {
    var pill = $("#conn-pill");
    if (pill) {
      pill.classList.toggle("off", !info.online);
      pill.innerHTML = '<span class="status-dot"></span>' + (info.online ? "已连接" : "未连接");
    }
    var dev = $("#conn-device");
    if (dev) dev.textContent = info.deviceName || "—";
    var ver = $("#conn-version");
    if (ver) ver.textContent = info.appVersion || "—";
    renderSettings(info);
    var rev = $("#conn-revision");
    if (rev) rev.textContent = info.revision != null ? String(info.revision) : "—";
    var at = $("#conn-time");
    if (at) at.textContent = info.syncedAt || "—";
  }

  function showConnect(visible) {
    var el = $("#connect");
    if (el) el.classList.toggle("hide", !visible);
  }

  window.MiuUI = {
    render: render,
    rerender: function () { render({}); },
    toast: toast,
    setConnection: setConnection,
    showConnect: showConnect,
    setTab: setTab,
    data: function () { return DATA; }
  };

  /* ---------- 状态栏时间 ---------- */
  function tickClock() {
    var el = $("#sb-time");
    if (!el) return;
    var d = new Date();
    el.textContent = String(d.getHours()).padStart(2, "0") + ":" + String(d.getMinutes()).padStart(2, "0");
  }
  tickClock();
  setInterval(tickClock, 20000);

  /* ---------- 启动 ---------- */
  renderHero();
  renderTodayCourses();
  renderTasks();
  renderGrid();
  renderDayList();

  requestAnimationFrame(function () {
    var start = (location.hash || "").replace("#", "");
    if (["schedule", "checklist", "settings"].indexOf(start) >= 0) setTab(start);
    else setTab("dashboard");
    sizeSegThumb();
    // 本地调试：控制台里可先给 window.MIUMOCK 赋值再刷新，离线看版式
    if (window.MIUMOCK) render(window.MIUMOCK);
  });
  window.addEventListener("resize", sizeSegThumb);
})();
