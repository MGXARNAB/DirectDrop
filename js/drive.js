const KIND_ICON = {
  folder: 'folder',
  video: 'movie',
  audio: 'audiotrack',
  image: 'image',
  archive: 'archive',
  doc: 'description',
  file: 'attach_file',
};

const SORT_LABELS = { name: 'Name', size: 'Size', mtime: 'Recent' };
const SORT_ORDER = ['name', 'mtime', 'size'];

function formatDateShort(ms) {
  if (!ms) return '';
  try {
    return new Date(ms).toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  } catch {
    return '';
  }
}

export function initDriveModule({
  env, els, makeIcon, setDialog, showSnackbar, formatBytes, loadQrMod, onNavigateDrive,
}) {
  let currentPath = '';
  let currentEntries = [];
  let currentRoots = [];
  let isHost = Boolean(env?.lanServer?.isHost);
  let readOnly = Boolean(env?.lanServer?.driveReadOnly);
  let selectedPaths = new Set();
  let activeFilter = 'all';
  let activeSort = 'name';
  let lastEtag = '';
  let searchTimer = null;
  let mediaItems = [];
  let mediaIndex = -1;

  function getVisibleEntries() {
    let list = currentEntries;
    if (activeFilter !== 'all') {
      list = list.filter((e) => {
        if (e.kind === 'folder') return true;
        if (activeFilter === 'doc') return e.kind === 'doc' || e.kind === 'archive' || e.kind === 'file';
        return e.kind === activeFilter;
      });
    }
    const folders = list.filter((e) => e.kind === 'folder');
    const files = list.filter((e) => e.kind !== 'folder');
    const cmp = (a, b) => {
      if (activeSort === 'size') return (b.size - a.size) || a.name.localeCompare(b.name);
      if (activeSort === 'mtime') return (b.mtime - a.mtime) || a.name.localeCompare(b.name);
      return a.name.localeCompare(b.name);
    };
    folders.sort((a, b) => a.name.localeCompare(b.name));
    files.sort(cmp);
    return [...folders, ...files];
  }

  function updateToolbarState() {
    const hasRoots = currentRoots.length > 0;
    const selCount = selectedPaths.size;
    els.driveToolbar.classList.toggle('hidden', !hasRoots);
    els.driveControlsRow.classList.toggle('hidden', !hasRoots);
    els.driveUploadBtn.classList.toggle('hidden', readOnly);
    els.driveUploadFolderBtn.classList.toggle('hidden', readOnly);
    els.drivePasteBtn.classList.toggle('hidden', readOnly);
    els.driveDeleteSelBtn.classList.toggle('hidden', readOnly || selCount === 0);
    els.driveDeleteSelBtn.textContent = selCount > 0 ? `Delete (${selCount})` : 'Delete';
    els.driveZipBtnLabel.textContent = selCount > 0 ? `ZIP (${selCount})` : 'ZIP';
    if (els.driveSortLabel) els.driveSortLabel.textContent = SORT_LABELS[activeSort] || 'Name';

    const visible = getVisibleEntries();
    if (els.driveSelectAll) {
      els.driveSelectAll.checked = visible.length > 0 && visible.every((e) => selectedPaths.has(e.path));
      els.driveSelectAll.indeterminate = selCount > 0 && !els.driveSelectAll.checked;
    }
  }

  function renderHostControls() {
    if (!els.driveHostBar) return;
    els.driveHostBar.classList.toggle('hidden', !isHost);
    els.driveRootsStrip.replaceChildren();
    if (!isHost || currentRoots.length === 0) {
      els.driveRootsStrip.classList.add('hidden');
      return;
    }
    els.driveRootsStrip.classList.remove('hidden');
    for (const r of currentRoots) {
      const chip = document.createElement('span');
      chip.className = 'drive-root-chip';
      const lbl = document.createElement('span');
      lbl.textContent = `${r.name} (${r.count})`;
      const rmBtn = document.createElement('button');
      rmBtn.type = 'button';
      rmBtn.className = 'drive-root-chip__rm';
      rmBtn.setAttribute('aria-label', `Stop sharing ${r.name}`);
      rmBtn.appendChild(makeIcon('close'));
      rmBtn.addEventListener('click', async () => {
        try {
          const res = await fetch('/api/drive/roots', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ action: 'remove', name: r.name }),
          });
          if (!res.ok) throw new Error();
          if (currentPath === r.name || currentPath.startsWith(`${r.name}/`)) currentPath = '';
          lastEtag = '';
          await refresh(true);
          showSnackbar(`Removed ${r.name}`);
        } catch {
          showSnackbar('Could not remove shared folder');
        }
      });
      chip.append(lbl, rmBtn);
      els.driveRootsStrip.appendChild(chip);
    }
  }

  function renderBreadcrumbs() {
    els.driveBreadcrumbs.replaceChildren();
    if (currentRoots.length === 0) return;

    const addCrumb = (label, targetPath, active) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `drive-crumb${active ? ' is-active' : ''}`;
      btn.textContent = label;
      if (!active) {
        btn.addEventListener('click', () => {
          els.driveSearchInput.value = '';
          openPath(targetPath);
        });
      }
      els.driveBreadcrumbs.appendChild(btn);
    };

    const parts = currentPath ? currentPath.split('/').filter(Boolean) : [];
    if (currentRoots.length > 1) {
      addCrumb('Shared', '', parts.length === 0);
    }
    let acc = '';
    parts.forEach((seg, idx) => {
      if (els.driveBreadcrumbs.childElementCount > 0) {
        const sep = document.createElement('span');
        sep.className = 'drive-crumb-sep';
        sep.textContent = '/';
        els.driveBreadcrumbs.appendChild(sep);
      }
      acc = acc ? `${acc}/${seg}` : seg;
      addCrumb(seg, acc, idx === parts.length - 1);
    });
  }

  function buildFolderLink(vpath = currentPath) {
    const base = env?.lanServer?.lanUrl || location.origin;
    return vpath ? `${base}/#drive=${encodeURIComponent(vpath)}` : `${base}/#drive=`;
  }

  async function openFolderQrDialog() {
    const url = buildFolderLink(currentPath);
    els.folderQrTitle.textContent = currentPath ? currentPath.split('/').pop() : 'Shared files';
    els.folderQrUrl.textContent = url;
    setDialog(els.folderQrBackdrop, els.folderQrDialog, true, els.driveQrBtn);
    try {
      const { drawQrToCanvas } = await loadQrMod();
      drawQrToCanvas(els.folderQrCanvas, url, { size: 196 });
    } catch {}
  }

  function closeFolderQrDialog() {
    setDialog(els.folderQrBackdrop, els.folderQrDialog, false);
  }

  function closeMediaDialog() {
    els.mediaStage.replaceChildren();
    setDialog(els.mediaBackdrop, els.mediaDialog, false);
  }

  function showMediaAt(index) {
    if (index < 0 || index >= mediaItems.length) return;
    mediaIndex = index;
    const item = mediaItems[index];
    const streamUrl = `/api/drive/stream?path=${encodeURIComponent(item.path)}`;
    const dlUrl = `/api/drive/download?path=${encodeURIComponent(item.path)}`;

    els.mediaDialogTitle.textContent = item.name;
    els.mediaDownloadLink.href = dlUrl;
    els.mediaDownloadLink.download = item.name;
    els.mediaPrevBtn.disabled = index <= 0;
    els.mediaNextBtn.disabled = index >= mediaItems.length - 1;
    els.mediaCounter.textContent = mediaItems.length > 1 ? `${index + 1} / ${mediaItems.length}` : formatBytes(item.size);

    els.mediaStage.replaceChildren();
    if (item.kind === 'video') {
      const v = document.createElement('video');
      v.className = 'media-player';
      v.controls = true;
      v.playsInline = true;
      v.preload = 'metadata';
      v.src = streamUrl;
      els.mediaStage.appendChild(v);
    } else if (item.kind === 'audio') {
      const a = document.createElement('audio');
      a.className = 'media-audio';
      a.controls = true;
      a.preload = 'metadata';
      a.src = streamUrl;
      els.mediaStage.appendChild(a);
    } else {
      const img = document.createElement('img');
      img.className = 'media-image';
      img.alt = item.name;
      img.src = streamUrl;
      els.mediaStage.appendChild(img);
    }
  }

  function openMediaPreview(entry) {
    const visible = getVisibleEntries();
    mediaItems = visible.filter((e) => e.kind === 'video' || e.kind === 'audio' || e.kind === 'image');
    const idx = mediaItems.findIndex((e) => e.path === entry.path);
    if (idx < 0) return;
    showMediaAt(idx);
    setDialog(els.mediaBackdrop, els.mediaDialog, true);
  }

  function renderEntries() {
    els.driveList.replaceChildren();
    const hasRoots = currentRoots.length > 0;
    const query = els.driveSearchInput.value.trim();

    if (!hasRoots) {
      els.driveEmpty.classList.remove('hidden');
      els.driveList.classList.add('hidden');
      els.driveEmptyText.textContent = isHost
        ? 'Add a local folder path above or start with --share /path/to/folder.'
        : 'The host has not shared any folders yet.';
      return;
    }

    const visible = getVisibleEntries();
    if (visible.length === 0) {
      els.driveEmpty.classList.remove('hidden');
      els.driveList.classList.add('hidden');
      els.driveEmptyText.textContent = query
        ? `No files matching "${query}".`
        : (activeFilter !== 'all' ? 'No matching files in this folder.' : 'This folder is empty.');
      return;
    }

    els.driveEmpty.classList.add('hidden');
    els.driveList.classList.remove('hidden');

    for (const item of visible) {
      const row = document.createElement('div');
      row.className = 'drive-row';

      const cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.className = 'drive-row__check';
      cb.checked = selectedPaths.has(item.path);
      cb.setAttribute('aria-label', `Select ${item.name}`);
      cb.addEventListener('change', () => {
        if (cb.checked) selectedPaths.add(item.path);
        else selectedPaths.delete(item.path);
        updateToolbarState();
      });

      const mainBtn = document.createElement('button');
      mainBtn.type = 'button';
      mainBtn.className = 'drive-row__main';
      mainBtn.appendChild(makeIcon(KIND_ICON[item.kind] || 'attach_file', 'drive-row__icon'));

      const textWrap = document.createElement('span');
      textWrap.className = 'drive-row__text';
      const nameEl = document.createElement('span');
      nameEl.className = 'drive-row__name';
      nameEl.textContent = item.name;
      const metaEl = document.createElement('span');
      metaEl.className = 'drive-row__meta';
      if (item.kind === 'folder') {
        metaEl.textContent = 'Folder';
      } else {
        const parts = [formatBytes(item.size)];
        const dt = formatDateShort(item.mtime);
        if (dt) parts.push(dt);
        if (query && item.path.includes('/')) {
          parts.push(item.path.slice(0, item.path.lastIndexOf('/')));
        }
        metaEl.textContent = parts.join(' · ');
      }
      textWrap.append(nameEl, metaEl);
      mainBtn.appendChild(textWrap);

      mainBtn.addEventListener('click', () => {
        if (item.kind === 'folder') {
          els.driveSearchInput.value = '';
          openPath(item.path);
        } else if (item.kind === 'video' || item.kind === 'audio' || item.kind === 'image') {
          openMediaPreview(item);
        } else {
          window.location.href = `/api/drive/download?path=${encodeURIComponent(item.path)}`;
        }
      });

      const actions = document.createElement('div');
      actions.className = 'drive-row__actions';

      if (item.kind !== 'folder') {
        const dlLink = document.createElement('a');
        dlLink.className = 'md-icon-btn drive-row__action-btn';
        dlLink.href = `/api/drive/download?path=${encodeURIComponent(item.path)}`;
        dlLink.download = item.name;
        dlLink.setAttribute('aria-label', `Download ${item.name}`);
        dlLink.appendChild(makeIcon('download'));
        actions.appendChild(dlLink);
      }

      const isRootItem = currentRoots.some((r) => r.name === item.path);
      if (!readOnly && !isRootItem) {
        const delBtn = document.createElement('button');
        delBtn.type = 'button';
        delBtn.className = 'md-icon-btn drive-row__action-btn';
        delBtn.setAttribute('aria-label', `Delete ${item.name}`);
        delBtn.appendChild(makeIcon('delete'));
        delBtn.addEventListener('click', () => deleteItems([item.path], item.name));
        actions.appendChild(delBtn);
      }

      row.append(cb, mainBtn, actions);
      els.driveList.appendChild(row);
    }
  }

  async function deleteItems(paths, label = '') {
    if (!paths.length) return;
    const msg = paths.length === 1
      ? `Delete "${label || paths[0]}" from the shared folder?`
      : `Delete ${paths.length} selected items from the shared folder?`;
    if (!window.confirm(msg)) return;
    try {
      const res = await fetch('/api/drive/delete', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ paths }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || 'Delete failed');
      paths.forEach((p) => selectedPaths.delete(p));
      lastEtag = '';
      await refresh(true);
      showSnackbar(`Deleted ${data.deleted || paths.length} item${(data.deleted || paths.length) > 1 ? 's' : ''}`);
    } catch (err) {
      showSnackbar(err?.message || 'Could not delete');
    }
  }

  async function uploadFiles(files) {
    const list = [...files];
    if (!list.length || readOnly) return;
    let okCount = 0;
    els.driveUploadProgress.classList.remove('hidden');
    for (let i = 0; i < list.length; i++) {
      const file = list[i];
      const relName = file.webkitRelativePath || file.name;
      const qs = new URLSearchParams({ path: currentPath, name: relName });
      els.driveUploadText.textContent = `Uploading ${i + 1}/${list.length}: ${file.name}`;
      els.driveUploadBar.style.setProperty('--p', '0');
      try {
        await new Promise((resolve, reject) => {
          const xhr = new XMLHttpRequest();
          xhr.open('POST', `/api/drive/upload?${qs.toString()}`);
          xhr.setRequestHeader('Content-Type', 'application/octet-stream');
          xhr.upload.onprogress = (e) => {
            if (e.lengthComputable && e.total > 0) {
              els.driveUploadBar.style.setProperty('--p', String(Math.min(1, e.loaded / e.total)));
            }
          };
          xhr.onload = () => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error(`HTTP ${xhr.status}`)));
          xhr.onerror = () => reject(new Error('Upload failed'));
          xhr.send(file);
        });
        okCount++;
      } catch {}
    }
    els.driveUploadProgress.classList.add('hidden');
    lastEtag = '';
    await refresh(true);
    showSnackbar(okCount === list.length ? `Uploaded ${okCount} file${okCount > 1 ? 's' : ''}` : `Uploaded ${okCount}/${list.length} files`);
  }

  async function pasteTextToFolder() {
    let text = '';
    if (navigator.clipboard?.readText) {
      try { text = await navigator.clipboard.readText(); } catch {}
    }
    if (!text) {
      text = window.prompt('Paste or type text to save as a .txt file:') || '';
    }
    if (!text.trim()) return;
    try {
      const res = await fetch('/api/drive/paste', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ path: currentPath, text }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || 'Could not save text');
      lastEtag = '';
      await refresh(true);
      showSnackbar(`Saved ${data.name || 'paste.txt'}`);
    } catch (err) {
      showSnackbar(err?.message || 'Paste failed');
    }
  }

  async function downloadZip() {
    if (selectedPaths.size > 0) {
      try {
        showSnackbar('Preparing ZIP...');
        const res = await fetch('/api/drive/zip', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ paths: [...selectedPaths], path: currentPath }),
        });
        if (!res.ok) throw new Error('ZIP failed');
        const blob = await res.blob();
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `directdrop_${Date.now()}.zip`;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 5000);
      } catch {
        showSnackbar('Could not build ZIP');
      }
      return;
    }
    const qs = currentPath ? `?path=${encodeURIComponent(currentPath)}` : '';
    window.location.href = `/api/drive/zip${qs}`;
  }

  async function openPath(vpath) {
    currentPath = vpath || '';
    selectedPaths.clear();
    lastEtag = '';
    await refresh(true);
  }

  async function refresh(force = false) {
    try {
      const rootsRes = await fetch('/api/drive/roots', { cache: 'no-store' });
      if (rootsRes.status === 401) {
        showSnackbar('Password required for shared files');
        return;
      }
      if (!rootsRes.ok) return;
      const meta = await rootsRes.json();
      currentRoots = Array.isArray(meta.roots) ? meta.roots : [];
      isHost = Boolean(meta.isHost);
      readOnly = Boolean(meta.readOnly);
      renderHostControls();

      if (currentRoots.length === 0) {
        currentPath = '';
        currentEntries = [];
        selectedPaths.clear();
        renderBreadcrumbs();
        updateToolbarState();
        renderEntries();
        return;
      }

      const q = els.driveSearchInput.value.trim();
      const qs = new URLSearchParams();
      if (currentPath) qs.set('path', currentPath);
      if (q) qs.set('q', q);
      const headers = (!force && lastEtag) ? { 'If-None-Match': lastEtag } : {};
      const res = await fetch(`/api/drive/files?${qs.toString()}`, { cache: 'no-store', headers });
      if (res.status === 304) return;
      if (res.status === 404 && currentPath) {
        currentPath = '';
        lastEtag = '';
        await refresh(true);
        return;
      }
      if (!res.ok) return;
      lastEtag = res.headers.get('ETag') || '';
      const data = await res.json();
      currentPath = data.path || '';
      currentEntries = Array.isArray(data.entries) ? data.entries : [];
      renderBreadcrumbs();
      updateToolbarState();
      renderEntries();
    } catch {}
  }

  async function refreshClients() {
    if (!isHost || !els.lanClientsSection) {
      els.lanClientsSection?.classList.add('hidden');
      return;
    }
    try {
      const res = await fetch('/api/drive/clients', { cache: 'no-store' });
      if (!res.ok) {
        els.lanClientsSection.classList.add('hidden');
        return;
      }
      const data = await res.json();
      els.lanClientsSection.classList.remove('hidden');
      els.ipApproveToggle.checked = Boolean(data.ipApprove);
      const list = Array.isArray(data.clients) ? data.clients : [];
      els.lanClientsList.replaceChildren();
      els.lanClientsEmpty.classList.toggle('hidden', list.length > 0);

      for (const c of list) {
        const row = document.createElement('div');
        row.className = 'trusted-row';
        const info = document.createElement('div');
        info.className = 'trusted-row__info';
        const nm = document.createElement('span');
        nm.className = 'trusted-row__name';
        const tag = c.status === 'pending' ? ' · Pending' : c.status === 'blocked' ? ' · Blocked' : '';
        nm.textContent = `${c.name}${tag}`;
        const ipEl = document.createElement('span');
        ipEl.className = 'trusted-row__fp';
        ipEl.textContent = c.ip;
        info.append(nm, ipEl);

        const acts = document.createElement('div');
        acts.className = 'transfer-row__actions';

        const sendAction = async (action, label) => {
          await fetch('/api/drive/clients/access', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ ip: c.ip, action }),
          });
          await refreshClients();
          showSnackbar(label);
        };

        if (c.status === 'pending' || c.status === 'blocked') {
          const allowBtn = document.createElement('button');
          allowBtn.type = 'button';
          allowBtn.className = 'md-btn md-btn--tonal';
          allowBtn.textContent = c.status === 'pending' ? 'Allow' : 'Unblock';
          allowBtn.addEventListener('click', () => sendAction('allow', `Allowed ${c.ip}`));
          acts.appendChild(allowBtn);
        }
        if (c.status !== 'blocked') {
          const blkBtn = document.createElement('button');
          blkBtn.type = 'button';
          blkBtn.className = 'md-btn md-btn--text';
          blkBtn.textContent = 'Block';
          blkBtn.addEventListener('click', () => sendAction('block', `Blocked ${c.ip}`));
          acts.appendChild(blkBtn);
        }
        row.append(info, acts);
        els.lanClientsList.appendChild(row);
      }
    } catch {
      els.lanClientsSection.classList.add('hidden');
    }
  }

  // Bind Drive UI events
  els.driveHostForm?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const raw = els.driveHostPathInput.value.trim();
    if (!raw) return;
    try {
      const res = await fetch('/api/drive/roots', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'add', path: raw }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(data.error || 'Invalid folder path');
      els.driveHostPathInput.value = '';
      lastEtag = '';
      await refresh(true);
      showSnackbar(`Shared "${data.name}"`);
    } catch (err) {
      showSnackbar(err?.message || 'Could not add folder');
    }
  });

  els.driveRefreshBtn?.addEventListener('click', () => refresh(true));
  els.driveQrBtn?.addEventListener('click', openFolderQrDialog);
  els.folderQrCloseBtn?.addEventListener('click', closeFolderQrDialog);
  els.folderQrBackdrop?.addEventListener('click', (e) => { if (e.target === els.folderQrBackdrop) closeFolderQrDialog(); });
  els.folderQrCopyBtn?.addEventListener('click', async () => {
    const link = buildFolderLink(currentPath);
    try {
      await navigator.clipboard.writeText(link);
      showSnackbar('Folder link copied');
    } catch {
      window.prompt('Copy folder link:', link);
    }
  });

  els.driveUploadBtn?.addEventListener('click', () => els.driveUploadInput.click());
  els.driveUploadInput?.addEventListener('change', () => {
    if (els.driveUploadInput.files?.length) uploadFiles(els.driveUploadInput.files);
    els.driveUploadInput.value = '';
  });
  els.driveUploadFolderBtn?.addEventListener('click', () => els.driveFolderInput.click());
  els.driveFolderInput?.addEventListener('change', () => {
    if (els.driveFolderInput.files?.length) uploadFiles(els.driveFolderInput.files);
    els.driveFolderInput.value = '';
  });

  // Drag-and-drop directly onto Shared Files pane
  els.drivePane?.addEventListener('dragover', (e) => {
    if (readOnly || currentRoots.length === 0) return;
    e.preventDefault();
    els.drivePane.classList.add('is-idle-dragover');
  });
  els.drivePane?.addEventListener('dragleave', () => els.drivePane.classList.remove('is-idle-dragover'));
  els.drivePane?.addEventListener('drop', (e) => {
    els.drivePane.classList.remove('is-idle-dragover');
    if (readOnly || currentRoots.length === 0) return;
    const files = e.dataTransfer?.files;
    if (files?.length) {
      e.preventDefault();
      uploadFiles(files);
    }
  });

  els.drivePasteBtn?.addEventListener('click', pasteTextToFolder);
  els.driveZipBtn?.addEventListener('click', downloadZip);
  els.driveDeleteSelBtn?.addEventListener('click', () => deleteItems([...selectedPaths]));

  els.driveSelectAll?.addEventListener('change', () => {
    const visible = getVisibleEntries();
    if (els.driveSelectAll.checked) visible.forEach((e) => selectedPaths.add(e.path));
    else visible.forEach((e) => selectedPaths.delete(e.path));
    updateToolbarState();
    renderEntries();
  });

  document.querySelectorAll('[data-drive-filter]').forEach((btn) => {
    btn.addEventListener('click', () => {
      activeFilter = btn.dataset.driveFilter || 'all';
      document.querySelectorAll('[data-drive-filter]').forEach((b) => {
        b.setAttribute('aria-pressed', String(b === btn));
      });
      updateToolbarState();
      renderEntries();
    });
  });

  els.driveSortBtn?.addEventListener('click', () => {
    const nextIdx = (SORT_ORDER.indexOf(activeSort) + 1) % SORT_ORDER.length;
    activeSort = SORT_ORDER[nextIdx];
    updateToolbarState();
    renderEntries();
  });

  els.driveCopyLinkBtn?.addEventListener('click', async () => {
    const link = buildFolderLink(currentPath);
    try {
      await navigator.clipboard.writeText(link);
      showSnackbar('Folder link copied');
    } catch {
      window.prompt('Copy folder link:', link);
    }
  });

  els.driveSearchInput?.addEventListener('input', () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => { lastEtag = ''; refresh(true); }, 200);
  });

  els.ipApproveToggle?.addEventListener('change', async () => {
    try {
      await fetch('/api/drive/clients/access', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ipApprove: els.ipApproveToggle.checked }),
      });
      showSnackbar(els.ipApproveToggle.checked ? 'IP approval enabled' : 'IP approval disabled');
      await refreshClients();
    } catch {}
  });

  els.mediaCloseBtn?.addEventListener('click', closeMediaDialog);
  els.mediaBackdrop?.addEventListener('click', (e) => { if (e.target === els.mediaBackdrop) closeMediaDialog(); });
  els.mediaPrevBtn?.addEventListener('click', () => showMediaAt(mediaIndex - 1));
  els.mediaNextBtn?.addEventListener('click', () => showMediaAt(mediaIndex + 1));

  function handleMediaKey(key) {
    if (els.mediaBackdrop.classList.contains('hidden')) return false;
    if (key === 'ArrowLeft') { showMediaAt(mediaIndex - 1); return true; }
    if (key === 'ArrowRight') { showMediaAt(mediaIndex + 1); return true; }
    return false;
  }

  function handleDeepLink(hashOrQuery) {
    const raw = String(hashOrQuery || '');
    const mHash = raw.match(/[#&]drive=([^&]*)/);
    if (mHash) {
      onNavigateDrive();
      openPath(decodeURIComponent(mHash[1] || ''));
      return true;
    }
    const qs = new URLSearchParams(location.search);
    if (qs.has('path')) {
      onNavigateDrive();
      openPath(qs.get('path') || '');
      return true;
    }
    return false;
  }

  return { refresh, openPath, refreshClients, closeMediaDialog, closeFolderQrDialog, handleMediaKey, handleDeepLink };
}
