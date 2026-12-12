const state = {
  tags: [],
  albums: [],
  selected: new Set(),
  r18: 'all',
  fav: 'all',
  mediaType: 'all',
  album: '',
  q: '',
  page: 1,
  pageSize: 60,
  total: 0,
  loading: false,
  current: null,
  pollTimer: null,
};

const $ = (selector) => document.querySelector(selector);

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (char) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  }[char]));
}

async function api(path, options = {}) {
  const response = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
  });
  if (!response.ok) {
    const text = await response.text();
    let message = text;
    try {
      const data = JSON.parse(text);
      message = data.detail || text;
    } catch (_) { /* keep text */ }
    throw new Error(message || `HTTP ${response.status}`);
  }
  return response.json();
}

function setStatus(text) {
  $('#scan-status').textContent = text;
}

async function loadTags() {
  const [tags, albums] = await Promise.all([api('/api/tags'), api('/api/albums')]);
  state.tags = tags;
  state.albums = albums;
  renderAlbumFilter();
  renderTagList();
  renderActiveTags();
}

function renderAlbumFilter() {
  const select = $('#album-filter');
  if (!select) return;
  const current = state.album;
  select.innerHTML = '<option value="">全部收藏夹</option>' +
    state.albums.map((a) =>
      `<option value="${escapeHtml(a.name)}">${escapeHtml(a.name)} (${a.count})</option>`
    ).join('');
  select.value = current;
}

function renderTagList() {
  $('#tag-list').innerHTML = state.tags.map((tag) => `
    <button class="tag-chip ${state.selected.has(tag.id) ? 'active' : ''}"
            data-tag="${tag.id}" style="--tag-color:${tag.color}">
      <span>${escapeHtml(tag.name_zh)}</span>
      <span class="tag-count">${tag.count}</span>
    </button>`).join('');
}

function renderActiveTags() {
  const wrap = $('#active-tags');
  if (!state.selected.size) {
    wrap.innerHTML = '';
    return;
  }
  wrap.innerHTML = [...state.selected].map((id) => {
    const tag = state.tags.find((item) => item.id === id);
    return tag
      ? `<span class="mini-tag" style="--tag-color:${tag.color}">${escapeHtml(tag.name_zh)}</span>`
      : '';
  }).join('');
}

async function loadImages(reset = false) {
  if (state.loading) return;
  state.loading = true;
  if (reset) {
    state.page = 1;
    $('#gallery').innerHTML = '';
  }
  const params = new URLSearchParams({
    r18: state.r18,
    fav: state.fav,
    media_type: state.mediaType,
    album: state.album,
    q: state.q,
    page: String(state.page),
    page_size: String(state.pageSize),
  });
  if (state.selected.size) params.set('tags', [...state.selected].join(','));
  try {
    const data = await api('/api/images?' + params.toString());
    state.total = data.total;
    appendCards(data.items);
    $('#result-meta').textContent = `${data.total} 张图片`;
    $('#empty').hidden = data.total !== 0 || state.page > 1;
    $('#load-more').hidden = state.page * state.pageSize >= data.total;
  } catch (error) {
    setStatus('加载失败：' + error.message);
  } finally {
    state.loading = false;
  }
}

function appendCards(items) {
  const gallery = $('#gallery');
  const fragment = document.createDocumentFragment();
  for (const item of items) {
    const card = document.createElement('article');
    card.className = 'card';
    card.dataset.id = item.id;
    const tags = item.tags.slice(0, 4).map((tag) =>
      `<span class="mini-tag" style="--tag-color:${tag.color}">${escapeHtml(tag.name_zh)}</span>`
    ).join('');
    const videoBadge = item.media_type === 'video'
      ? '<span class="video-corner">▶ 视频</span>'
      : '';
    const favBadge = item.favorite
      ? '<span class="fav-corner">★</span>'
      : '';
    card.innerHTML = `
      <div class="thumb">
        <img loading="lazy" src="${item.thumb_url}" alt="">
        ${videoBadge}
        ${favBadge}
        <span class="r18-corner ${item.is_r18 ? 'on' : ''}">R18</span>
      </div>
      <div class="card-info">
        <div class="mini-tags">${tags || '<span class="muted">无标签</span>'}</div>
      </div>`;
    fragment.appendChild(card);
  }
  gallery.appendChild(fragment);
}

function formatDuration(seconds) {
  const total = Math.max(0, Math.round(Number(seconds) || 0));
  const minutes = Math.floor(total / 60);
  return `${minutes}:${String(total % 60).padStart(2, '0')}`;
}

