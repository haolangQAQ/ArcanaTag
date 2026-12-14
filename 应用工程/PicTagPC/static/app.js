(() => {
  "use strict";

  const $ = (id) => document.getElementById(id);
  const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

  const state = {
    tab: "gallery",
    view: "all",
    albumId: "",
    smartAlbumId: "",
    tagStatus: "all",
    r18Filter: "all",
    mediaType: "all",
    masonry: false,
    multiSelect: false,
    selectedIds: new Set(),
    items: [],
    lbIndex: -1,
    lbZoom: 1,
    lbBubblesVisible: true,
    lbDepthActive: false,
    settings: {},
    presets: [],
    env: null,
    tagPollTimer: null,
  };

  async function api(url, opts = {}) {
    const res = await fetch(url, {
      headers: { "Content-Type": "application/json", ...(opts.headers || {}) },
      ...opts,
    });
    if (res.status === 423) {
      showLockModal();
      throw new Error("应用已锁定");
    }
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.detail || data.message || `HTTP ${res.status}`);
    return data;
  }

  // ---- Theme ----
  function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme === "light" ? "light" : "dark");
    $("btnThemeToggle").textContent = theme === "light" ? "☀️ 浅色" : "🌙 深色";
  }

  // ---- Disclaimer & Lock ----
  async function checkDisclaimerAndLock() {
    const disc = await api("/api/disclaimer");
    if (!disc.accepted) {
      const box = $("disclaimerScroll");
      box.textContent = disc.text;
      $("disclaimerModal").classList.remove("hidden");
      const checkScroll = () => {
        if (box.scrollTop + box.clientHeight >= box.scrollHeight - 12) {
          $("btnDisclaimerAccept").disabled = false;
        }
      };
      box.addEventListener("scroll", checkScroll);
      setTimeout(checkScroll, 100);
    }
    const lock = await fetch("/api/lock/status").then((r) => r.json()).catch(() => ({}));
    $("btnLockNow").classList.toggle("hidden", !lock.pin_enabled);
    if (lock.locked) showLockModal();
  }

  function showLockModal() {
    $("lockError").textContent = "";
    $("lockPinInput").value = "";
    $("lockModal").classList.remove("hidden");
    $("lockPinInput").focus();
  }

  // ---- Gallery ----
  async function loadGallery() {
    const parseList = (v) => v.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean);
    const body = {
      view: state.tab === "favorites" ? "favorites" : state.view,
      album_id: state.albumId,
      smart_album_id: state.smartAlbumId,
      search: $("chkSemantic").checked ? "" : $("searchInput").value.trim(),
      semantic_query: $("chkSemantic").checked ? $("searchInput").value.trim() : "",
      include_tags: parseList($("boolAnd").value),
      any_tags: parseList($("boolOr").value),
      exclude_tags: parseList($("boolNot").value),
      media_type: state.mediaType,
      r18_filter: state.r18Filter,
      tag_status: state.tagStatus,
      sort: $("sortSelect").value,
      offset: 0,
      limit: 200,
    };
    const data = await api("/api/gallery/query", { method: "POST", body: JSON.stringify(body) });
    state.items = data.items || [];
    $("galleryCount").textContent = `${data.total ?? state.items.length} 项`;
    renderGallery();
  }

  function renderGallery() {
    const c = $("galleryContainer");
    c.className = state.masonry ? "gallery-masonry" : "gallery-grid";
    if (!state.items.length) {
      c.innerHTML = `<div class="panel-card small-note">当前视图暂无媒体，点击右上角「导入文件夹」或「导入文件」开始整理。</div>`;
      return;
    }
    c.innerHTML = state.items.map((it, idx) => {
      const sel = state.selectedIds.has(it.item_id) ? "selected" : "";
      const badges = [];
      if (it.is_r18) badges.push(`<span class="badge badge-r18">R18</span>`);
      if (it.is_animated_gif) badges.push(`<span class="badge">GIF</span>`);
      else if (it.media_type === "video") badges.push(`<span class="badge">VIDEO</span>`);
      if (it.favorite) badges.push(`<span class="badge">⭐</span>`);
      const tagCount = (it.tags || []).length;
      return `
        <div class="media-card ${sel}" data-idx="${idx}" data-id="${esc(it.item_id)}">
          <img class="media-thumb" loading="lazy" src="/api/thumb/${esc(it.item_id)}" alt="${esc(it.display_name)}" />
          <div class="media-badges"><div>${badges.join(" ")}</div><span class="badge">${tagCount} 标签</span></div>
          <div class="media-meta">
            <span class="media-name" title="${esc(it.display_name)}">${esc(it.display_name)}</span>
          </div>
        </div>`;
    }).join("");

    c.querySelectorAll(".media-card").forEach((el) => {
      el.addEventListener("click", () => {
        const idx = Number(el.dataset.idx);
        const id = el.dataset.id;
        if (state.multiSelect) {
          if (state.selectedIds.has(id)) state.selectedIds.delete(id);
          else state.selectedIds.add(id);
          updateBatchBar();
          el.classList.toggle("selected");
        } else {
          openLightbox(idx);
        }
      });
    });
  }

  function updateBatchBar() {
    const n = state.selectedIds.size;
    $("batchBar").classList.toggle("hidden", !state.multiSelect || n === 0);
    $("batchCount").textContent = `已选 ${n} 项`;
  }

  // ---- Lightbox + Translation + 3D Depth ----
  function openLightbox(idx) {
    if (idx < 0 || idx >= state.items.length) return;
    state.lbIndex = idx;
    state.lbZoom = 1;
    state.lbDepthActive = false;
    state.lbBubblesVisible = true;
    const it = state.items[idx];
    $("lightbox").classList.remove("hidden");
    $("lbTitle").textContent = it.display_name || it.item_id;
    $("lbMeta").textContent = `${it.width || 0}×${it.height || 0} · ${(Number(it.size_bytes || 0) / 1024).toFixed(1)} KB · 美学 ${(Number(it.aesthetic_score || 0) * 100).toFixed(0)}%`;
    $("lbFavBtn").textContent = it.favorite ? "⭐ 已收藏" : "☆ 收藏";
    $("lbR18Btn").textContent = it.is_r18 ? "🔞 R18 (是)" : "🔞 设为 R18";
    $("lbBubbles").innerHTML = "";
    $("lbRetranslate").classList.add("hidden");
    $("lbToggleBubbles").classList.add("hidden");
    $("lbTranslateStatus").textContent = "";
    $("lbDepthCanvas").classList.add("hidden");

    const img = $("lbImg");
    const vid = $("lbVideo");
    if (it.media_type === "video") {
      img.classList.add("hidden");
      vid.classList.remove("hidden");
      vid.src = `/api/media/${encodeURIComponent(it.item_id)}`;
    } else {
      vid.pause();
      vid.classList.add("hidden");
      img.classList.remove("hidden");
      img.src = `/api/media/${encodeURIComponent(it.item_id)}`;
    }
    applyLbTransform();
    renderLbTags(it);
  }

  function applyLbTransform() {
    $("lbMediaWrap").style.transform = `scale(${state.lbZoom})`;
  }

  function renderLbTags(it) {
    const box = $("lbTags");
    box.innerHTML = (it.tags || []).map((t) => `
      <span class="tag-pill">${esc(t)} <button data-tag="${esc(t)}" title="移除并抑制该标签">×</button></span>
    `).join("");
    box.querySelectorAll("button").forEach((b) => {
      b.addEventListener("click", async () => {
        const res = await api(`/api/items/${encodeURIComponent(it.item_id)}/update`, {
          method: "POST",
          body: JSON.stringify({ suppress_tag: b.dataset.tag }),
        });
        state.items[state.lbIndex] = res.item;
        renderLbTags(res.item);
      });
    });
  }

  async function runTranslate(force) {
    const it = state.items[state.lbIndex];
    if (!it) return;
    $("lbTranslateStatus").textContent = force ? "正在强制重新翻译..." : "正在识别与翻译...";
    try {
      const res = await api(`/api/translate/${encodeURIComponent(it.item_id)}`, {
        method: "POST",
        body: JSON.stringify({ mode: "auto", force }),
      });
      renderBubbles(res.boxes || []);
      $("lbRetranslate").classList.remove("hidden");
      $("lbToggleBubbles").classList.remove("hidden");
      $("lbTranslateStatus").textContent = res.warning || `翻译完成（${(res.boxes || []).length} 处气泡${res.cached ? " · 缓存" : ""}）`;
    } catch (err) {
      $("lbTranslateStatus").textContent = `翻译失败: ${err.message}`;
    }
  }

  function renderBubbles(boxes) {
    const wrap = $("lbBubbles");
    wrap.innerHTML = boxes.map((b) => {
      const [x1, y1, x2, y2] = b.box;
      const left = (x1 / 10).toFixed(2) + "%";
      const top = (y1 / 10).toFixed(2) + "%";
      const width = Math.max(4, (x2 - x1) / 10).toFixed(2) + "%";
      const height = Math.max(3, (y2 - y1) / 10).toFixed(2) + "%";
      return `<div class="lb-bubble" style="left:${left};top:${top};width:${width};height:${height};background:${esc(b.bg_color || "#fff")};color:${esc(b.fg_color || "#111")}">${esc(b.translated)}</div>`;
    }).join("");
    wrap.classList.remove("hidden");
  }

  async function toggleDepth3d() {
    const it = state.items[state.lbIndex];
    if (!it || it.media_type === "video") return;
    const canvas = $("lbDepthCanvas");
    const img = $("lbImg");
    if (state.lbDepthActive) {
      state.lbDepthActive = false;
      canvas.classList.add("hidden");
      img.classList.remove("hidden");
      return;
    }
    $("lbTranslateStatus").textContent = "正在生成 3D 景深图...";
    try {
      const resp = await fetch(`/api/depth/${encodeURIComponent(it.item_id)}`);
      if (!resp.ok) throw new Error((await resp.json().catch(() => ({}))).detail || "景深模型未就绪");
      const blob = await resp.blob();
      const depthImg = new Image();
      depthImg.src = URL.createObjectURL(blob);
      await new Promise((r) => (depthImg.onload = r));
      const w = Math.min(img.naturalWidth || 480, 480);
      const h = Math.round((w / (img.naturalWidth || 480)) * (img.naturalHeight || 480));
      canvas.width = w;
      canvas.height = h;
      const ctx = canvas.getContext("2d");
      const srcC = document.createElement("canvas");
      srcC.width = w; srcC.height = h;
      const srcCtx = srcC.getContext("2d");
      srcCtx.drawImage(img, 0, 0, w, h);
      const srcImg = srcCtx.getImageData(0, 0, w, h);
      const dCanvas = document.createElement("canvas");
      dCanvas.width = w; dCanvas.height = h;
      dCanvas.getContext("2d").drawImage(depthImg, 0, 0, w, h);
      const dData = dCanvas.getContext("2d").getImageData(0, 0, w, h).data;
      const outImg = ctx.createImageData(w, h);
      img.classList.add("hidden");
      canvas.classList.remove("hidden");
      state.lbDepthActive = true;
      $("lbTranslateStatus").textContent = "3D 景深已开启：移动鼠标体验视差";

      const drawShift = (nx, ny) => {
        if (!state.lbDepthActive) return;
        const s = srcImg.data;
        const o = outImg.data;
        const maxDx = nx * 16;
        const maxDy = ny * 16;
        for (let y = 0; y < h; y++) {
          for (let x = 0; x < w; x++) {
            const idx = (y * w + x) * 4;
            const depthNorm = dData[idx] / 255.0;
            const sx = Math.max(0, Math.min(w - 1, Math.round(x - maxDx * depthNorm)));
            const sy = Math.max(0, Math.min(h - 1, Math.round(y - maxDy * depthNorm)));
            const sIdx = (sy * w + sx) * 4;
            o[idx] = s[sIdx];
            o[idx + 1] = s[sIdx + 1];
            o[idx + 2] = s[sIdx + 2];
            o[idx + 3] = 255;
          }
        }
        ctx.putImageData(outImg, 0, 0);
      };
      drawShift(0, 0);
      canvas.onmousemove = (ev) => {
        const r = canvas.getBoundingClientRect();
        const nx = ((ev.clientX - r.left) / r.width - 0.5) * 2;
        const ny = ((ev.clientY - r.top) / r.height - 0.5) * 2;
        drawShift(nx, ny);
      };
    } catch (err) {
      $("lbTranslateStatus").textContent = err.message;
    }
  }

  // ---- Albums & Series ----
  async function loadAlbumsView() {
    const [albRes, serRes] = await Promise.all([api("/api/albums"), api("/api/series/scan")]);
    const el = $("viewAlbums");
    const albums = albRes.albums || [];
    const smarts = albRes.smart_albums || [];
    const clusters = serRes.clusters || [];
    el.innerHTML = `
      <div class="panel-card">
        <div class="panel-title"><span>📁 手动相册</span><button id="btnNewAlbum" class="btn btn-primary btn-sm">+ 新建相册</button></div>
        <div class="tag-cloud">${albums.length ? albums.map((a) => `
          <div class="tag-pill" style="cursor:pointer" data-alb="${esc(a.id)}">📁 ${esc(a.name)} <button data-del-alb="${esc(a.id)}">×</button></div>
        `).join("") : '<span class="small-note">暂无相册</span>'}</div>
      </div>
      <div class="panel-card">
        <div class="panel-title"><span>✨ 智能动态相册</span><button id="btnNewSmart" class="btn btn-sm">+ 新建规则</button></div>
        <div class="tag-cloud">${smarts.length ? smarts.map((s) => `
          <div class="tag-pill" style="cursor:pointer" data-smart="${esc(s.id)}">✨ ${esc(s.name)} <button data-del-smart="${esc(s.id)}">×</button></div>
        `).join("") : '<span class="small-note">暂无智能相册</span>'}</div>
      </div>
      <div class="panel-card">
        <div class="panel-title"><span>🧩 套图 / 差分自动归拢（${clusters.length} 组）</span></div>
        ${clusters.length ? clusters.map((c) => `
          <div style="display:flex;align-items:center;justify-content:space-between;padding:8px 0;border-bottom:1px solid var(--border)">
            <div><strong>${esc(c.suggested_name)}</strong> <span class="small-note">(${c.count} 项 · ${esc(c.reason)})</span></div>
            <div style="display:flex;gap:6px">
              <button class="btn btn-primary btn-sm" data-acc-ser="${esc(c.cluster_id)}" data-name="${esc(c.suggested_name)}" data-ids='${JSON.stringify(c.item_ids)}'>建为相册</button>
              <button class="btn btn-sm" data-dis-ser="${esc(c.cluster_id)}">忽略</button>
            </div>
          </div>
        `).join("") : '<div class="small-note">未发现新的套图或差分序列。</div>'}
      </div>`;

    $("btnNewAlbum").onclick = async () => {
      const name = prompt("输入新相册名称：");
      if (name && name.trim()) {
        await api("/api/albums", { method: "POST", body: JSON.stringify({ name: name.trim() }) });
        loadAlbumsView();
      }
    };
    $("btnNewSmart").onclick = async () => {
      const name = prompt("输入智能相册名称：");
      if (!name || !name.trim()) return;
      const tags = (prompt("输入必须包含的标签（逗号分隔）：") || "").split(/[,，\s]+/).filter(Boolean);
      await api("/api/smart-albums", { method: "POST", body: JSON.stringify({ name: name.trim(), include_tags: tags }) });
      loadAlbumsView();
    };
    el.querySelectorAll("[data-alb]").forEach((p) => {
      p.onclick = (e) => {
        if (e.target.dataset.delAlb) return;
        state.view = "album";
        state.albumId = p.dataset.alb;
        switchTab("gallery");
      };
    });
    el.querySelectorAll("[data-del-alb]").forEach((b) => {
      b.onclick = async (e) => { e.stopPropagation(); await api(`/api/albums/${b.dataset.delAlb}`, { method: "DELETE" }); loadAlbumsView(); };
    });
    el.querySelectorAll("[data-smart]").forEach((p) => {
      p.onclick = (e) => {
        if (e.target.dataset.delSmart) return;
        state.view = "smart_album";
        state.smartAlbumId = p.dataset.smart;
        switchTab("gallery");
      };
    });
    el.querySelectorAll("[data-del-smart]").forEach((b) => {
      b.onclick = async (e) => { e.stopPropagation(); await api(`/api/smart-albums/${b.dataset.delSmart}`, { method: "DELETE" }); loadAlbumsView(); };
    });
    el.querySelectorAll("[data-acc-ser]").forEach((b) => {
      b.onclick = async () => {
        await api("/api/series/accept", { method: "POST", body: JSON.stringify({ cluster_id: b.dataset.accSer, name: b.dataset.name, item_ids: JSON.parse(b.dataset.ids) }) });
        loadAlbumsView();
      };
    });
    el.querySelectorAll("[data-dis-ser]").forEach((b) => {
      b.onclick = async () => {
        await api("/api/series/dismiss", { method: "POST", body: JSON.stringify({ cluster_id: b.dataset.disSer }) });
        loadAlbumsView();
      };
    });
  }

  // ---- Dedup ----
  async function loadDedupView() {
    const res = await api("/api/dedup/scan");
    const el = $("viewDedup");
    const exact = res.exact_groups || [];
    const near = res.near_groups || [];
    const renderGroups = (groups) => groups.length ? groups.map((g, gi) => `
      <div class="panel-card" id="dedupGrp${gi}">
        <div class="panel-title"><span>${esc(g.label)} (${g.similarity}%)</span>
          <button class="btn btn-danger btn-sm" data-trash-grp='${JSON.stringify(g.items.filter((x) => x.item_id !== g.recommended_keep_id).map((x) => x.item_id))}'>保留最高分辨率，其余移入回收站</button>
        </div>
        <div class="gallery-grid">${g.items.map((it) => `
          <div class="media-card">
            <img class="media-thumb" src="/api/thumb/${esc(it.item_id)}" alt="" />
            <div class="media-badges"><span class="badge">${it.item_id === g.recommended_keep_id ? "推荐保留" : "重复项"}</span></div>
            <div class="media-meta"><span class="media-name">${esc(it.display_name)}</span><span>${it.width}×${it.height}</span></div>
          </div>`).join("")}
        </div>
      </div>`).join("") : '<div class="panel-card small-note">未发现重复项。</div>';

    el.innerHTML = `
      <div class="panel-card" style="display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px">
        <div><strong>精确与视觉近似查重</strong> <span class="small-note">精确重复 ${exact.length} 组 · 视觉近似 ${near.length} 组 · 待补全像素哈希 ${res.missing_pixel_hash_count} 项</span></div>
        <button id="btnBackfillPx" class="btn btn-sm">🔄 后台回填像素哈希</button>
      </div>
      <div class="dedup-layout">
        <div class="dedup-list">
          <h4>精确重复（字节 / EXIF 归一化像素完全一致）</h4>
          ${renderGroups(exact)}
          <h4>视觉近似（已过滤纯色/低方差 pHash 误判）</h4>
          ${renderGroups(near)}
        </div>
        <div class="dedup-slider-rail"><input id="dedupJump" type="range" class="dedup-slider" min="0" max="100" value="0" title="快速翻页滑块" /></div>
      </div>`;

    $("btnBackfillPx").onclick = async () => { await api("/api/dedup/backfill", { method: "POST" }); alert("已启动后台像素哈希回填！"); };
    $("dedupJump").oninput = (ev) => {
      const sc = $("mainScroll");
      sc.scrollTop = (Number(ev.target.value) / 100) * (sc.scrollHeight - sc.clientHeight);
    };
    el.querySelectorAll("[data-trash-grp]").forEach((b) => {
      b.onclick = async () => {
        await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: JSON.parse(b.dataset.trashGrp), action: "trash" }) });
        loadDedupView();
      };
    });
  }

  // ---- Trash ----
  async function loadTrashView() {
    const res = await api("/api/gallery/query", { method: "POST", body: JSON.stringify({ view: "trash", limit: 200 }) });
    const items = res.items || [];
    const el = $("viewTrash");
    el.innerHTML = `
      <div class="panel-card" style="display:flex;justify-content:space-between;align-items:center">
        <strong>🗑️ 回收站（${items.length} 项）</strong>
        <button id="btnEmptyTrash" class="btn btn-danger btn-sm">清空回收站</button>
      </div>
      <div class="gallery-grid">${items.map((it) => `
        <div class="media-card">
          <img class="media-thumb" src="/api/thumb/${esc(it.item_id)}" alt="" />
          <div class="media-meta">
            <span class="media-name">${esc(it.display_name)}</span>
            <button class="btn btn-sm" data-restore="${esc(it.item_id)}">恢复</button>
          </div>
        </div>`).join("")}</div>`;
    $("btnEmptyTrash").onclick = async () => { if (confirm("确定永久清空回收站？")) { await api("/api/trash/empty", { method: "POST" }); loadTrashView(); } };
    el.querySelectorAll("[data-restore]").forEach((b) => {
      b.onclick = async () => { await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: [b.dataset.restore], action: "restore" }) }); loadTrashView(); };
    });
  }

  // ---- Phone Sync ----
  async function loadSyncView() {
    const usb = await api("/api/usb/devices").catch(() => ({ devices: [] }));
    const el = $("viewSync");
    const devs = usb.devices || [];
    el.innerHTML = `
      <div class="panel-card">
        <div class="panel-title"><span>📱 USB 零流量手机同步 (.ptvault)</span><button id="btnRefreshUsb" class="btn btn-sm">刷新设备</button></div>
        <div class="field"><label>已连接 ADB 设备</label>
          <select id="usbSelect" class="select">${devs.length ? devs.map((d) => `<option value="${esc(d.serial)}">${esc(d.model || d.serial)} (${esc(d.status)})</option>`).join("") : '<option value="">未检测到 USB 调试设备</option>'}</select>
        </div>
        <div class="field"><label>保险箱密码（与手机端一致）</label><input id="syncPwd" type="password" class="input" placeholder="输入 .ptvault 加密密码..." /></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <button id="btnPullPhone" class="btn btn-sm">⬇️ 从手机拉取待打标媒体</button>
          <button id="btnPushPhone" class="btn btn-primary btn-sm">⬆️ 打包并推送 .ptvault 到手机</button>
        </div>
        <div id="syncLog" class="small-note" style="margin-top:10px"></div>
      </div>`;
    $("btnRefreshUsb").onclick = loadSyncView;
    $("btnPullPhone").onclick = async () => {
      const serial = $("usbSelect").value;
      $("syncLog").textContent = "正在从手机拉取...";
      const r = await api("/api/usb/pull", { method: "POST", body: JSON.stringify({ serial }) });
      $("syncLog").textContent = `拉取完成：${r.pulled_count ?? 0} 项`;
    };
    $("btnPushPhone").onclick = async () => {
      const serial = $("usbSelect").value;
      const password = $("syncPwd").value;
      $("syncLog").textContent = "正在打包并推送...";
      const r = await api("/api/sync/usb", { method: "POST", body: JSON.stringify({ serial, password, only_done: true }) });
      $("syncLog").textContent = `推送完成：${r.count} 项 -> ${r.remote_path}`;
    };
  }

  // ---- Settings & About ----
  async function loadSettingsView() {
    const [s, presetsRes, env, cache] = await Promise.all([
      api("/api/settings"),
      api("/api/translate/presets"),
      api("/api/env"),
      api("/api/translate/cache"),
    ]);
    state.settings = s;
    state.presets = presetsRes.presets || [];
    state.env = env;

    const el = $("viewSettings");
    el.innerHTML = `
      <div class="panel-card">
        <div class="panel-title"><span>🎨 外观与 AI 视觉打标引擎</span></div>
        <div class="grid-2">
          <div class="field"><label>界面主题</label>
            <select id="setTheme" class="select">
              <option value="dark" ${s.theme === "dark" ? "selected" : ""}>深色模式</option>
              <option value="light" ${s.theme === "light" ? "selected" : ""}>浅色模式</option>
            </select>
          </div>
          <div class="field"><label>视觉打标档位（零 GPL/AGPL Arcana 引擎）</label>
            <select id="setTier" class="select">
              <option value="auto" ${s.performance_tier === "auto" ? "selected" : ""}>自动（优先旗舰 Arcana-Mondo 512）</option>
              <option value="mondo" ${s.performance_tier === "mondo" ? "selected" : ""}>旗舰 · Arcana-Mondo 512</option>
              <option value="matto" ${s.performance_tier === "matto" ? "selected" : ""}>标准 · Arcana-Matto 448</option>
              <option value="matto_fortuna" ${s.performance_tier === "matto_fortuna" ? "selected" : ""}>解耦 · Arcana-Matto + Fortuna</option>
              <option value="matto_lite" ${s.performance_tier === "matto_lite" ? "selected" : ""}>极速 · Arcana-Matto Lite 384</option>
            </select>
          </div>
        </div>
      </div>

      <div class="panel-card">
        <div class="panel-title"><span>💬 漫画翻译与在线视觉 API（12 家预设 + 独立 Key 保险库）</span></div>
        <div class="grid-2">
          <div class="field"><label>翻译模式</label>
            <select id="setTrMode" class="select">
              <option value="auto" ${s.translate_mode === "auto" ? "selected" : ""}>离线优先（无本地 LLM 时提示）</option>
              <option value="online" ${s.translate_mode === "online" ? "selected" : ""}>在线视觉 API</option>
            </select>
          </div>
          <div class="field"><label>厂商预设</label>
            <select id="setVlmPreset" class="select">${state.presets.map((p) => `<option value="${esc(p.id)}" ${s.vlm_preset === p.id ? "selected" : ""}>${esc(p.name)}</option>`).join("")}</select>
          </div>
          <div class="field"><label>Base URL</label><input id="setVlmUrl" class="input" value="${esc(s.vlm_base_url)}" /></div>
          <div class="field"><label>模型名称</label><input id="setVlmModel" class="input" value="${esc(s.vlm_model)}" /></div>
        </div>
        <div class="field"><label>API Key（切换厂商自动保存与恢复）</label><input id="setVlmKey" type="password" class="input" value="${esc(s.vlm_api_key)}" placeholder="sk-..." /></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap;margin-bottom:10px">
          <button id="btnSaveSettings" class="btn btn-primary btn-sm">💾 保存设置</button>
          <button id="btnTestApi" class="btn btn-sm">🔌 测试连通性</button>
          <button id="btnQueryBal" class="btn btn-sm">💰 查询余额</button>
          <button id="btnClearTrCache" class="btn btn-sm">🧹 清除翻译缓存 (${cache.size_mb} MB / ${cache.count} 条)</button>
        </div>
        <div id="apiTestMsg" class="small-note" style="margin-bottom:8px"></div>
        <div class="warn-note">安全审查与免责提示：商业在线视觉 API 均设有严格内容安全审查，翻译敏感/R18 内容可能触发拦截、限流或封号风险；敏感内容建议使用本地 Ollama 或离线模式，相关风险由使用者自行承担。</div>
      </div>

      <div class="panel-card">
        <div class="panel-title"><span>🔒 隐私应用锁与伪装密码</span></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <button id="btnSetPin" class="btn btn-sm">设置/修改密码与伪装密码</button>
          <button id="btnDisablePin" class="btn btn-danger btn-sm">关闭应用锁</button>
        </div>
      </div>

      <div class="panel-card">
        <div class="panel-title"><span>🧠 离线模型目录（零 GPL/AGPL · 硬件: ${esc(env.gpu_name)}）</span></div>
        <div style="display:grid;gap:6px">${(env.models || []).map((m) => `
          <div style="display:flex;justify-content:space-between;font-size:12.5px;padding:4px 0;border-bottom:1px solid var(--border)">
            <span>${m.ok ? "✅" : "⚪"} <strong>${esc(m.name)}</strong> <span class="small-note">(${esc(m.license)})</span></span>
            <span class="small-note">${m.ok ? `${m.size_mb} MB` : "未放置"}</span>
          </div>`).join("")}
        </div>
      </div>

      <div class="panel-card">
        <div class="panel-title"><span>ℹ️ 关于 ArcanaTag 桌面端 v1.0.0</span></div>
        <div class="star-card" id="btnGitHubStar">
          <div>
            <div style="font-weight:700;font-size:15px">⭐ 觉得好用就给我点个 Star 吧！</div>
            <div class="small-note">GitHub 开源仓库：https://github.com/haolangQAQ/ArcanaTag</div>
          </div>
          <span class="btn btn-primary btn-sm">前往 GitHub</span>
        </div>
        <div style="display:flex;gap:8px;margin-top:10px">
          <button id="btnGitHubModels" class="btn btn-sm">🧪 模型蒸馏仓库 (Arcana-Models)</button>
          <button id="btnViewDisclaimer" class="btn btn-sm">📜 查看完整免责声明</button>
        </div>
      </div>`;

    $("setVlmPreset").onchange = () => {
      const p = state.presets.find((x) => x.id === $("setVlmPreset").value);
      if (p) {
        $("setVlmUrl").value = p.base_url;
        $("setVlmModel").value = p.default_model;
        $("setVlmKey").value = (state.settings.api_key_vault || {})[p.id] || "";
      }
    };
    $("btnSaveSettings").onclick = async () => {
      const res = await api("/api/settings", {
        method: "POST",
        body: JSON.stringify({
          theme: $("setTheme").value,
          performance_tier: $("setTier").value,
          translate_mode: $("setTrMode").value,
          vlm_preset: $("setVlmPreset").value,
          vlm_base_url: $("setVlmUrl").value,
          vlm_model: $("setVlmModel").value,
          vlm_api_key: $("setVlmKey").value,
        }),
      });
      state.settings = res.settings;
      applyTheme(res.settings.theme);
      $("apiTestMsg").textContent = "设置已保存！";
    };
    $("btnTestApi").onclick = async () => {
      $("apiTestMsg").textContent = "正在测试连通性...";
      const r = await api("/api/translate/test", {
        method: "POST",
        body: JSON.stringify({ base_url: $("setVlmUrl").value, model: $("setVlmModel").value, api_key: $("setVlmKey").value }),
      });
      $("apiTestMsg").textContent = r.message;
    };
    $("btnQueryBal").onclick = async () => {
      $("apiTestMsg").textContent = "正在查询余额...";
      const r = await api("/api/translate/balance", {
        method: "POST",
        body: JSON.stringify({ preset_id: $("setVlmPreset").value, base_url: $("setVlmUrl").value, api_key: $("setVlmKey").value }),
      });
      $("apiTestMsg").textContent = r.message;
    };
    $("btnClearTrCache").onclick = async () => {
      const r = await api("/api/translate/cache", { method: "DELETE" });
      alert(`已清除 ${r.cleared_files} 条翻译缓存`);
      loadSettingsView();
    };
    $("btnSetPin").onclick = async () => {
      const pin = prompt("请输入 4~12 位主解锁密码：");
      if (!pin) return;
      const decoy = prompt("可选：输入 4~12 位伪装假密码（留空则不设）：") || "";
      await api("/api/lock/configure", { method: "POST", body: JSON.stringify({ pin, decoy_pin: decoy }) });
      $("btnLockNow").classList.remove("hidden");
      alert("应用锁已启用！");
    };
    $("btnDisablePin").onclick = async () => {
      await api("/api/lock/configure", { method: "POST", body: JSON.stringify({ disable: true }) });
      $("btnLockNow").classList.add("hidden");
      alert("应用锁已关闭");
    };
    $("btnGitHubStar").onclick = () => api("/api/system/open-url", { method: "POST", body: JSON.stringify({ url: "https://github.com/haolangQAQ/ArcanaTag" }) });
    $("btnGitHubModels").onclick = () => api("/api/system/open-url", { method: "POST", body: JSON.stringify({ url: "https://github.com/haolangQAQ/Arcana-Models" }) });
    $("btnViewDisclaimer").onclick = async () => {
      const d = await api("/api/disclaimer");
      alert(d.text);
    };
  }

  // ---- Tab Switching ----
  function switchTab(tab) {
    state.tab = tab;
    if (tab === "gallery") {
      if (state.view === "favorites") state.view = "all";
    }
    document.querySelectorAll(".nav-btn").forEach((b) => b.classList.toggle("active", b.dataset.tab === tab));
    const isGal = tab === "gallery" || tab === "favorites";
    $("galleryTopbar").classList.toggle("hidden", !isGal);
    $("filterBar").classList.toggle("hidden", !isGal);
    $("viewGallery").classList.toggle("hidden", !isGal);
    $("viewAlbums").classList.toggle("hidden", tab !== "albums");
    $("viewDedup").classList.toggle("hidden", tab !== "dedup");
    $("viewTrash").classList.toggle("hidden", tab !== "trash");
    $("viewSync").classList.toggle("hidden", tab !== "sync");
    $("viewSettings").classList.toggle("hidden", tab !== "settings");

    if (isGal) loadGallery();
    else if (tab === "albums") loadAlbumsView();
    else if (tab === "dedup") loadDedupView();
    else if (tab === "trash") loadTrashView();
    else if (tab === "sync") loadSyncView();
    else if (tab === "settings") loadSettingsView();
  }

  // ---- Tagging Poll ----
  async function pollTagProgress() {
    const st = await api("/api/progress").catch(() => null);
    if (!st) return;
    const running = Boolean(st.running);
    $("progressStrip").classList.toggle("hidden", !running);
    $("btnStopTag").classList.toggle("hidden", !running);
    $("btnStartTag").classList.toggle("hidden", running);
    if (running) {
      const pct = st.total > 0 ? Math.min(100, Math.round((st.done / st.total) * 100)) : 0;
      $("progressText").textContent = `${st.stage || "打标中"} (${st.done}/${st.total}) ${st.current_name || ""}`;
      $("progressFill").style.width = `${pct}%`;
      $("vramText").textContent = st.vram_used_mb ? `VRAM ${st.vram_used_mb} MB` : "";
    } else if (state.tagPollTimer) {
      clearInterval(state.tagPollTimer);
      state.tagPollTimer = null;
      loadGallery();
    }
  }

  // ---- Wire Events ----
  document.querySelectorAll(".nav-btn").forEach((b) => b.addEventListener("click", () => {
    state.view = b.dataset.tab === "favorites" ? "favorites" : "all";
    switchTab(b.dataset.tab);
  }));
  $("btnThemeToggle").onclick = async () => {
    const next = document.documentElement.getAttribute("data-theme") === "light" ? "dark" : "light";
    applyTheme(next);
    await api("/api/settings", { method: "POST", body: JSON.stringify({ theme: next }) }).catch(() => {});
  };
  $("btnLockNow").onclick = async () => { await api("/api/lock/lock", { method: "POST" }); showLockModal(); };
  $("btnUnlockSubmit").onclick = async () => {
    const res = await fetch("/api/lock/unlock", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pin: $("lockPinInput").value }) }).then((r) => r.json());
    if (res.ok) {
      $("lockModal").classList.add("hidden");
      switchTab(state.tab);
    } else {
      $("lockError").textContent = res.message || "密码错误";
    }
  };
  $("lockPinInput").addEventListener("keydown", (e) => { if (e.key === "Enter") $("btnUnlockSubmit").click(); });
  $("btnDisclaimerAccept").onclick = async () => { await api("/api/disclaimer/accept", { method: "POST" }); $("disclaimerModal").classList.add("hidden"); };
  $("btnDisclaimerDecline").onclick = async () => { await fetch("/api/app/exit", { method: "POST" }); window.close(); };

  $("searchInput").addEventListener("input", async () => {
    const q = $("searchInput").value.trim();
    if (!q || $("chkSemantic").checked) { $("suggestBox").classList.add("hidden"); return; }
    const res = await api(`/api/tags/suggest?q=${encodeURIComponent(q)}&limit=12`).catch(() => ({ tags: [] }));
    const tags = res.tags || [];
    if (!tags.length) { $("suggestBox").classList.add("hidden"); return; }
    $("suggestBox").innerHTML = tags.map((t) => `<div class="suggest-item" data-t="${esc(t.tag)}"><span>${esc(t.tag)} <small class="small-note">${esc(t.en)}</small></span><span class="small-note">${t.count}</span></div>`).join("");
    $("suggestBox").classList.remove("hidden");
    $("suggestBox").querySelectorAll(".suggest-item").forEach((el) => {
      el.onclick = () => { $("searchInput").value = el.dataset.t; $("suggestBox").classList.add("hidden"); loadGallery(); };
    });
  });
  $("searchInput").addEventListener("keydown", (e) => { if (e.key === "Enter") { $("suggestBox").classList.add("hidden"); loadGallery(); } });
  $("sortSelect").onchange = loadGallery;
  $("btnLayoutToggle").onclick = () => { state.masonry = !state.masonry; $("btnLayoutToggle").textContent = state.masonry ? "网格" : "瀑布流"; renderGallery(); };
  $("btnBoolToggle").onclick = () => $("boolDrawer").classList.toggle("hidden");
  $("btnApplyBool").onclick = loadGallery;

  document.querySelectorAll("#filterBar .chip").forEach((ch) => {
    ch.onclick = () => {
      const ft = ch.dataset.filterType;
      document.querySelectorAll(`#filterBar .chip[data-filter-type="${ft}"]`).forEach((x) => x.classList.remove("active"));
      ch.classList.add("active");
      if (ft === "tag_status") state.tagStatus = ch.dataset.val;
      if (ft === "r18") state.r18Filter = ch.dataset.val;
      if (ft === "media") state.mediaType = ch.dataset.val;
      loadGallery();
    };
  });

  $("btnMultiSelect").onclick = () => {
    state.multiSelect = !state.multiSelect;
    if (!state.multiSelect) state.selectedIds.clear();
    $("btnMultiSelect").classList.toggle("btn-primary", state.multiSelect);
    updateBatchBar();
    renderGallery();
  };
  $("btnBatchClear").onclick = () => { state.selectedIds.clear(); state.multiSelect = false; updateBatchBar(); renderGallery(); };
  $("btnBatchTag").onclick = async () => {
    const t = prompt("输入要批量添加的标签（逗号分隔）：");
    if (!t) return;
    await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: [...state.selectedIds], action: "add_tags", tags: t.split(/[,，\s]+/).filter(Boolean) }) });
    loadGallery();
  };
  $("btnBatchFav").onclick = async () => { await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: [...state.selectedIds], action: "set_favorite", value: true }) }); loadGallery(); };
  $("btnBatchR18").onclick = async () => { await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: [...state.selectedIds], action: "set_r18", value: true }) }); loadGallery(); };
  $("btnBatchTrash").onclick = async () => { await api("/api/items/batch", { method: "POST", body: JSON.stringify({ item_ids: [...state.selectedIds], action: "trash" }) }); state.selectedIds.clear(); updateBatchBar(); loadGallery(); };

  $("btnImportFolder").onclick = async () => {
    await api("/api/pick/folder", { method: "POST", body: JSON.stringify({}) }).catch(() => null);
    loadGallery();
  };
  $("btnImportFiles").onclick = async () => {
    await api("/api/pick/files", { method: "POST", body: JSON.stringify({}) }).catch(() => null);
    loadGallery();
  };
  $("btnStartTag").onclick = async () => {
    await api("/api/tag/start", { method: "POST", body: JSON.stringify({}) });
    if (!state.tagPollTimer) state.tagPollTimer = setInterval(pollTagProgress, 600);
    pollTagProgress();
  };
  $("btnStopTag").onclick = async () => { await api("/api/tag/cancel", { method: "POST" }); };

  // Lightbox controls
  $("lbClose").onclick = () => { $("lbVideo").pause(); $("lightbox").classList.add("hidden"); };
  $("lbPrev").onclick = () => openLightbox((state.lbIndex - 1 + state.items.length) % state.items.length);
  $("lbNext").onclick = () => openLightbox((state.lbIndex + 1) % state.items.length);
  $("lbZoomReset").onclick = () => { state.lbZoom = 1; applyLbTransform(); };
  $("lbStage").addEventListener("wheel", (e) => {
    if ($("lightbox").classList.contains("hidden")) return;
    e.preventDefault();
    state.lbZoom = Math.max(0.4, Math.min(4.0, state.lbZoom + (e.deltaY < 0 ? 0.15 : -0.15)));
    applyLbTransform();
  });
  $("lbTranslate").onclick = () => runTranslate(false);
  $("lbRetranslate").onclick = () => runTranslate(true);
  $("lbToggleBubbles").onclick = () => {
    state.lbBubblesVisible = !state.lbBubblesVisible;
    $("lbBubbles").classList.toggle("hidden", !state.lbBubblesVisible);
    $("lbToggleBubbles").textContent = state.lbBubblesVisible ? "👁️ 隐藏译文" : "👁️ 显示译文";
  };
  $("lbDepth3d").onclick = toggleDepth3d;
  $("lbFavBtn").onclick = async () => {
    const it = state.items[state.lbIndex];
    const r = await api(`/api/items/${encodeURIComponent(it.item_id)}/update`, { method: "POST", body: JSON.stringify({ favorite: !it.favorite }) });
    state.items[state.lbIndex] = r.item;
    $("lbFavBtn").textContent = r.item.favorite ? "⭐ 已收藏" : "☆ 收藏";
  };
  $("lbR18Btn").onclick = async () => {
    const it = state.items[state.lbIndex];
    const r = await api(`/api/items/${encodeURIComponent(it.item_id)}/update`, { method: "POST", body: JSON.stringify({ is_r18: !it.is_r18 }) });
    state.items[state.lbIndex] = r.item;
    $("lbR18Btn").textContent = r.item.is_r18 ? "🔞 R18 (是)" : "🔞 设为 R18";
  };
  $("lbAddTagBtn").onclick = async () => {
    const it = state.items[state.lbIndex];
    const val = $("lbAddTagInput").value.trim();
    if (!val) return;
    const next = [...(it.tags || []), val];
    const r = await api(`/api/items/${encodeURIComponent(it.item_id)}/update`, { method: "POST", body: JSON.stringify({ tags: next }) });
    state.items[state.lbIndex] = r.item;
    $("lbAddTagInput").value = "";
    renderLbTags(r.item);
  };
  document.addEventListener("keydown", (e) => {
    if ($("lightbox").classList.contains("hidden")) return;
    if (e.key === "Escape") $("lbClose").click();
    else if (e.key === "ArrowLeft") $("lbPrev").click();
    else if (e.key === "ArrowRight") $("lbNext").click();
  });

  // Boot
  (async () => {
    const s = await fetch("/api/settings").then((r) => r.json()).catch(() => ({ theme: "dark" }));
    applyTheme(s.theme || "dark");
    await checkDisclaimerAndLock();
    loadGallery();
  })();
})();
