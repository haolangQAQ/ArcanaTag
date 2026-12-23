(() => {
  "use strict";

  const $ = (id) => document.getElementById(id);
  const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

  const startupSeen = new Set();
  function startupStage(stage) {
    if (startupSeen.has(stage)) return;
    startupSeen.add(stage);
    fetch(`/api/startup/stage/${stage}`, { method: "POST", keepalive: true }).catch(() => {});
  }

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
    galleryAbort: null,
    galleryQuery: null,
    usbStop: null,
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
    return !lock.locked && disc.accepted;
  }

  function showLockModal() {
    $("lockError").textContent = "";
    $("lockPinInput").value = "";
    $("lockModal").classList.remove("hidden");
    $("lockPinInput").focus();
  }

  // ---- Gallery ----
  async function loadGallery(pageOffset) {
    const paging = typeof pageOffset === "number";
    const offset = paging ? pageOffset : 0;
    const parseList = (v) => v.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean);
    const body = paging && state.galleryQuery ? { ...state.galleryQuery, offset } : {
      view: state.tab === "favorites" ? "favorites" : state.view,
      album_id: state.albumId,
      smart_album_id: state.smartAlbumId,
      search: $("searchInput").value.trim(),
      semantic_query: $("chkSemantic").checked ? $("searchInput").value.trim() : "",
      include_tags: parseList($("boolAnd").value),
      any_tags: parseList($("boolOr").value),
      exclude_tags: parseList($("boolNot").value),
      media_type: state.mediaType,
      r18_filter: state.r18Filter,
      tag_status: state.tagStatus,
      sort: $("sortSelect").value,
      offset,
      limit: 60,
      shuffle_seed: Date.now() % 2147483647,
    };
    state.galleryAbort?.abort();
    const request = new AbortController();
    state.galleryAbort = request;
    state.galleryQuery = body;
    try {
      const data = await api("/api/gallery/query", { method: "POST", body: JSON.stringify(body), signal: request.signal });
      if (state.galleryAbort !== request) return;
      state.items = data.items || [];
      const total = data.total ?? state.items.length;
      const counts = data.matches;
      const detail = body.search && counts
        ? ` · 精确 ${counts.exact} · 细类 ${counts.narrower} · 语义 ${counts.semantic}`
        : "";
      const missing = body.semantic_query && data.missing_embeddings ? ` · 缺向量 ${data.missing_embeddings}` : "";
      $("galleryCount").textContent = `${total} 项${detail}${missing}`;
      $("galleryPageRange").textContent = state.items.length ? `${offset + 1}–${offset + state.items.length} / ${total}` : "";
      $("galleryPrev").disabled = offset === 0;
      $("galleryNext").disabled = data.next_offset == null;
      $("galleryPrev").onclick = () => loadGallery(Math.max(0, offset - body.limit));
      $("galleryNext").onclick = () => loadGallery(data.next_offset);
      renderGallery();
      startupStage("gallery_ready");
      const firstImage = $("galleryContainer").querySelector("img");
      if (firstImage?.complete && firstImage.naturalWidth) startupStage("first_thumbnail");
      else firstImage?.addEventListener("load", () => startupStage("first_thumbnail"), { once: true });
      if (offset > 0) $("mainScroll").scrollTop = 0;
    } catch (error) {
      if (!request.signal.aborted) $("galleryCount").textContent = error.message;
    }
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
      if (it.rating_review) badges.push(`<span class="badge">待复核</span>`);
      if (it.is_animated_gif) badges.push(`<span class="badge">GIF</span>`);
      else if (it.media_type === "video") badges.push(`<span class="badge">VIDEO</span>`);
      if (it.favorite) badges.push(`<span class="badge">⭐</span>`);
      const tagCount = (it.tags || []).length;
      return `
        <div class="media-card ${sel}" data-idx="${idx}" data-id="${esc(it.item_id)}">
          <img class="media-thumb" loading="${idx < 8 ? "eager" : "lazy"}" decoding="async" src="${esc(it.thumb_url || "/api/thumb/" + encodeURIComponent(it.item_id))}" alt="${esc(it.display_name)}" />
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

  async function editLightboxItem(changes) {
    const item = state.items[state.lbIndex];
    if (!item) return;
    try {
      const result = await api(`/api/items/${encodeURIComponent(item.item_id)}/update`, {
        method: "POST", body: JSON.stringify(changes),
      });
      const index = state.items.findIndex((row) => row.item_id === item.item_id);
      if (index < 0) return;
      state.items[index] = result.item;
      if (index === state.lbIndex) renderLbTags(result.item);
      renderGallery();
    } catch (error) {
      $("lbTranslateStatus").textContent = error.message;
    }
  }

  function renderLbTags(it) {
    const manual = it.manual_r18 != null;
    const grade = it.is_r18 ? "R18" : "全年龄";
    const suggestion = it.model_r18 == null ? "待复核" : (it.model_r18 ? "R18" : "全年龄");
    $("lbRating").textContent = manual ? `${grade} · 人工锁定` :
      (it.rating_review ? "待复核" : it.status === "done" ? grade : "待识别");
    $("lbR18Btn").textContent = it.is_r18 ? "标为全年龄" : "设为 R18";
    $("lbResetRating").textContent = `撤销人工分级 · 模型建议 ${suggestion}`;
    $("lbResetRating").classList.toggle("hidden", !manual);
    $("lbConfirmGeneral").classList.toggle("hidden", !it.rating_review || it.is_r18);
    const box = $("lbTags");
    const groups = it.tag_groups || { legacy: it.tags || [] };
    const sections = [
      ["appearance", "角色数量、外貌与服饰"],
      ["interaction", "XP 与玩法"],
      ["legacy", "其他标签"],
    ];
    const times = new Map();
    for (const hit of it.timed_tags || []) {
      if (!times.has(hit.id)) times.set(hit.id, hit.ms);
    }
    const positions = new Map((it.concepts || []).map((hit) => [hit.name, times.get(hit.id)]));
    box.replaceChildren();
    if (it.sampled_ms?.length) {
      const summary = document.createElement("p");
      summary.className = "small-note";
      summary.textContent = `已检查 ${it.sampled_ms.length} 个时间点 · 末次 ${(Math.max(...it.sampled_ms) / 1000).toFixed(1)} 秒`;
      box.append(summary);
    }
    if (it.media_type === "video") {
      if (Number.isFinite(it.semantic_match_ms)) {
        const match = document.createElement("button");
        match.className = "tag-pill";
        match.textContent = "搜索命中 · " + (it.semantic_match_ms / 1000).toFixed(1) + " 秒";
        match.onclick = () => { $("lbVideo").currentTime = it.semantic_match_ms / 1000; };
        box.append(match);
      }
      const names = new Map([
        ["no_humans", "无人物"], ["solo", "单人"], ["e621_duo", "双人"],
        ["e621_trio", "三人"], ["multiple", "多人"], ["e621_group", "多人同框"],
      ]);
      const changes = document.createElement("div");
      changes.className = "tag-cloud";
      let previous;
      for (const hit of it.timed_tags || []) {
        if (!names.has(hit.id) || previous === hit.id || !Number.isFinite(hit.ms)) continue;
        previous = hit.id;
        const jump = document.createElement("button");
        jump.className = "tag-pill";
        jump.textContent = names.get(hit.id) + " · " + (hit.ms / 1000).toFixed(1) + "s";
        jump.onclick = () => { $("lbVideo").currentTime = hit.ms / 1000; };
        changes.append(jump);
      }
      if (changes.childElementCount > 1) box.append(changes);
    }
    for (const [key, label] of sections) {
      const tags = groups[key] || [];
      if (!tags.length) continue;
      const section = document.createElement("section");
      section.className = "field";
      const title = document.createElement("label");
      title.textContent = `${label} · ${tags.length}`;
      const cloud = document.createElement("div");
      cloud.className = "tag-cloud";
      for (const tag of tags) {
        const pill = document.createElement("span");
        pill.className = "tag-pill";
        pill.append(tag);
        const ms = positions.get(tag);
        if (it.media_type === "video" && Number.isFinite(ms)) {
          const jump = document.createElement("button");
          jump.textContent = `${(ms / 1000).toFixed(1)}s`;
          jump.title = "跳转到首次识别位置";
          jump.onclick = () => { $("lbVideo").currentTime = ms / 1000; };
          pill.append(jump);
        }
        const remove = document.createElement("button");
        remove.textContent = "×";
        remove.title = `移除并屏蔽此作品的“${tag}”`;
        remove.onclick = () => editLightboxItem({ suppress_tag: tag });
        pill.append(remove);
        cloud.append(pill);
      }
      section.append(title, cloud);
      box.append(section);
    }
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
    const renderGroups = (groups, exactGroups) => groups.length ? groups.map((g, gi) => `
      <div class="panel-card" id="dedupGrp${gi}">
        <div class="panel-title"><span>${esc(g.label)} (${g.similarity}%)</span>
          ${exactGroups ? `<button class="btn btn-danger btn-sm" data-exact-group="${gi}">复核并移入回收站</button>` : '<span class="small-note">仅供比对</span>'}
        </div>
        <div class="gallery-grid">${g.items.map((it) => `
          <div class="media-card">
            <img class="media-thumb" src="/api/thumb/${esc(it.item_id)}" alt="" />
            <div class="media-badges"><span class="badge">${exactGroups ? (it.item_id === g.recommended_keep_id ? "推荐保留" : "重复项") : "相似项"}</span></div>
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
          ${renderGroups(exact, true)}
          <h4>视觉近似（已过滤纯色/低方差 pHash 误判）</h4>
          ${renderGroups(near, false)}
        </div>
        <div class="dedup-slider-rail"><input id="dedupJump" type="range" class="dedup-slider" min="0" max="100" value="0" title="快速翻页滑块" /></div>
      </div>`;

    $("btnBackfillPx").onclick = async () => { await api("/api/dedup/backfill", { method: "POST" }); alert("已启动后台像素哈希回填！"); };
    $("dedupJump").oninput = (ev) => {
      const sc = $("mainScroll");
      sc.scrollTop = (Number(ev.target.value) / 100) * (sc.scrollHeight - sc.clientHeight);
    };
    el.querySelectorAll("[data-exact-group]").forEach((button) => {
      button.onclick = async () => {
        const group = exact[Number(button.dataset.exactGroup)];
        const keep = group.items.find((item) => item.item_id === group.recommended_keep_id);
        const protectedIds = new Set(exact.map((entry) => entry.recommended_keep_id));
        const removeIds = group.items.map((item) => item.item_id).filter((id) => !protectedIds.has(id));
        if (!removeIds.length) {
          alert("本组成员仍是其他分组的保留项。");
          return;
        }
        if (!confirm(`保留「${keep.display_name}」，重新验证 ${removeIds.length} 项后移入回收站？`)) return;
        button.disabled = true;
        try {
          const result = await api("/api/dedup/cleanup", {
            method: "POST",
            body: JSON.stringify({ keep_id: keep.item_id, remove_ids: removeIds, kind: group.kind }),
          });
          if (result.skipped) alert(`已处理 ${result.moved} 项，有 ${result.skipped} 项证据变化或无法读取。`);
          await loadDedupView();
        } catch (error) {
          alert(error.message);
        } finally {
          button.disabled = false;
        }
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
    const el = $("viewSync");
    el.innerHTML = `
      <div class="panel-card">
        <div class="panel-title"><span>📱 USB 零流量手机同步 (.ptvault)</span><button id="btnRefreshUsb" class="btn btn-sm">刷新设备</button></div>
        <div class="field"><label for="adbPath">ADB 路径</label>
          <select id="adbPath" class="select" disabled><option value="">自动选择</option></select>
        </div>
        <div class="field"><label for="usbSelect">已连接 ADB 设备</label>
          <select id="usbSelect" class="select" disabled></select>
          <div id="usbDeviceStatus" class="small-note" role="status"></div>
        </div>
        <div class="field"><label>保险箱密码（与手机端一致）</label><input id="syncPwd" type="password" class="input" placeholder="输入 .ptvault 加密密码..." /></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <button id="btnPullPhone" class="btn btn-sm" disabled>⬇️ 从手机常用目录拉取媒体</button>
          <button id="btnPushPhone" class="btn btn-primary btn-sm" disabled>⬆️ 打包并推送 .ptvault 到手机</button>
        </div>
        <div id="syncLog" class="small-note" style="margin-top:10px" role="status"></div>
      </div>`;
    const adbPath = $("adbPath");
    const select = $("usbSelect");
    const status = $("usbDeviceStatus");
    const refresh = $("btnRefreshUsb");
    const pull = $("btnPullPhone");
    const push = $("btnPushPhone");
    const password = $("syncPwd");
    const log = $("syncLog");
    let devices = [];
    let busy = false;

    function updateControls() {
      const device = devices.find((entry) => entry.serial === select.value);
      status.textContent = device?.status_zh ||
        (devices.length ? "" : "未检测到 USB 调试设备。请解锁手机、开启 USB 调试，并使用可传输数据的线缆。");
      adbPath.disabled = busy || adbPath.options.length <= 1;
      select.disabled = busy || !devices.length;
      refresh.disabled = busy;
      pull.disabled = busy || !device?.ready;
      push.disabled = busy || !device?.ready;
    }

    let closed = false;
    let usbRequest = null;
    let usbTimer = null;
    let selectedSerial = "";
    let lastStatusError = "";
    function scheduleUsb() {
      clearTimeout(usbTimer);
      if (!closed) usbTimer = setTimeout(refreshUsb, 2500);
    }
    async function refreshUsb() {
      if (closed) return;
      if (busy || usbRequest || document.hidden) {
        scheduleUsb();
        return;
      }
      const controller = new AbortController();
      usbRequest = controller;
      try {
        const response = await api("/api/usb/devices", { signal: controller.signal });
        if (closed || controller.signal.aborted) return;
        devices = response.devices || [];
        const current = select.value || selectedSerial;
        select.replaceChildren(...devices.map((device) =>
          new Option(`${device.model || device.serial} · ${device.state}`, device.serial)));
        select.value = devices.find((entry) => entry.serial === current)?.serial ||
          (current ? "" : (devices.find((entry) => entry.ready)?.serial || devices[0]?.serial || ""));
        if (select.value) selectedSerial = select.value;
        lastStatusError = "";
      } catch (error) {
        if (closed || controller.signal.aborted) return;
        devices = [];
        select.replaceChildren();
        lastStatusError = error.message;
      } finally {
        usbRequest = null;
        if (!closed) {
          updateControls();
          if (lastStatusError) status.textContent = lastStatusError;
          scheduleUsb();
        }
      }
    }
    async function refreshPaths() {
      try {
        const result = await api("/api/usb/paths");
        if (closed) return;
        const choices = result.paths.map((row) => {
          const option = new Option([row.source, row.message, row.path].join(" · "), row.path);
          option.disabled = !row.valid;
          return option;
        });
        adbPath.replaceChildren(new Option("自动选择", ""), ...choices);
        adbPath.value = result.selected || "";
        adbPath.disabled = busy || choices.length === 0;
      } catch (error) {
        if (!closed) log.textContent = error.message;
      }
    }
    adbPath.onchange = async () => {
      busy = true;
      usbRequest?.abort();
      updateControls();
      try {
        await api("/api/usb/paths?choice=" + encodeURIComponent(adbPath.value), { method: "POST" });
        devices = [];
        select.replaceChildren();
        selectedSerial = "";
        log.textContent = "";
      } catch (error) {
        log.textContent = error.message;
        await refreshPaths();
      } finally {
        busy = false;
        if (!closed) {
          updateControls();
          await refreshUsb();
        }
      }
    };
    refresh.onclick = () => { refreshPaths(); refreshUsb(); };
    state.usbStop = () => {
      closed = true;
      usbRequest?.abort();
      clearTimeout(usbTimer);
    };
    select.onchange = () => { selectedSerial = select.value; updateControls(); };
    pull.onclick = async () => {
      busy = true;
      updateControls();
      log.textContent = "正在清点手机常用目录…";
      try {
        const job = await api("/api/usb/pull", {
          method: "POST",
          body: JSON.stringify({ serial: select.value, common_folders: true }),
        });
        if (!job.started) throw new Error("未能启动拉取任务。");
        while (true) {
          const progress = await api("/api/usb/pull/status");
          if (progress.error) throw new Error(progress.error);
          if (!progress.running) {
            if (progress.cancelled) {
              log.textContent = "拉取已取消";
            } else if (!progress.total) {
              log.textContent = progress.stage || "未找到可拉取媒体";
            } else {
              log.textContent = `拉取完成，新增 ${progress.added} 项，复用 ${progress.reused} 项`;
            }
            break;
          }
          log.textContent = progress.total > 0 ? `${progress.stage} ${progress.done}/${progress.total}` : progress.stage;
          await new Promise((resolve) => setTimeout(resolve, 500));
        }
      } catch (e) {
        log.textContent = e.message;
      } finally {
        busy = false;
        updateControls();
      }
    };
    push.onclick = async () => {
      busy = true;
      updateControls();
      log.textContent = "正在打包并推送…";
      try {
        const r = await api("/api/sync/usb", {
          method: "POST",
          body: JSON.stringify({ serial: select.value, password: password.value, only_done: true }),
        });
        log.textContent = `推送完成：${r.count} 项 → ${r.remote_path}`;
      } catch (e) {
        log.textContent = e.message;
      } finally {
        busy = false;
        updateControls();
      }
    };
    await Promise.all([refreshPaths(), refreshUsb()]);
  }

  // ---- Settings & About ----
  async function loadSettingsView() {
    const [s, presetsRes, env, cache, localAliases] = await Promise.all([
      api("/api/settings"),
      api("/api/translate/presets"),
      api("/api/env"),
      api("/api/translate/cache"),
      api("/api/tags/aliases"),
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
        <div class="panel-title"><span>本地搜索别名</span></div>
        <div class="grid-2">
          <div class="field"><label for="localName">常用叫法</label><input id="localName" class="input" /></div>
          <div class="field"><label for="localTarget">内置标签名或英文 ID</label><input id="localTarget" class="input" /></div>
        </div>
        <button class="btn btn-primary btn-sm" id="saveAlias">保存别名</button>
        <button class="btn btn-sm" id="exportAliases">导出 JSON</button>
        <span class="small-note" id="aliasFeedback" role="status"></span>
        <div class="tag-cloud" id="aliasEntries"></div>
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
        <div class="panel-title"><span>ℹ️ 关于 ArcanaTag 桌面端 v1.1</span></div>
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

    let dictionary = localAliases;
    let editing = false;
    function renderAliases() {
      const entries = $("aliasEntries");
      entries.replaceChildren();
      $("exportAliases").disabled = Object.keys(dictionary.aliases).length === 0;
      for (const [alias, target] of Object.entries(dictionary.aliases)) {
        const undo = document.createElement("button");
        undo.className = "tag-pill";
        undo.textContent = alias + " → " + target + "　撤销";
        undo.onclick = () => saveAlias(alias, null);
        entries.append(undo);
      }
    }
    async function saveAlias(alias, target) {
      if (editing) return;
      editing = true;
      try {
        dictionary = await api("/api/tags/aliases", { method: "POST", body: JSON.stringify({ alias, target }) });
        renderAliases();
        $("localName").value = "";
        $("localTarget").value = "";
        $("aliasFeedback").textContent = target === null ? "已撤销" : "已保存";
      } catch (error) {
        $("aliasFeedback").textContent = error.message;
      } finally {
        editing = false;
      }
    }
    $("saveAlias").onclick = () => saveAlias($("localName").value, $("localTarget").value);
    $("exportAliases").onclick = () => {
      const link = document.createElement("a");
      link.href = URL.createObjectURL(new Blob([JSON.stringify(dictionary, null, 2)], { type: "application/json" }));
      link.download = "ArcanaTag-aliases.json";
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 30000);
    };
    renderAliases();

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
    state.usbStop?.();
    state.usbStop = null;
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
  $("lbR18Btn").onclick = () => editLightboxItem({ is_r18: !state.items[state.lbIndex].is_r18 });
  $("lbResetRating").onclick = () => editLightboxItem({ reset_rating: true });
  $("lbConfirmGeneral").onclick = () => editLightboxItem({ is_r18: false });
  $("lbAddTagBtn").onclick = async () => {
    const it = state.items[state.lbIndex];
    const val = $("lbAddTagInput").value.trim();
    if (!val || !it) return;
    await editLightboxItem({ tags: [...(it.tags || []), val] });
    $("lbAddTagInput").value = "";
  };
  document.addEventListener("keydown", (e) => {
    if ($("lightbox").classList.contains("hidden")) return;
    if (e.key === "Escape") $("lbClose").click();
    else if (e.key === "ArrowLeft") $("lbPrev").click();
    else if (e.key === "ArrowRight") $("lbNext").click();
  });

  // Boot
  (async () => {
    requestAnimationFrame(() => startupStage("first_paint"));
    try {
      const [settings, canBrowse] = await Promise.all([
        fetch("/api/settings").then((r) => r.json()).catch(() => ({ theme: "dark" })),
        checkDisclaimerAndLock(),
      ]);
      applyTheme(settings.theme || "dark");
      startupStage("unlock_ready");
      if (canBrowse) await loadGallery();
    } catch (error) {
      $("galleryCount").textContent = error.message;
    }
  })();
})();