function renderModal(item) {
  state.current = item;
  const isVideo = item.media_type === 'video';
  const image = $('#modal-img');
  const video = $('#modal-video');
  if (isVideo) {
    image.hidden = true;
    image.removeAttribute('src');
    video.hidden = false;
    video.src = item.file_url;
    video.load();
  } else {
    video.pause();
    video.hidden = true;
    video.removeAttribute('src');
    video.load();
    image.hidden = false;
    image.src = item.file_url;
  }
  $('#modal-name').textContent = item.filename;

  const badge = $('#modal-r18');
  badge.textContent = item.is_r18 ? 'R18' : '非 R18';
  badge.classList.toggle('on', !!item.is_r18);

  const metaParts = [
    isVideo ? '视频' : '图片',
    `${item.width}×${item.height}`,
    `${(item.bytes / 1024 / 1024).toFixed(1)} MB`,
    `打标状态：${item.tag_status}`,
  ];
  if (isVideo) {
    if (item.duration) metaParts.push(`时长 ${formatDuration(item.duration)}`);
    if (item.frame_samples) metaParts.push(`抽帧 ${item.frame_samples}`);
  }
  if (item.r18_source) metaParts.push(`判定来源：${item.r18_source}`);
  $('#modal-meta').textContent = metaParts.join(' · ');

  $('#modal-tags').innerHTML = item.tags.length
    ? item.tags.map((tag) => `
        <span class="modal-tag" style="--tag-color:${tag.color}">
          ${escapeHtml(tag.name_zh)}
          <em>${tag.source === 'manual' ? '手动' : Math.round((tag.confidence || 0) * 100) + '%'}</em>
          <button data-remove="${tag.id}" title="删除标签">×</button>
        </span>`).join('')
    : '<span class="muted">暂无标签</span>';

  const present = new Set(item.tags.map((tag) => tag.id));
  $('#add-tag-select').innerHTML = '<option value="">选择标签…</option>' +
    state.tags.filter((tag) => !present.has(tag.id))
      .map((tag) => `<option value="${tag.id}">${escapeHtml(tag.name_zh)} · ${escapeHtml(tag.category)}</option>`)
      .join('');

  $('#r18-toggle').checked = !!item.is_r18;
  $('#fav-toggle').checked = !!item.favorite;

  const albums = item.albums || [];
  $('#modal-albums').innerHTML = albums.length
    ? albums.map((name) => `
        <span class="modal-tag album-pill">
          ${escapeHtml(name)}
          <button data-remove-album="${escapeHtml(name)}" title="移出收藏夹">×</button>
        </span>`).join('')
    : '<span class="muted">未加入收藏夹</span>';
  $('#add-album-input').value = '';
}

async function openModal(id) {
  try {
    const item = await api('/api/images/' + encodeURIComponent(id));
    renderModal(item);
    $('#modal').hidden = false;
  } catch (error) {
    setStatus('打开图片失败：' + error.message);
  }
}

function closeModal() {
  const video = $('#modal-video');
  video.pause();
  video.removeAttribute('src');
  video.load();
  $('#modal').hidden = true;
  state.current = null;
}

async function refreshCurrentAndList() {
  if (!state.current) return;
  const item = await api('/api/images/' + encodeURIComponent(state.current.id));
  renderModal(item);
  await loadTags();
  await loadImages(true);
}

async function pollScan() {
  clearTimeout(state.pollTimer);
  try {
    const status = await api('/api/scan/status');
    updateScanStatus(status);
    if (status.running) {
      state.pollTimer = setTimeout(pollScan, 1200);
    } else if (status.phase === 'done') {
      await loadTags();
      await loadImages(true);
    }
  } catch (error) {
    setStatus('状态查询失败：' + error.message);
  }
}

function updateScanStatus(status) {
  const labels = {
    idle: '就绪',
    scanning: '扫描中',
    importing: '导入中',
    tagging: '打标中',
    done: '完成',
    error: '出错',
  };
  const phase = labels[status.phase] || status.phase;
  const current = status.current ? ` · ${status.current}` : '';
  setStatus(`${phase}${current}${status.error ? ' · ' + status.error : ''}`);
  $('#scan-counts').textContent = status.total
    ? `${status.processed}/${status.total} · 已打标 ${status.tagged} · 跳过 ${status.skipped} · 错误 ${status.errors}`
    : '';
}

function bindEvents() {
  $('#tag-list').addEventListener('click', (event) => {
    const chip = event.target.closest('.tag-chip');
    if (!chip) return;
    const id = chip.dataset.tag;
    if (state.selected.has(id)) state.selected.delete(id);
    else state.selected.add(id);
    renderTagList();
    renderActiveTags();
    loadImages(true);
  });

  $('#clear-tags').addEventListener('click', () => {
    state.selected.clear();
    renderTagList();
    renderActiveTags();
    loadImages(true);
  });

  let searchTimer = null;
  $('#search').addEventListener('input', (event) => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => {
      state.q = event.target.value.trim();
      loadImages(true);
    }, 300);
  });

  $('#r18-filter').addEventListener('change', (event) => {
    state.r18 = event.target.value;
    loadImages(true);
  });

  $('#media-type-filter').addEventListener('change', (event) => {
    state.mediaType = event.target.value;
    loadImages(true);
  });

  $('#fav-filter').addEventListener('change', (event) => {
    state.fav = event.target.value;
    loadImages(true);
  });

  $('#album-filter').addEventListener('change', (event) => {
    state.album = event.target.value;
    loadImages(true);
  });

  $('#refresh-btn').addEventListener('click', () => {
    loadTags();
    loadImages(true);
  });

  $('#load-more').addEventListener('click', () => {
    state.page += 1;
    loadImages(false);
  });

  $('#scan-btn').addEventListener('click', async () => {
    const full = confirm('开始扫描并打标？\n\n确定 = 全量（约 1,044 个视频/图片，可能较久）\n取消 = 先跑 20 个试用');
    const url = full ? '/api/scan' : '/api/scan?limit=100';
    try {
      const result = await api(url, { method: 'POST' });
      updateScanStatus(result);
      pollScan();
    } catch (error) {
      setStatus('启动失败：' + error.message);
    }
  });

  $('#gallery').addEventListener('click', (event) => {
    const card = event.target.closest('.card');
    if (card) openModal(card.dataset.id);
  });

  $('#modal-close').addEventListener('click', closeModal);
  $('#modal').addEventListener('click', (event) => {
    if (event.target.matches('[data-close]')) closeModal();
  });
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && !$('#modal').hidden) closeModal();
  });

  $('#modal-tags').addEventListener('click', async (event) => {
    const button = event.target.closest('[data-remove]');
    if (!button || !state.current) return;
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/tags/${encodeURIComponent(button.dataset.remove)}`, { method: 'DELETE' });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('删除标签失败：' + error.message);
    }
  });

  $('#add-tag-btn').addEventListener('click', async () => {
    const tagId = $('#add-tag-select').value;
    if (!tagId || !state.current) return;
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/tags`, {
        method: 'POST',
        body: JSON.stringify({ tag_id: tagId }),
      });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('添加标签失败：' + error.message);
    }
  });

  $('#r18-toggle').addEventListener('change', async (event) => {
    if (!state.current) return;
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/r18`, {
        method: 'POST',
        body: JSON.stringify({ is_r18: event.target.checked }),
      });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('修改 R18 失败：' + error.message);
    }
  });

  $('#fav-toggle').addEventListener('change', async (event) => {
    if (!state.current) return;
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/favorite`, {
        method: 'POST',
        body: JSON.stringify({ favorite: event.target.checked }),
      });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('修改收藏失败：' + error.message);
    }
  });

  $('#add-album-btn').addEventListener('click', async () => {
    const name = $('#add-album-input').value.trim();
    if (!name || !state.current) return;
    const next = [...new Set([...(state.current.albums || []), name])];
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/albums`, {
        method: 'POST',
        body: JSON.stringify({ albums: next }),
      });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('加入收藏夹失败：' + error.message);
    }
  });

  $('#modal-albums').addEventListener('click', async (event) => {
    const button = event.target.closest('[data-remove-album]');
    if (!button || !state.current) return;
    const target = button.dataset.removeAlbum;
    const next = (state.current.albums || []).filter((a) => a !== target);
    try {
      await api(`/api/images/${encodeURIComponent(state.current.id)}/albums`, {
        method: 'POST',
        body: JSON.stringify({ albums: next }),
      });
      await refreshCurrentAndList();
    } catch (error) {
      setStatus('移出收藏夹失败：' + error.message);
    }
  });
}

async function init() {
  bindEvents();
  try {
    await loadTags();
    await loadImages(true);
  } catch (error) {
    setStatus('初始化失败：' + error.message);
  }
  pollScan();
}

init();
