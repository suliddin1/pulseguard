'use strict';

(() => {
  const API_KEY_STORAGE = 'pulseguard.apiKey';
  const MAX_STREAM_EVENTS = 100;
  const SVG_NS = 'http://www.w3.org/2000/svg';

  const state = {
    services: [],
    servicesTotal: 0,
    overview: null,
    selectedServiceId: null,
    analyticsWindow: '24h',
    selectedAnalytics: null,
    selectedChecks: [],
    serviceSearch: '',
    serviceStatusFilter: 'ALL',
    serviceEnabledFilter: 'all',
    activeRailTab: 'incidents',
    incidentScope: 'OPEN',
    incidentSeverity: 'ALL',
    incidents: [],
    incidentsTotal: 0,
    outboxStatus: 'ALL',
    notifications: [],
    notificationsTotal: 0,
    streamEvents: [],
    streamTotalCount: 0,
    streamState: 'connecting',
    streamSubscribers: null,
    pendingDeleteService: null,
    activeNotificationDetail: null,
    authRequired: false,
    probingIds: new Set(),
    togglingIds: new Set(),
    replayingIds: new Set()
  };

  let sseAbortController = null;
  let sseReconnectTimer = null;
  let sseRetryAttempt = 0;
  let debouncedRefreshTimer = null;
  let inspectorRequestSeq = 0;

  const $ = (id) => document.getElementById(id);

  // =========================================================================
  // Safe DOM Builders (createElement and textContent only)
  // =========================================================================

  function el(tag, attrs = {}, children = []) {
    const node = document.createElement(tag);
    for (const [key, val] of Object.entries(attrs)) {
      if (val === undefined || val === null || val === false) continue;
      if (key === 'className') {
        node.className = val;
      } else if (key === 'text') {
        node.textContent = String(val);
      } else if (key === 'dataset') {
        for (const [dKey, dVal] of Object.entries(val)) {
          node.dataset[dKey] = String(dVal);
        }
      } else if (key.startsWith('on') && typeof val === 'function') {
        node.addEventListener(key.slice(2).toLowerCase(), val);
      } else if (val === true) {
        node.setAttribute(key, '');
      } else {
        node.setAttribute(key, String(val));
      }
    }
    const list = Array.isArray(children) ? children : [children];
    for (const child of list) {
      if (child === undefined || child === null || child === false) continue;
      if (typeof child === 'string' || typeof child === 'number') {
        node.appendChild(document.createTextNode(String(child)));
      } else {
        node.appendChild(child);
      }
    }
    return node;
  }

  function svgEl(tag, attrs = {}, children = []) {
    const node = document.createElementNS(SVG_NS, tag);
    for (const [key, val] of Object.entries(attrs)) {
      if (val === undefined || val === null) continue;
      node.setAttribute(key, String(val));
    }
    const list = Array.isArray(children) ? children : [children];
    for (const child of list) {
      if (child === undefined || child === null) continue;
      if (typeof child === 'string' || typeof child === 'number') {
        node.appendChild(document.createTextNode(String(child)));
      } else {
        node.appendChild(child);
      }
    }
    return node;
  }

  function iconSvg(symbolId, size = 14, className = '') {
    const use = svgEl('use', { href: `#${symbolId}` });
    return svgEl('svg', {
      width: size,
      height: size,
      class: className || undefined,
      'aria-hidden': 'true'
    }, use);
  }

  function clearNode(node) {
    while (node.firstChild) {
      node.removeChild(node.firstChild);
    }
  }

  // =========================================================================
  // Session API Key Storage & HTTP Client
  // =========================================================================

  function getApiKey() {
    try {
      return window.sessionStorage.getItem(API_KEY_STORAGE) || '';
    } catch {
      return '';
    }
  }

  function setApiKey(value) {
    try {
      const trimmed = (value || '').trim();
      if (trimmed) {
        window.sessionStorage.setItem(API_KEY_STORAGE, trimmed);
      } else {
        window.sessionStorage.removeItem(API_KEY_STORAGE);
      }
    } catch {
      // sessionStorage unavailable
    }
    updateApiKeyIndicator();
  }

  function buildHeaders(extra = {}) {
    const headers = Object.assign({ Accept: 'application/json' }, extra);
    const key = getApiKey();
    if (key) {
      headers['X-API-Key'] = key;
    }
    return headers;
  }

  function setAuthRequired(required) {
    state.authRequired = required;
    const banner = $('auth-banner');
    if (banner) {
      banner.hidden = !required;
    }
  }

  async function apiFetch(path, options = {}) {
    const method = options.method || 'GET';
    const extraHeaders = {};
    if (options.body !== undefined) {
      extraHeaders['Content-Type'] = 'application/json';
    }
    const response = await fetch(path, {
      method,
      headers: buildHeaders(Object.assign(extraHeaders, options.headers || {})),
      body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
      signal: options.signal
    });

    if (response.status === 401) {
      setAuthRequired(true);
    } else if (response.ok && state.authRequired) {
      setAuthRequired(false);
    }

    if (response.status === 204) {
      return null;
    }

    const contentType = response.headers.get('content-type') || '';
    let payload = null;
    if (contentType.includes('application/json')) {
      try {
        payload = await response.json();
      } catch {
        payload = null;
      }
    } else {
      const text = await response.text();
      payload = text ? { message: text } : null;
    }

    if (!response.ok) {
      const err = new Error(
        (payload && payload.message) || `Request failed with HTTP ${response.status}`
      );
      err.status = response.status;
      err.payload = payload;
      throw err;
    }

    return payload;
  }

  // =========================================================================
  // Formatting Helpers
  // =========================================================================

  function formatNumber(n) {
    if (n === null || n === undefined || Number.isNaN(Number(n))) return '--';
    return new Intl.NumberFormat('en-US').format(Number(n));
  }

  function formatPercent(val, digits = 2) {
    if (val === null || val === undefined || Number.isNaN(Number(val))) return '--';
    return `${Number(val).toFixed(digits)}%`;
  }

  function formatMs(val, digits = 0) {
    if (val === null || val === undefined || Number.isNaN(Number(val))) return '--';
    const num = Number(val);
    return `${digits > 0 && !Number.isInteger(num) ? num.toFixed(digits) : Math.round(num)} ms`;
  }

  function formatDuration(seconds) {
    if (seconds === null || seconds === undefined || Number.isNaN(Number(seconds))) return '--';
    const total = Math.max(0, Math.round(Number(seconds)));
    if (total === 0) return '0s';
    const days = Math.floor(total / 86400);
    const hours = Math.floor((total % 86400) / 3600);
    const mins = Math.floor((total % 3600) / 60);
    const secs = total % 60;
    const parts = [];
    if (days > 0) parts.push(`${days}d`);
    if (hours > 0) parts.push(`${hours}h`);
    if (mins > 0) parts.push(`${mins}m`);
    if (secs > 0 && parts.length < 2) parts.push(`${secs}s`);
    return parts.slice(0, 2).join(' ') || '0s';
  }

  function formatUtcTimestamp(iso) {
    if (!iso) return '--';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return String(iso);
    const pad = (v) => String(v).padStart(2, '0');
    return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}`;
  }

  function formatUtcShort(iso, includeDate = false) {
    if (!iso) return '--';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '--';
    const pad = (v) => String(v).padStart(2, '0');
    const hm = `${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}`;
    if (!includeDate) return hm;
    return `${pad(d.getUTCMonth() + 1)}/${pad(d.getUTCDate())} ${hm}`;
  }

  function formatRelative(iso) {
    if (!iso) return '--';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '--';
    const diffSec = Math.round((Date.now() - d.getTime()) / 1000);
    if (Math.abs(diffSec) < 5) return 'just now';
    if (diffSec < 0) return `in ${formatDuration(-diffSec)}`;
    if (diffSec < 60) return `${diffSec}s ago`;
    if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m ago`;
    if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h ago`;
    return `${Math.floor(diffSec / 86400)}d ago`;
  }

  function statusMeta(status) {
    switch (status) {
      case 'HEALTHY':
      case 'SUCCESS':
      case 'DELIVERED':
      case 'RESOLVED':
        return { tone: 'tone-healthy', symbol: 'status-healthy', label: status };
      case 'DEGRADED':
      case 'WARNING':
      case 'PENDING':
      case 'PROCESSING':
      case 'RETRYABLE_FAILURE':
        return { tone: 'tone-degraded', symbol: 'status-degraded', label: status };
      case 'UNHEALTHY':
      case 'FAILURE':
      case 'TIMEOUT':
      case 'CRITICAL':
      case 'DEAD':
      case 'PERMANENT_FAILURE':
        return { tone: 'tone-unhealthy', symbol: 'status-unhealthy', label: status };
      default:
        return { tone: 'tone-unknown', symbol: 'status-unknown', label: status || 'UNKNOWN' };
    }
  }

  function buildStatusBadge(status, customLabel) {
    const meta = statusMeta(status);
    return el('span', { className: `status-badge ${meta.tone}` }, [
      iconSvg(meta.symbol, 11),
      el('span', { text: customLabel || meta.label })
    ]);
  }

  function formatEnumLabel(val) {
    if (!val) return '--';
    return String(val).replace(/_/g, ' ');
  }

  // =========================================================================
  // Toast Notifications
  // =========================================================================

  function showToast(title, detail = '', variant = 'info') {
    const region = $('toast-region');
    if (!region) return;

    const toast = el('div', { className: `toast toast-${variant}`, role: 'status' }, [
      el('div', { className: 'toast-body' }, [
        el('div', { className: 'toast-title', text: title }),
        detail ? el('div', { className: 'toast-detail', text: detail }) : null
      ]),
      el('button', {
        type: 'button',
        className: 'toast-close',
        'aria-label': 'Dismiss notification',
        onClick: () => toast.remove()
      }, iconSvg('icon-close', 13))
    ]);

    region.appendChild(toast);
    while (region.children.length > 4) {
      region.firstChild.remove();
    }

    window.setTimeout(() => {
      if (toast.isConnected) {
        toast.remove();
      }
    }, 4800);
  }

  // =========================================================================
  // Data Fetching & Synchronization
  // =========================================================================

  async function refreshOverview() {
    try {
      const data = await apiFetch('/api/v1/analytics/overview');
      state.overview = data;
      renderOverview();
    } catch (err) {
      if (err.status !== 401) {
        renderOverviewFallback();
      }
    }
  }

  async function refreshServices() {
    try {
      const page = await apiFetch('/api/v1/services?size=100');
      state.services = Array.isArray(page && page.content) ? page.content : [];
      state.servicesTotal = page && typeof page.totalElements === 'number'
        ? page.totalElements
        : state.services.length;
      renderServicesTable();
      if (!state.overview) {
        renderOverviewFallback();
      }
      if (!state.selectedServiceId && window.location.hash.startsWith('#service=')) {
        const hashId = decodeURIComponent(window.location.hash.slice('#service='.length));
        if (state.services.some((s) => s.id === hashId)) {
          selectService(hashId, false);
        }
      } else if (state.selectedServiceId) {
        const current = state.services.find((s) => s.id === state.selectedServiceId);
        if (!current) {
          closeInspector();
        } else {
          updateInspectorHeader(current);
        }
      }
    } catch (err) {
      if (err.status !== 401) {
        showToast('Failed to load services', err.message, 'error');
      }
    }
  }

  async function refreshIncidents() {
    try {
      const params = new URLSearchParams({ size: '30' });
      if (state.incidentScope === 'OPEN') {
        params.set('status', 'OPEN');
      }
      if (state.incidentSeverity !== 'ALL') {
        params.set('severity', state.incidentSeverity);
      }
      const page = await apiFetch(`/api/v1/incidents?${params.toString()}`);
      state.incidents = Array.isArray(page && page.content) ? page.content : [];
      state.incidentsTotal = page && typeof page.totalElements === 'number'
        ? page.totalElements
        : state.incidents.length;
      renderIncidentsList(state.incidentsTotal);
    } catch (err) {
      if (err.status !== 401) {
        showToast('Failed to load incidents', err.message, 'error');
      }
    }
  }

  async function refreshNotifications() {
    try {
      const params = new URLSearchParams({ size: '30' });
      if (state.outboxStatus !== 'ALL') {
        params.set('status', state.outboxStatus);
      }
      const page = await apiFetch(`/api/v1/notifications?${params.toString()}`);
      state.notifications = Array.isArray(page && page.content) ? page.content : [];
      state.notificationsTotal = page && typeof page.totalElements === 'number'
        ? page.totalElements
        : state.notifications.length;
      renderOutboxList(state.notificationsTotal);
    } catch (err) {
      if (err.status !== 401) {
        showToast('Failed to load notification outbox', err.message, 'error');
      }
    }
  }

  async function refreshSelectedServiceInspector() {
    const id = state.selectedServiceId;
    if (!id) return;
    const reqSeq = ++inspectorRequestSeq;

    const svc = state.services.find((s) => s.id === id);
    if (svc) {
      updateInspectorHeader(svc);
    }

    const win = state.analyticsWindow;
    const [analyticsResult, checksResult] = await Promise.allSettled([
      apiFetch(`/api/v1/services/${encodeURIComponent(id)}/analytics?window=${encodeURIComponent(win)}&buckets=24`),
      apiFetch(`/api/v1/services/${encodeURIComponent(id)}/checks?size=15`)
    ]);

    if (reqSeq !== inspectorRequestSeq || state.selectedServiceId !== id) {
      return;
    }

    if (analyticsResult.status === 'fulfilled') {
      state.selectedAnalytics = analyticsResult.value;
      renderInspectorAnalytics(analyticsResult.value);
    } else {
      state.selectedAnalytics = null;
      renderInspectorAnalyticsEmpty(analyticsResult.reason);
    }

    if (checksResult.status === 'fulfilled') {
      const content = Array.isArray(checksResult.value && checksResult.value.content)
        ? checksResult.value.content
        : [];
      state.selectedChecks = content;
      renderInspectorChecks(content);
    } else {
      state.selectedChecks = [];
      renderInspectorChecks([]);
    }
  }

  async function refreshAll(showFeedback = false) {
    const btn = $('btn-refresh');
    if (btn) btn.disabled = true;
    try {
      const tasks = [
        refreshOverview(),
        refreshServices(),
        refreshIncidents(),
        refreshNotifications()
      ];
      if (state.selectedServiceId) {
        tasks.push(refreshSelectedServiceInspector());
      }
      await Promise.all(tasks);
      if (showFeedback && !state.authRequired) {
        showToast('Telemetry synchronized', `Updated at ${formatUtcShort(new Date().toISOString())} UTC`, 'info');
      }
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  function scheduleDebouncedRefresh() {
    if (debouncedRefreshTimer) {
      window.clearTimeout(debouncedRefreshTimer);
    }
    debouncedRefreshTimer = window.setTimeout(() => {
      debouncedRefreshTimer = null;
      refreshAll(false);
    }, 450);
  }

  // =========================================================================
  // Rendering: KPI Strip
  // =========================================================================

  function renderOverview() {
    const ov = state.overview;
    if (!ov) {
      renderOverviewFallback();
      return;
    }

    const services = ov.services || {};
    const incidents = ov.incidents || {};
    const notifications = ov.notifications || {};
    const checks = ov.checksLast24h || {};

    const uptimeVal = $('kpi-uptime-value');
    const uptimeMeta = $('kpi-uptime-meta');
    if (checks.total > 0 && checks.globalUptimePercent !== null && checks.globalUptimePercent !== undefined) {
      uptimeVal.textContent = formatPercent(checks.globalUptimePercent, 2);
      uptimeMeta.textContent = `${formatNumber(checks.success)} / ${formatNumber(checks.total)} probes passed`;
    } else if ((services.total || 0) === 0) {
      uptimeVal.textContent = '--';
      uptimeMeta.textContent = 'Register a service to start SLA tracking';
    } else {
      uptimeVal.textContent = '--';
      uptimeMeta.textContent = 'No checks executed in last 24h';
    }

    $('kpi-fleet-healthy').textContent = formatNumber(services.healthy || 0);
    $('kpi-fleet-degraded').textContent = formatNumber(services.degraded || 0);
    $('kpi-fleet-unhealthy').textContent = formatNumber(services.unhealthy || 0);
    $('kpi-fleet-unknown').textContent = formatNumber(services.unknown || 0);
    $('kpi-fleet-meta').textContent = `${formatNumber(services.total || 0)} TOTAL \u00B7 ${formatNumber(services.enabled || 0)} ON`;

    $('kpi-incidents-total').textContent = formatNumber(incidents.openTotal || 0);
    $('kpi-incidents-critical').textContent = formatNumber(incidents.openCritical || 0);
    $('kpi-incidents-warning').textContent = formatNumber(incidents.openWarning || 0);
    $('kpi-incidents-resolved').textContent = `${formatNumber(incidents.resolvedLast24h || 0)} RESOLVED 24H`;

    $('kpi-checks-total').textContent = formatNumber(checks.total || 0);
    $('kpi-checks-breakdown').textContent =
      `${formatNumber(checks.success || 0)} OK \u00B7 ${formatNumber(checks.failure || 0)} FAIL \u00B7 ${formatNumber(checks.timeout || 0)} T/O`;

    const pendingTotal = (notifications.pending || 0) + (notifications.processing || 0);
    const deadTotal = notifications.dead || 0;
    $('kpi-outbox-pending').textContent = formatNumber(pendingTotal);
    $('kpi-outbox-dead').textContent = formatNumber(deadTotal);
    const deadWrap = $('kpi-outbox-dead').parentElement;
    if (deadWrap) {
      deadWrap.classList.toggle('has-dead', deadTotal > 0);
    }
    $('kpi-outbox-meta').textContent = `${formatNumber(notifications.deliveredLast24h || 0)} SENT 24H`;
  }

  function renderOverviewFallback() {
    const list = state.services || [];
    let healthy = 0;
    let degraded = 0;
    let unhealthy = 0;
    let unknown = 0;
    let enabled = 0;
    for (const s of list) {
      if (s.enabled) enabled += 1;
      if (s.status === 'HEALTHY') healthy += 1;
      else if (s.status === 'DEGRADED') degraded += 1;
      else if (s.status === 'UNHEALTHY') unhealthy += 1;
      else unknown += 1;
    }
    $('kpi-fleet-healthy').textContent = formatNumber(healthy);
    $('kpi-fleet-degraded').textContent = formatNumber(degraded);
    $('kpi-fleet-unhealthy').textContent = formatNumber(unhealthy);
    $('kpi-fleet-unknown').textContent = formatNumber(unknown);
    $('kpi-fleet-meta').textContent = `${formatNumber(list.length)} TOTAL \u00B7 ${formatNumber(enabled)} ON`;
  }

  // =========================================================================
  // Rendering: Service Registry Table
  // =========================================================================

  function getFilteredServices() {
    const q = state.serviceSearch.trim().toLowerCase();
    return state.services.filter((svc) => {
      if (state.serviceStatusFilter !== 'ALL' && svc.status !== state.serviceStatusFilter) {
        return false;
      }
      if (state.serviceEnabledFilter === 'true' && !svc.enabled) {
        return false;
      }
      if (state.serviceEnabledFilter === 'false' && svc.enabled) {
        return false;
      }
      if (q) {
        const hay = `${svc.name || ''} ${svc.url || ''} ${svc.description || ''}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }

  function renderServicesTable() {
    const tbody = $('service-tbody');
    const tableWrap = $('service-table-wrap');
    const emptyState = $('service-empty-state');
    const countTag = $('registry-count');

    const filtered = getFilteredServices();
    const loadedTotal = state.services.length;
    const total = Math.max(loadedTotal, state.servicesTotal || 0);
    countTag.textContent = filtered.length === total
      ? `${total} ${total === 1 ? 'SERVICE' : 'SERVICES'}`
      : `${filtered.length} OF ${total} SERVICES`;

    clearNode(tbody);

    if (total === 0) {
      tableWrap.hidden = true;
      emptyState.hidden = false;
      $('empty-state-title').textContent = 'No services registered';
      $('empty-state-desc').textContent =
        'Register an HTTP or HTTPS endpoint to start scheduled availability probes, SLA analytics, and anomaly detection.';
      $('btn-empty-register').hidden = false;
      return;
    }

    if (filtered.length === 0) {
      tableWrap.hidden = true;
      emptyState.hidden = false;
      $('empty-state-title').textContent = 'No services match current filters';
      $('empty-state-desc').textContent =
        'Adjust your search query, status tab, or enabled state filter to inspect registered endpoints.';
      $('btn-empty-register').hidden = true;
      return;
    }

    tableWrap.hidden = false;
    emptyState.hidden = true;

    for (const svc of filtered) {
      const isSelected = svc.id === state.selectedServiceId;
      const isProbing = state.probingIds.has(svc.id);
      const isToggling = state.togglingIds.has(svc.id);

      const toggleBtn = el('button', {
        type: 'button',
        className: 'toggle-switch',
        role: 'switch',
        'aria-checked': svc.enabled ? 'true' : 'false',
        'aria-label': `${svc.enabled ? 'Pause' : 'Enable'} monitoring for ${svc.name}`,
        disabled: isToggling,
        onClick: (e) => {
          e.stopPropagation();
          handleToggleServiceEnabled(svc);
        }
      }, el('span', { className: 'toggle-thumb', 'aria-hidden': 'true' }));

      const probeBtn = el('button', {
        type: 'button',
        className: 'btn btn-utility btn-xs',
        title: svc.enabled ? 'Execute immediate health probe' : 'Service is paused',
        disabled: isProbing || !svc.enabled,
        onClick: (e) => {
          e.stopPropagation();
          handleProbeNow(svc);
        }
      }, [
        isProbing ? el('span', { className: 'spinner', 'aria-hidden': 'true' }) : iconSvg('icon-probe', 12),
        el('span', { text: isProbing ? 'Probing' : 'Probe' })
      ]);

      const editBtn = el('button', {
        type: 'button',
        className: 'btn btn-utility btn-xs',
        'aria-label': `Edit ${svc.name}`,
        title: 'Edit service',
        onClick: (e) => {
          e.stopPropagation();
          openServiceDialog(svc);
        }
      }, iconSvg('icon-edit', 12));

      const deleteBtn = el('button', {
        type: 'button',
        className: 'btn btn-utility btn-xs',
        'aria-label': `Delete ${svc.name}`,
        title: 'Delete service',
        onClick: (e) => {
          e.stopPropagation();
          openDeleteDialog(svc);
        }
      }, iconSvg('icon-trash', 12));

      const rowClasses = ['service-row'];
      if (isSelected) rowClasses.push('is-selected');
      if (!svc.enabled) rowClasses.push('is-disabled');

      const tr = el('tr', {
        className: rowClasses.join(' '),
        tabindex: '0',
        'aria-selected': isSelected ? 'true' : 'false',
        onClick: () => selectService(svc.id),
        onKeydown: (e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            selectService(svc.id);
          }
        }
      }, [
        el('td', {}, el('div', { className: 'service-cell-main' }, [
          el('span', { className: 'service-name', text: svc.name }),
          el('span', { className: 'service-url', text: svc.url, title: svc.url })
        ])),
        el('td', {}, buildStatusBadge(svc.status)),
        el('td', {
          className: 'cadence-cell mono-num',
          text: `${svc.checkIntervalSeconds}s / ${svc.timeoutMs}ms`
        }),
        el('td', {}, toggleBtn),
        el('td', { className: 'col-actions' }, el('div', { className: 'row-actions' }, [
          probeBtn,
          editBtn,
          deleteBtn
        ]))
      ]);

      tbody.appendChild(tr);
    }
  }

  // =========================================================================
  // Rendering: Selected Service Deep-Dive Inspector & SVG Data Viz
  // =========================================================================

  function selectService(serviceId, scrollIntoView = false) {
    const svc = state.services.find((s) => s.id === serviceId);
    if (!svc) return;

    state.selectedServiceId = serviceId;
    const panel = $('service-inspector');
    panel.hidden = false;
    if (window.history && window.history.replaceState) {
      window.history.replaceState(null, '', `#service=${encodeURIComponent(serviceId)}`);
    }
    updateInspectorHeader(svc);
    renderServicesTable();
    refreshSelectedServiceInspector();

    if (scrollIntoView) {
      panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }
  }

  function closeInspector() {
    state.selectedServiceId = null;
    state.selectedAnalytics = null;
    state.selectedChecks = [];
    $('service-inspector').hidden = true;
    if (window.history && window.history.replaceState && window.location.hash.startsWith('#service=')) {
      window.history.replaceState(null, '', window.location.pathname + window.location.search);
    }
    renderServicesTable();
  }

  function updateInspectorHeader(svc) {
    $('inspector-title').textContent = svc.name;
    $('inspector-url').textContent = svc.url;
    const descEl = $('inspector-description');
    if (svc.description && svc.description.trim()) {
      descEl.textContent = svc.description.trim();
      descEl.hidden = false;
    } else {
      descEl.textContent = '';
      descEl.hidden = true;
    }
    const statusSlot = $('inspector-status');
    clearNode(statusSlot);
    const meta = statusMeta(svc.status);
    statusSlot.className = `status-badge ${meta.tone}`;
    statusSlot.appendChild(iconSvg(meta.symbol, 11));
    statusSlot.appendChild(el('span', { text: meta.label }));

    const enabledTag = $('inspector-enabled');
    enabledTag.textContent = svc.enabled ? 'MONITORING ACTIVE' : 'PAUSED';
    $('inspector-probe-btn').disabled = !svc.enabled || state.probingIds.has(svc.id);
  }

  function renderInspectorAnalytics(data) {
    if (!data) {
      renderInspectorAnalyticsEmpty(null);
      return;
    }

    $('inspector-uptime').textContent = data.totalChecks > 0
      ? formatPercent(data.uptimePercent, 2)
      : '--';
    $('inspector-error-rate').textContent = data.totalChecks > 0
      ? formatPercent((data.errorRate || 0) * 100, 2)
      : '0.00%';

    const inc = data.incidents || {};
    $('inspector-mttr').textContent = inc.mttrSeconds !== null && inc.mttrSeconds !== undefined
      ? formatDuration(inc.mttrSeconds)
      : '--';
    $('inspector-downtime').textContent = formatDuration(inc.totalDowntimeSeconds || 0);
    $('inspector-checks-total').textContent = formatNumber(data.totalChecks || 0);
    $('inspector-checks-summary').textContent =
      `${formatNumber(data.successChecks || 0)} ok \u00B7 ${formatNumber(data.failureChecks || 0)} fail \u00B7 ${formatNumber(data.timeoutChecks || 0)} t/o`;

    const lat = data.latency || {};
    $('lat-min').textContent = formatMs(lat.minMs);
    $('lat-avg').textContent = formatMs(lat.avgMs, 1);
    $('lat-p50').textContent = formatMs(lat.p50Ms, 1);
    $('lat-p95').textContent = formatMs(lat.p95Ms, 1);
    $('lat-p99').textContent = formatMs(lat.p99Ms, 1);
    $('lat-max').textContent = formatMs(lat.maxMs);

    const series = Array.isArray(data.series) ? data.series : [];
    renderUptimeStripChart(series);
    renderLatencyTimeSeriesChart(series);
  }

  function renderInspectorAnalyticsEmpty(err) {
    $('inspector-uptime').textContent = '--';
    $('inspector-error-rate').textContent = '--';
    $('inspector-mttr').textContent = '--';
    $('inspector-downtime').textContent = '--';
    $('inspector-checks-total').textContent = '--';
    $('inspector-checks-summary').textContent = err ? 'Analytics unavailable' : 'No checks in window';
    for (const id of ['lat-min', 'lat-avg', 'lat-p50', 'lat-p95', 'lat-p99', 'lat-max']) {
      $(id).textContent = '--';
    }
    renderUptimeStripChart([]);
    renderLatencyTimeSeriesChart([]);
  }

  function renderUptimeStripChart(series) {
    const container = $('uptime-chart-container');
    const readout = $('uptime-chart-readout');
    clearNode(container);

    if (!series || series.length === 0) {
      readout.textContent = 'No time-series buckets available';
      container.appendChild(el('div', { className: 'inline-empty', text: 'No probe buckets in selected window.' }));
      return;
    }

    const longWindow = state.analyticsWindow === '7d' || state.analyticsWindow === '30d';
    readout.textContent = `${series.length} buckets \u00B7 hover to inspect`;

    const width = 420;
    const height = 136;
    const padL = 8;
    const padR = 8;
    const padT = 12;
    const padB = 24;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;
    const count = series.length;
    const gap = count > 32 ? 2 : 4;
    const barW = Math.max(3, (plotW - gap * (count - 1)) / count);

    const svg = svgEl('svg', {
      viewBox: `0 0 ${width} ${height}`,
      class: 'telemetry-svg',
      role: 'img',
      'aria-label': '24-bucket service availability strip chart'
    });

    // Reference baseline and 100% hairline
    svg.appendChild(svgEl('line', {
      x1: padL, y1: padT, x2: width - padR, y2: padT, class: 'chart-grid-line'
    }));
    svg.appendChild(svgEl('line', {
      x1: padL, y1: padT + plotH, x2: width - padR, y2: padT + plotH,
      stroke: '#111317', 'stroke-width': 1
    }));

    series.forEach((bucket, idx) => {
      const x = padL + idx * (barW + gap);
      const hasChecks = (bucket.totalChecks || 0) > 0;
      const pct = hasChecks && bucket.uptimePercent !== null && bucket.uptimePercent !== undefined
        ? Math.max(0, Math.min(100, Number(bucket.uptimePercent)))
        : null;

      // Recessed track
      svg.appendChild(svgEl('rect', {
        x: x.toFixed(2),
        y: padT,
        width: barW.toFixed(2),
        height: plotH,
        fill: '#EAE6DC'
      }));

      let fill = '#C7C1B2';
      let barH = 6;
      if (hasChecks && pct !== null) {
        if (pct >= 99.5) fill = '#0F7A4D';
        else if (pct >= 95) fill = '#C27803';
        else fill = '#C82829';
        barH = Math.max(8, (pct / 100) * plotH);
      }

      const winLabel = `${formatUtcShort(bucket.bucketStart, longWindow)}\u2013${formatUtcShort(bucket.bucketEnd, longWindow)} UTC`;
      const bucketSummary = !hasChecks
        ? `${winLabel} \u00B7 0 checks`
        : `${winLabel} \u00B7 ${formatPercent(pct, 2)} (${bucket.successChecks}/${bucket.totalChecks})`;

      const barY = padT + plotH - barH;
      const bar = svgEl('rect', {
        x: x.toFixed(2),
        y: barY.toFixed(2),
        width: barW.toFixed(2),
        height: barH.toFixed(2),
        fill,
        class: 'uptime-bar',
        tabindex: '0',
        'aria-label': bucketSummary
      });

      const showBucket = () => {
        readout.textContent = bucketSummary;
      };

      bar.addEventListener('mouseenter', showBucket);
      bar.addEventListener('focus', showBucket);

      svg.appendChild(bar);
    });

    // X-axis boundary timestamps
    const firstLabel = formatUtcShort(series[0].bucketStart, longWindow);
    const midLabel = formatUtcShort(series[Math.floor(count / 2)].bucketStart, longWindow);
    const lastLabel = formatUtcShort(series[count - 1].bucketEnd, longWindow);

    svg.appendChild(svgEl('text', { x: padL, y: height - 6, class: 'chart-axis-text', 'text-anchor': 'start' }, firstLabel));
    svg.appendChild(svgEl('text', { x: width / 2, y: height - 6, class: 'chart-axis-text', 'text-anchor': 'middle' }, midLabel));
    svg.appendChild(svgEl('text', { x: width - padR, y: height - 6, class: 'chart-axis-text', 'text-anchor': 'end' }, `${lastLabel} UTC`));

    svg.addEventListener('mouseleave', () => {
      readout.textContent = `${series.length} buckets \u00B7 hover to inspect`;
    });

    container.appendChild(svg);
  }

  function renderLatencyTimeSeriesChart(series) {
    const container = $('latency-chart-container');
    const readout = $('latency-chart-readout');
    clearNode(container);

    const hasAnyLatency = Array.isArray(series) && series.some(
      (b) => (b.avgLatencyMs !== null && b.avgLatencyMs !== undefined) ||
             (b.p95LatencyMs !== null && b.p95LatencyMs !== undefined)
    );

    if (!series || series.length === 0 || !hasAnyLatency) {
      readout.textContent = 'No successful check latency in window';
      container.appendChild(el('div', { className: 'inline-empty', text: 'No latency samples in selected window.' }));
      return;
    }

    const longWindow = state.analyticsWindow === '7d' || state.analyticsWindow === '30d';
    readout.textContent = 'Hover timeline to read bucket percentiles';

    const width = 420;
    const height = 136;
    const padL = 42;
    const padR = 10;
    const padT = 12;
    const padB = 24;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;

    let rawMax = 0;
    for (const b of series) {
      if (typeof b.avgLatencyMs === 'number' && b.avgLatencyMs > rawMax) rawMax = b.avgLatencyMs;
      if (typeof b.p95LatencyMs === 'number' && b.p95LatencyMs > rawMax) rawMax = b.p95LatencyMs;
    }
    const yMax = Math.max(10, Math.ceil((rawMax * 1.15) / 10) * 10);

    const count = series.length;
    const xAt = (idx) => count === 1 ? padL + plotW / 2 : padL + (idx / (count - 1)) * plotW;
    const yAt = (val) => padT + plotH - (Math.max(0, val) / yMax) * plotH;

    const svg = svgEl('svg', {
      viewBox: `0 0 ${width} ${height}`,
      class: 'telemetry-svg',
      role: 'img',
      'aria-label': 'Latency time-series chart comparing average and p95 response time'
    });

    // Horizontal reference gridlines & Y-axis labels
    const ticks = [0, 0.5, 1];
    for (const t of ticks) {
      const y = padT + plotH * (1 - t);
      const val = Math.round(yMax * t);
      svg.appendChild(svgEl('line', {
        x1: padL,
        y1: y.toFixed(1),
        x2: width - padR,
        y2: y.toFixed(1),
        class: t === 0 ? undefined : 'chart-grid-line',
        stroke: t === 0 ? '#111317' : undefined,
        'stroke-width': t === 0 ? 1 : undefined
      }));
      svg.appendChild(svgEl('text', {
        x: padL - 6,
        y: (y + 3).toFixed(1),
        class: 'chart-axis-text',
        'text-anchor': 'end'
      }, `${val}`));
    }

    // Build contiguous segments skipping null gaps
    function buildSegments(field) {
      const segments = [];
      let current = [];
      series.forEach((b, idx) => {
        const val = b[field];
        if (val !== null && val !== undefined && !Number.isNaN(Number(val))) {
          current.push({ x: xAt(idx), y: yAt(Number(val)), val: Number(val), idx });
        } else if (current.length > 0) {
          segments.push(current);
          current = [];
        }
      });
      if (current.length > 0) segments.push(current);
      return segments;
    }

    const avgSegments = buildSegments('avgLatencyMs');
    const p95Segments = buildSegments('p95LatencyMs');

    // Translucent area under avgLatencyMs segments
    for (const seg of avgSegments) {
      if (seg.length >= 2) {
        const linePts = seg.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ');
        const first = seg[0];
        const last = seg[seg.length - 1];
        const baseY = (padT + plotH).toFixed(1);
        const areaD = `M ${first.x.toFixed(1)} ${baseY} L ${seg.map((p) => `${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' L ')} L ${last.x.toFixed(1)} ${baseY} Z`;
        svg.appendChild(svgEl('path', { d: areaD, fill: 'rgba(17, 19, 23, 0.08)' }));
        svg.appendChild(svgEl('polyline', {
          points: linePts,
          fill: 'none',
          stroke: '#111317',
          'stroke-width': '1.8',
          'stroke-linejoin': 'miter'
        }));
      }
      for (const p of seg) {
        svg.appendChild(svgEl('rect', {
          x: (p.x - 2).toFixed(1),
          y: (p.y - 2).toFixed(1),
          width: '4',
          height: '4',
          fill: '#111317'
        }));
      }
    }

    // P95 polyline & amber markers
    for (const seg of p95Segments) {
      if (seg.length >= 2) {
        const linePts = seg.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ');
        svg.appendChild(svgEl('polyline', {
          points: linePts,
          fill: 'none',
          stroke: '#C27803',
          'stroke-width': '1.6',
          'stroke-dasharray': '4 2'
        }));
      }
      for (const p of seg) {
        svg.appendChild(svgEl('circle', {
          cx: p.x.toFixed(1),
          cy: p.y.toFixed(1),
          r: '2.3',
          fill: '#C27803'
        }));
      }
    }

    // Interactive hover vertical cursor
    const cursorLine = svgEl('line', {
      x1: padL,
      y1: padT,
      x2: padL,
      y2: padT + plotH,
      stroke: '#111317',
      'stroke-width': '1',
      'stroke-dasharray': '2 2',
      opacity: '0'
    });
    svg.appendChild(cursorLine);

    const slotW = plotW / Math.max(1, count);
    series.forEach((b, idx) => {
      const cx = xAt(idx);
      const hit = svgEl('rect', {
        x: Math.max(padL, cx - slotW / 2).toFixed(1),
        y: padT,
        width: slotW.toFixed(1),
        height: plotH,
        class: 'chart-hover-hit'
      });

      hit.addEventListener('mouseenter', () => {
        cursorLine.setAttribute('x1', cx.toFixed(1));
        cursorLine.setAttribute('x2', cx.toFixed(1));
        cursorLine.setAttribute('opacity', '0.75');
        const ts = formatUtcShort(b.bucketStart, longWindow);
        const avgStr = b.avgLatencyMs !== null && b.avgLatencyMs !== undefined ? formatMs(b.avgLatencyMs, 1) : '--';
        const p95Str = b.p95LatencyMs !== null && b.p95LatencyMs !== undefined ? formatMs(b.p95LatencyMs, 1) : '--';
        readout.textContent = `${ts} UTC \u00B7 AVG ${avgStr} \u00B7 P95 ${p95Str}`;
      });

      svg.appendChild(hit);
    });

    svg.addEventListener('mouseleave', () => {
      cursorLine.setAttribute('opacity', '0');
      readout.textContent = 'Hover timeline to read bucket percentiles';
    });

    // X-axis labels
    svg.appendChild(svgEl('text', {
      x: padL, y: height - 6, class: 'chart-axis-text', 'text-anchor': 'start'
    }, formatUtcShort(series[0].bucketStart, longWindow)));
    svg.appendChild(svgEl('text', {
      x: width - padR, y: height - 6, class: 'chart-axis-text', 'text-anchor': 'end'
    }, `${formatUtcShort(series[count - 1].bucketEnd, longWindow)} UTC (ms)`));

    container.appendChild(svg);
  }

  function renderInspectorChecks(checks) {
    const tbody = $('inspector-checks-tbody');
    const empty = $('inspector-checks-empty');
    clearNode(tbody);

    if (!checks || checks.length === 0) {
      empty.hidden = false;
      return;
    }
    empty.hidden = true;

    for (const chk of checks) {
      const httpCode = chk.httpStatusCode !== null && chk.httpStatusCode !== undefined
        ? String(chk.httpStatusCode)
        : '--';
      const errText = chk.errorMessage || 'OK';

      tbody.appendChild(el('tr', {}, [
        el('td', {
          className: 'mono-num',
          text: `${formatUtcTimestamp(chk.checkedAt)} (${formatRelative(chk.checkedAt)})`
        }),
        el('td', {}, buildStatusBadge(chk.result)),
        el('td', { className: 'mono-num', text: httpCode }),
        el('td', { className: 'mono-num', text: formatMs(chk.responseTimeMs) }),
        el('td', { className: 'diag-cell', text: errText, title: errText })
      ]));
    }
  }

  // =========================================================================
  // Rendering: Right Rail (Incidents, Outbox, Live Stream)
  // =========================================================================

  function renderIncidentsList(totalCount) {
    const container = $('incidents-list');
    const empty = $('incidents-empty');
    $('tab-count-incidents').textContent = formatNumber(totalCount);
    clearNode(container);

    if (!state.incidents.length) {
      empty.hidden = false;
      return;
    }
    empty.hidden = true;

    for (const inc of state.incidents) {
      const isResolved = inc.status === 'RESOLVED';
      const sevClass = isResolved
        ? 'sev-resolved'
        : inc.severity === 'CRITICAL'
          ? 'sev-critical'
          : 'sev-warning';

      const svcBtn = el('button', {
        type: 'button',
        className: 'feed-service-btn',
        text: inc.serviceName || 'Unknown Service',
        onClick: () => {
          if (inc.serviceId) {
            selectService(inc.serviceId, true);
          }
        }
      });

      const timeStr = isResolved
        ? `Started ${formatUtcShort(inc.startedAt, true)} \u00B7 Resolved ${formatUtcShort(inc.resolvedAt, true)} UTC`
        : `Started ${formatUtcShort(inc.startedAt, true)} UTC (${formatRelative(inc.startedAt)})`;

      const item = el('article', { className: `feed-item ${sevClass}` }, [
        el('div', { className: 'feed-item-top' }, [
          el('div', { className: 'feed-item-tags' }, [
            buildStatusBadge(inc.severity),
            el('span', { className: 'mono-tag', text: formatEnumLabel(inc.incidentType) }),
            isResolved ? buildStatusBadge('RESOLVED') : null
          ]),
          el('span', { className: 'mono-tag mono-num', text: `x${inc.occurrenceCount || 1}` })
        ]),
        svcBtn,
        el('p', { className: 'feed-summary', text: inc.summary || 'No summary provided' }),
        el('div', { className: 'feed-meta-row' }, [
          el('span', { text: timeStr })
        ])
      ]);

      container.appendChild(item);
    }
  }

  function renderOutboxList(totalCount) {
    const container = $('outbox-list');
    const empty = $('outbox-empty');
    $('tab-count-outbox').textContent = formatNumber(totalCount);
    clearNode(container);

    if (!state.notifications.length) {
      empty.hidden = false;
      return;
    }
    empty.hidden = true;

    for (const notif of state.notifications) {
      const isDead = notif.status === 'DEAD';
      const isReplaying = state.replayingIds.has(notif.id);

      const replayBtn = isDead
        ? el('button', {
            type: 'button',
            className: 'btn btn-primary btn-xs',
            disabled: isReplaying,
            onClick: (e) => {
              e.stopPropagation();
              handleReplayNotification(notif.id);
            }
          }, [
            isReplaying ? el('span', { className: 'spinner', 'aria-hidden': 'true' }) : iconSvg('icon-replay', 12),
            el('span', { text: isReplaying ? 'Replaying' : 'Replay' })
          ])
        : null;

      const metaParts = [`${notif.attemptCount || 0} att`];
      if (notif.lastHttpStatus) metaParts.push(`HTTP ${notif.lastHttpStatus}`);
      metaParts.push(formatRelative(notif.updatedAt || notif.createdAt));

      const item = el('article', {
        className: 'feed-item is-clickable',
        tabindex: '0',
        onClick: () => openNotificationDetail(notif.id),
        onKeydown: (e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            openNotificationDetail(notif.id);
          }
        }
      }, [
        el('div', { className: 'feed-item-top' }, [
          el('div', { className: 'feed-item-tags' }, [
            el('span', { className: 'mono-tag', text: notif.channel || '--' }),
            buildStatusBadge(notif.status)
          ]),
          replayBtn
        ]),
        el('div', { className: 'feed-summary mono-num', text: formatEnumLabel(notif.eventType) }),
        notif.lastError
          ? el('div', { className: 'attempt-error', text: notif.lastError })
          : null,
        el('div', { className: 'feed-meta-row' }, [
          el('span', { text: metaParts.join(' \u00B7 ') }),
          el('span', { text: 'Inspect attempts' })
        ])
      ]);

      container.appendChild(item);
    }
  }

  function renderStreamFeed(highlightNewest = false) {
    const container = $('stream-list');
    const empty = $('stream-empty');
    $('tab-count-stream').textContent = formatNumber(state.streamTotalCount);
    $('stream-event-count').textContent = `${formatNumber(state.streamTotalCount)} EVT`;

    clearNode(container);

    if (!state.streamEvents.length) {
      empty.hidden = false;
      return;
    }
    empty.hidden = true;

    state.streamEvents.forEach((evt, index) => {
      const classes = ['feed-item'];
      if (highlightNewest && index === 0) classes.push('stream-item-new');

      if (evt.kind === 'health_check') {
        const d = evt.data || {};
        const badge = buildStatusBadge(d.result || d.serviceStatus);
        const httpStr = d.httpStatusCode !== null && d.httpStatusCode !== undefined ? `HTTP ${d.httpStatusCode}` : 'NO HTTP';
        const row = el('article', { className: classes.join(' ') }, [
          el('div', { className: 'feed-item-top' }, [
            el('div', { className: 'feed-item-tags' }, [
              el('span', { className: 'mono-tag', text: 'CHECK' }),
              badge
            ]),
            el('span', { className: 'mono-muted', text: formatUtcShort(d.checkedAt || evt.receivedAt) + ' UTC' })
          ]),
          el('button', {
            type: 'button',
            className: 'feed-service-btn',
            text: d.serviceName || d.serviceId || 'Service',
            onClick: () => {
              if (d.serviceId) selectService(d.serviceId, true);
            }
          }),
          el('div', {
            className: 'feed-meta-row',
            text: `${httpStr} \u00B7 ${formatMs(d.responseTimeMs)} \u00B7 state ${d.serviceStatus || '--'}`
          })
        ]);
        container.appendChild(row);
      } else if (evt.kind === 'incident') {
        const d = evt.data || {};
        const sevClass = d.action === 'RESOLVED'
          ? 'sev-resolved'
          : d.severity === 'CRITICAL'
            ? 'sev-critical'
            : 'sev-warning';
        classes.push(sevClass);
        const row = el('article', { className: classes.join(' ') }, [
          el('div', { className: 'feed-item-top' }, [
            el('div', { className: 'feed-item-tags' }, [
              el('span', { className: 'mono-tag', text: `INCIDENT ${d.action || ''}`.trim() }),
              buildStatusBadge(d.action === 'RESOLVED' ? 'RESOLVED' : d.severity)
            ]),
            el('span', { className: 'mono-muted', text: formatUtcShort(d.occurredAt || evt.receivedAt) + ' UTC' })
          ]),
          el('button', {
            type: 'button',
            className: 'feed-service-btn',
            text: d.serviceName || d.serviceId || 'Service',
            onClick: () => {
              if (d.serviceId) selectService(d.serviceId, true);
            }
          }),
          el('p', { className: 'feed-summary', text: d.summary || formatEnumLabel(d.incidentType) }),
          el('div', {
            className: 'feed-meta-row',
            text: `${formatEnumLabel(d.incidentType)} \u00B7 x${d.occurrenceCount || 1}`
          })
        ]);
        container.appendChild(row);
      }
    });
  }

  function updateStreamIndicator(mode, detailText) {
    state.streamState = mode;
    const indicator = $('stream-indicator');
    const label = $('stream-status-text');
    const panelStatus = $('stream-panel-status');
    const subsMeta = $('stream-subscribers-meta');

    indicator.classList.remove('state-connected', 'state-connecting', 'state-reconnecting', 'state-error', 'state-auth');
    indicator.classList.add(`state-${mode}`);

    let text = 'CONNECTING';
    if (mode === 'connected') text = 'STREAM LIVE';
    else if (mode === 'reconnecting') text = 'RECONNECTING';
    else if (mode === 'auth') text = 'AUTH REQUIRED';
    else if (mode === 'error') text = 'STREAM OFFLINE';

    label.textContent = text;
    panelStatus.textContent = detailText || text;
    subsMeta.textContent = state.streamSubscribers !== null
      ? `${state.streamSubscribers} active sub${state.streamSubscribers === 1 ? '' : 's'}`
      : '';
  }

  // =========================================================================
  // Real-Time SSE Client via Fetch + ReadableStream (Header Auth Safe)
  // =========================================================================

  function stopSseStream() {
    if (sseReconnectTimer) {
      window.clearTimeout(sseReconnectTimer);
      sseReconnectTimer = null;
    }
    if (sseAbortController) {
      sseAbortController.abort();
      sseAbortController = null;
    }
  }

  function scheduleSseReconnect(reasonText) {
    if (state.authRequired) {
      updateStreamIndicator('auth', 'AUTH REQUIRED');
      return;
    }
    const delayMs = Math.min(30000, 1000 * Math.pow(2, sseRetryAttempt)) + Math.floor(Math.random() * 400);
    sseRetryAttempt = Math.min(sseRetryAttempt + 1, 6);
    const secs = Math.max(1, Math.round(delayMs / 1000));
    updateStreamIndicator('reconnecting', `${reasonText || 'RECONNECTING'} (${secs}s)`);

    if (sseReconnectTimer) window.clearTimeout(sseReconnectTimer);
    sseReconnectTimer = window.setTimeout(() => {
      sseReconnectTimer = null;
      connectSseStream();
    }, delayMs);
  }

  function handleSseFrame(eventName, rawData) {
    if (!rawData && !eventName) return;
    let parsed = null;
    if (rawData) {
      try {
        parsed = JSON.parse(rawData);
      } catch {
        parsed = { raw: rawData };
      }
    }

    const name = eventName || 'message';

    if (name === 'connected') {
      sseRetryAttempt = 0;
      if (parsed && typeof parsed.activeSubscribers === 'number') {
        state.streamSubscribers = parsed.activeSubscribers;
      }
      updateStreamIndicator('connected', 'CONNECTED');
      return;
    }

    if (name === 'heartbeat') {
      sseRetryAttempt = 0;
      if (state.streamState !== 'connected') {
        updateStreamIndicator('connected', 'CONNECTED');
      }
      return;
    }

    if (name === 'health_check' || name === 'incident') {
      sseRetryAttempt = 0;
      state.streamTotalCount += 1;
      state.streamEvents.unshift({
        kind: name,
        data: parsed,
        receivedAt: new Date().toISOString()
      });
      if (state.streamEvents.length > MAX_STREAM_EVENTS) {
        state.streamEvents.length = MAX_STREAM_EVENTS;
      }
      renderStreamFeed(true);
      scheduleDebouncedRefresh();
    }
  }

  async function connectSseStream() {
    stopSseStream();
    const controller = new AbortController();
    sseAbortController = controller;
    updateStreamIndicator(sseRetryAttempt === 0 ? 'connecting' : 'reconnecting');

    try {
      const response = await fetch('/api/v1/stream/events', {
        method: 'GET',
        headers: buildHeaders({
          Accept: 'text/event-stream',
          'Cache-Control': 'no-cache'
        }),
        cache: 'no-store',
        signal: controller.signal
      });

      if (response.status === 401) {
        setAuthRequired(true);
        updateStreamIndicator('auth', '401 AUTH REQUIRED');
        return;
      }

      if (response.status === 503) {
        scheduleSseReconnect('STREAM BUSY');
        return;
      }

      if (!response.ok || !response.body) {
        scheduleSseReconnect(`HTTP ${response.status}`);
        return;
      }

      setAuthRequired(false);
      sseRetryAttempt = 0;
      updateStreamIndicator('connected', 'CONNECTED');

      const reader = response.body.getReader();
      const decoder = new TextDecoder('utf-8');
      let buffer = '';
      let currentEvent = '';
      let currentDataLines = [];

      const flushFrame = () => {
        if (currentDataLines.length > 0 || currentEvent) {
          handleSseFrame(currentEvent, currentDataLines.join('\n'));
        }
        currentEvent = '';
        currentDataLines = [];
      };

      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });

        let newlineIdx;
        while ((newlineIdx = buffer.indexOf('\n')) !== -1) {
          let line = buffer.slice(0, newlineIdx);
          buffer = buffer.slice(newlineIdx + 1);
          if (line.endsWith('\r')) {
            line = line.slice(0, -1);
          }

          if (line === '') {
            flushFrame();
          } else if (line.startsWith(':')) {
            // SSE comment keepalive
          } else {
            const colonIdx = line.indexOf(':');
            const field = colonIdx === -1 ? line : line.slice(0, colonIdx);
            let val = colonIdx === -1 ? '' : line.slice(colonIdx + 1);
            if (val.startsWith(' ')) val = val.slice(1);
            if (field === 'event') {
              currentEvent = val;
            } else if (field === 'data') {
              currentDataLines.push(val);
            }
          }
        }
      }

      flushFrame();
      if (!controller.signal.aborted) {
        scheduleSseReconnect('STREAM CLOSED');
      }
    } catch (err) {
      if (controller.signal.aborted) return;
      scheduleSseReconnect('RECONNECTING');
    }
  }

  // =========================================================================
  // Actions: Toggle, Probe Now, CRUD, Replay
  // =========================================================================

  async function handleToggleServiceEnabled(svc) {
    state.togglingIds.add(svc.id);
    renderServicesTable();
    try {
      const updated = await apiFetch(`/api/v1/services/${encodeURIComponent(svc.id)}/status`, {
        method: 'PATCH',
        body: { enabled: !svc.enabled }
      });
      showToast(
        updated.enabled ? 'Service enabled' : 'Service paused',
        updated.name,
        'info'
      );
      await Promise.all([refreshServices(), refreshOverview()]);
      if (state.selectedServiceId === svc.id) {
        refreshSelectedServiceInspector();
      }
    } catch (err) {
      showToast('Failed to update service state', err.message, 'error');
    } finally {
      state.togglingIds.delete(svc.id);
      renderServicesTable();
    }
  }

  async function handleProbeNow(svc) {
    state.probingIds.add(svc.id);
    renderServicesTable();
    if (state.selectedServiceId === svc.id) {
      $('inspector-probe-btn').disabled = true;
    }

    try {
      const result = await apiFetch(`/api/v1/services/${encodeURIComponent(svc.id)}/checks`, {
        method: 'POST'
      });
      const codeStr = result.httpStatusCode !== null && result.httpStatusCode !== undefined
        ? `HTTP ${result.httpStatusCode}`
        : 'No HTTP status';
      const variant = result.result === 'SUCCESS' ? 'success' : 'error';
      const detail = `${result.serviceName || svc.name} \u00B7 ${codeStr} \u00B7 ${formatMs(result.responseTimeMs)}${result.errorMessage ? ` \u00B7 ${result.errorMessage}` : ''}`;
      showToast(`Probe ${result.result}`, detail, variant);
      await Promise.all([refreshOverview(), refreshServices(), refreshIncidents()]);
      if (state.selectedServiceId === svc.id) {
        await refreshSelectedServiceInspector();
      }
    } catch (err) {
      showToast('Probe execution failed', err.message, 'error');
    } finally {
      state.probingIds.delete(svc.id);
      renderServicesTable();
      if (state.selectedServiceId === svc.id) {
        const latest = state.services.find((s) => s.id === svc.id);
        $('inspector-probe-btn').disabled = !latest || !latest.enabled;
      }
    }
  }

  async function handleReplayNotification(notificationId) {
    state.replayingIds.add(notificationId);
    renderOutboxList(state.notificationsTotal);
    const modalReplayBtn = $('btn-notification-replay');
    if (modalReplayBtn) modalReplayBtn.disabled = true;

    try {
      const updated = await apiFetch(`/api/v1/notifications/${encodeURIComponent(notificationId)}/retry`, {
        method: 'POST'
      });
      showToast(
        'Dead-letter queued for replay',
        `${updated.channel} \u00B7 ${formatEnumLabel(updated.eventType)} reset to PENDING`,
        'success'
      );
      await Promise.all([refreshNotifications(), refreshOverview()]);
      const dialog = $('notification-dialog');
      if (dialog.open && state.activeNotificationDetail && state.activeNotificationDetail.id === notificationId) {
        await openNotificationDetail(notificationId);
      }
    } catch (err) {
      showToast('Replay failed', err.message, 'error');
    } finally {
      state.replayingIds.delete(notificationId);
      renderOutboxList(state.notificationsTotal);
      if (modalReplayBtn) modalReplayBtn.disabled = false;
    }
  }

  // =========================================================================
  // Native <dialog> Modals
  // =========================================================================

  function clearServiceFormErrors() {
    const formAlert = $('service-form-error');
    formAlert.hidden = true;
    formAlert.textContent = '';

    const fieldMap = {
      name: 'field-name',
      description: 'field-description',
      url: 'field-url',
      checkIntervalSeconds: 'field-interval',
      timeoutMs: 'field-timeout'
    };
    for (const [field, inputId] of Object.entries(fieldMap)) {
      const errEl = $(`err-${field}`);
      if (errEl) errEl.textContent = '';
      const inputEl = $(inputId);
      if (inputEl) inputEl.classList.remove('is-invalid');
    }
  }

  function applyServiceValidationErrors(err) {
    const payload = err && err.payload;
    const formAlert = $('service-form-error');
    const fieldMap = {
      name: 'field-name',
      description: 'field-description',
      url: 'field-url',
      checkIntervalSeconds: 'field-interval',
      timeoutMs: 'field-timeout'
    };

    let matchedField = false;
    if (payload && Array.isArray(payload.validationErrors)) {
      for (const ve of payload.validationErrors) {
        const errEl = $(`err-${ve.field}`);
        const inputEl = fieldMap[ve.field] ? $(fieldMap[ve.field]) : null;
        if (errEl) {
          errEl.textContent = ve.message || 'Invalid value';
          matchedField = true;
        }
        if (inputEl) {
          inputEl.classList.add('is-invalid');
        }
      }
    }

    if (!matchedField || (payload && payload.message)) {
      formAlert.textContent = (payload && payload.message) || err.message || 'Could not save service';
      formAlert.hidden = false;
    }
  }

  function openServiceDialog(existingService = null) {
    clearServiceFormErrors();
    const dialog = $('service-dialog');
    const isEdit = Boolean(existingService);

    $('service-dialog-title').textContent = isEdit ? 'Edit Monitored Service' : 'Register Monitored Service';
    $('btn-service-submit').textContent = isEdit ? 'Save Changes' : 'Register Service';
    $('service-id-input').value = isEdit ? existingService.id : '';
    $('field-name').value = isEdit ? (existingService.name || '') : '';
    $('field-url').value = isEdit ? (existingService.url || '') : '';
    $('field-description').value = isEdit ? (existingService.description || '') : '';
    $('field-interval').value = isEdit ? String(existingService.checkIntervalSeconds) : '60';
    $('field-timeout').value = isEdit ? String(existingService.timeoutMs) : '5000';

    dialog.showModal();
  }

  async function handleServiceFormSubmit(e) {
    e.preventDefault();
    clearServiceFormErrors();

    const id = $('service-id-input').value.trim();
    const isEdit = Boolean(id);
    const submitBtn = $('btn-service-submit');
    submitBtn.disabled = true;

    const intervalRaw = $('field-interval').value.trim();
    const timeoutRaw = $('field-timeout').value.trim();
    const descriptionVal = $('field-description').value.trim();

    const body = {
      name: $('field-name').value.trim(),
      description: descriptionVal || null,
      url: $('field-url').value.trim(),
      checkIntervalSeconds: intervalRaw === '' ? null : Number(intervalRaw),
      timeoutMs: timeoutRaw === '' ? null : Number(timeoutRaw)
    };

    try {
      const saved = isEdit
        ? await apiFetch(`/api/v1/services/${encodeURIComponent(id)}`, { method: 'PUT', body })
        : await apiFetch('/api/v1/services', { method: 'POST', body });

      $('service-dialog').close('saved');
      showToast(
        isEdit ? 'Service updated' : 'Service registered',
        `${saved.name} (${saved.url})`,
        'success'
      );
      await Promise.all([refreshServices(), refreshOverview()]);
      if (isEdit && state.selectedServiceId === saved.id) {
        updateInspectorHeader(saved);
        refreshSelectedServiceInspector();
      }
    } catch (err) {
      applyServiceValidationErrors(err);
    } finally {
      submitBtn.disabled = false;
    }
  }

  function openDeleteDialog(svc) {
    state.pendingDeleteService = svc;
    $('delete-service-name').textContent = svc.name;
    $('delete-service-url').textContent = svc.url;
    const errBox = $('delete-dialog-error');
    errBox.hidden = true;
    errBox.textContent = '';
    $('delete-dialog').showModal();
  }

  async function handleConfirmDelete() {
    const svc = state.pendingDeleteService;
    if (!svc) return;

    const confirmBtn = $('btn-delete-confirm');
    const errBox = $('delete-dialog-error');
    confirmBtn.disabled = true;
    errBox.hidden = true;

    try {
      await apiFetch(`/api/v1/services/${encodeURIComponent(svc.id)}`, { method: 'DELETE' });
      $('delete-dialog').close('deleted');
      if (state.selectedServiceId === svc.id) {
        closeInspector();
      }
      state.pendingDeleteService = null;
      showToast('Service deleted', svc.name, 'warning');
      await Promise.all([refreshServices(), refreshOverview(), refreshIncidents()]);
    } catch (err) {
      errBox.textContent = err.message || 'Failed to delete service';
      errBox.hidden = false;
    } finally {
      confirmBtn.disabled = false;
    }
  }

  function updateApiKeyIndicator() {
    const hasKey = Boolean(getApiKey());
    const btn = $('btn-apikey');
    const label = $('apikey-label');
    btn.classList.toggle('has-key', hasKey);
    label.textContent = hasKey ? 'API Key Set' : 'API Key';
  }

  function openApiKeyDialog() {
    const current = getApiKey();
    $('apikey-status-note').textContent = current
      ? `Status: Session key active (${current.length} characters)`
      : 'Status: No API key configured in session';
    $('field-apikey').value = '';
    $('apikey-dialog').showModal();
  }

  function handleApiKeySubmit(e) {
    e.preventDefault();
    const val = $('field-apikey').value.trim();
    if (!val) {
      showToast('Enter an API key or choose Clear Key', '', 'warning');
      return;
    }
    setApiKey(val);
    setAuthRequired(false);
    $('apikey-dialog').close('saved');
    showToast('API key saved to session', 'Reconnecting telemetry stream', 'success');
    sseRetryAttempt = 0;
    refreshAll(false);
    connectSseStream();
  }

  function handleApiKeyClear() {
    setApiKey('');
    $('apikey-dialog').close('cleared');
    showToast('API key cleared from session', '', 'info');
    sseRetryAttempt = 0;
    refreshAll(false);
    connectSseStream();
  }

  async function openNotificationDetail(notificationId) {
    const dialog = $('notification-dialog');
    const errBox = $('notification-detail-error');
    const metaGrid = $('notification-detail-meta');
    const attemptsList = $('notification-attempts-list');
    const attemptsEmpty = $('notification-attempts-empty');
    const replayBtn = $('btn-notification-replay');

    errBox.hidden = true;
    clearNode(metaGrid);
    clearNode(attemptsList);
    attemptsEmpty.hidden = true;
    replayBtn.hidden = true;
    $('notification-dialog-subtitle').textContent = `ID: ${notificationId}`;

    if (!dialog.open) {
      dialog.showModal();
    }

    try {
      const detail = await apiFetch(`/api/v1/notifications/${encodeURIComponent(notificationId)}`);
      state.activeNotificationDetail = detail;

      const metaRows = [
        ['CHANNEL', detail.channel || '--'],
        ['EVENT TYPE', formatEnumLabel(detail.eventType)],
        ['STATUS', detail.status || '--'],
        ['ATTEMPTS', String(detail.attemptCount || 0)],
        ['LAST HTTP', detail.lastHttpStatus ? String(detail.lastHttpStatus) : '--'],
        ['CREATED (UTC)', formatUtcTimestamp(detail.createdAt)],
        ['DELIVERED (UTC)', detail.deliveredAt ? formatUtcTimestamp(detail.deliveredAt) : '--'],
        ['NEXT ATTEMPT', detail.nextAttemptAt ? formatUtcTimestamp(detail.nextAttemptAt) : '--'],
        ['LAST ERROR', detail.lastError || 'None']
      ];

      for (const [k, v] of metaRows) {
        metaGrid.appendChild(el('div', { className: 'detail-meta-cell' }, [
          el('span', { className: 'detail-meta-label', text: k }),
          el('span', { className: 'detail-meta-val', text: v })
        ]));
      }

      const attempts = Array.isArray(detail.attempts) ? detail.attempts : [];
      if (attempts.length === 0) {
        attemptsEmpty.hidden = false;
      } else {
        for (const att of attempts) {
          const httpPart = att.httpStatus !== null && att.httpStatus !== undefined
            ? `HTTP ${att.httpStatus}`
            : 'NO HTTP';
          attemptsList.appendChild(el('div', { className: 'attempt-row' }, [
            el('div', { className: 'attempt-row-top' }, [
              el('div', { className: 'feed-item-tags' }, [
                el('span', { className: 'mono-tag mono-num', text: `#${att.attemptNumber}` }),
                buildStatusBadge(att.outcome, formatEnumLabel(att.outcome)),
                el('span', { className: 'mono-num', text: httpPart }),
                el('span', { className: 'mono-num mono-muted', text: formatMs(att.durationMs) })
              ]),
              el('span', { className: 'mono-muted mono-num', text: formatUtcTimestamp(att.attemptedAt) })
            ]),
            att.errorMessage ? el('div', { className: 'attempt-error', text: att.errorMessage }) : null
          ]));
        }
      }

      replayBtn.hidden = detail.status !== 'DEAD';
      replayBtn.disabled = state.replayingIds.has(detail.id);
    } catch (err) {
      errBox.textContent = err.message || 'Unable to load notification details';
      errBox.hidden = false;
    }
  }

  // =========================================================================
  // Rail Tabs & Event Binding
  // =========================================================================

  function switchRailTab(tabName) {
    state.activeRailTab = tabName;
    const tabs = [
      ['incidents', 'tab-btn-incidents', 'panel-incidents'],
      ['outbox', 'tab-btn-outbox', 'panel-outbox'],
      ['stream', 'tab-btn-stream', 'panel-stream']
    ];
    for (const [name, btnId, panelId] of tabs) {
      const active = name === tabName;
      const btn = $(btnId);
      const panel = $(panelId);
      btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-selected', active ? 'true' : 'false');
      panel.hidden = !active;
    }
  }

  function installDialogFallbacks() {
    const dialogs = document.querySelectorAll('dialog');

    for (const dialog of dialogs) {
      dialog.addEventListener('close', () => {
        dialog.returnValue = '';
      });
    }

    // Progressive enhancement fallback for browsers without native closedby="any"
    if (!('closedBy' in HTMLDialogElement.prototype)) {
      const outside = (e, dialog) => {
        const r = dialog.getBoundingClientRect();
        return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
      };
      for (const dialog of document.querySelectorAll('dialog[closedby="any"]')) {
        let pressedOutside = false;
        dialog.addEventListener('pointerdown', (e) => {
          pressedOutside = outside(e, dialog);
        });
        dialog.addEventListener('pointerup', (e) => {
          if (pressedOutside && outside(e, dialog)) {
            dialog.close();
          }
          pressedOutside = false;
        });
      }
    }
  }

  function bindEvents() {
    // Top bar
    $('stream-indicator').addEventListener('click', () => switchRailTab('stream'));
    $('btn-apikey').addEventListener('click', openApiKeyDialog);
    $('btn-banner-apikey').addEventListener('click', openApiKeyDialog);
    $('btn-refresh').addEventListener('click', () => refreshAll(true));
    $('btn-register-service').addEventListener('click', () => openServiceDialog(null));
    $('btn-empty-register').addEventListener('click', () => openServiceDialog(null));

    // Service registry filters
    $('service-search').addEventListener('input', (e) => {
      state.serviceSearch = e.target.value || '';
      renderServicesTable();
    });

    $('enabled-filter').addEventListener('change', (e) => {
      state.serviceEnabledFilter = e.target.value;
      renderServicesTable();
    });

    $('status-filter-group').addEventListener('click', (e) => {
      const btn = e.target.closest('button[data-status-filter]');
      if (!btn) return;
      state.serviceStatusFilter = btn.dataset.statusFilter;
      for (const tab of $('status-filter-group').querySelectorAll('button[data-status-filter]')) {
        const active = tab === btn;
        tab.classList.toggle('is-active', active);
        tab.setAttribute('aria-selected', active ? 'true' : 'false');
      }
      renderServicesTable();
    });

    // Inspector controls
    $('window-selector').addEventListener('click', (e) => {
      const btn = e.target.closest('button[data-window]');
      if (!btn) return;
      state.analyticsWindow = btn.dataset.window;
      for (const b of $('window-selector').querySelectorAll('button[data-window]')) {
        b.classList.toggle('is-active', b === btn);
      }
      refreshSelectedServiceInspector();
    });

    $('inspector-probe-btn').addEventListener('click', () => {
      const svc = state.services.find((s) => s.id === state.selectedServiceId);
      if (svc) handleProbeNow(svc);
    });

    $('inspector-edit-btn').addEventListener('click', () => {
      const svc = state.services.find((s) => s.id === state.selectedServiceId);
      if (svc) openServiceDialog(svc);
    });

    $('inspector-close-btn').addEventListener('click', closeInspector);

    // Rail tabs
    for (const btn of document.querySelectorAll('button[data-rail-tab]')) {
      btn.addEventListener('click', () => switchRailTab(btn.dataset.railTab));
    }

    // Incident filters
    $('incident-scope-group').addEventListener('click', (e) => {
      const btn = e.target.closest('button[data-incident-scope]');
      if (!btn) return;
      state.incidentScope = btn.dataset.incidentScope;
      for (const b of $('incident-scope-group').querySelectorAll('button[data-incident-scope]')) {
        b.classList.toggle('is-active', b === btn);
      }
      refreshIncidents();
    });

    $('incident-severity-filter').addEventListener('change', (e) => {
      state.incidentSeverity = e.target.value;
      refreshIncidents();
    });

    // Outbox filters
    $('outbox-status-group').addEventListener('click', (e) => {
      const btn = e.target.closest('button[data-outbox-status]');
      if (!btn) return;
      state.outboxStatus = btn.dataset.outboxStatus;
      for (const b of $('outbox-status-group').querySelectorAll('button[data-outbox-status]')) {
        b.classList.toggle('is-active', b === btn);
      }
      refreshNotifications();
    });

    // Stream controls
    $('btn-stream-reconnect').addEventListener('click', () => {
      sseRetryAttempt = 0;
      connectSseStream();
    });

    $('btn-stream-clear').addEventListener('click', () => {
      state.streamEvents = [];
      renderStreamFeed(false);
    });

    // Service modal
    $('service-form').addEventListener('submit', handleServiceFormSubmit);
    $('btn-service-cancel').addEventListener('click', () => $('service-dialog').close('cancel'));
    $('btn-service-x').addEventListener('click', () => $('service-dialog').close('cancel'));

    // Delete modal
    $('btn-delete-cancel').addEventListener('click', () => $('delete-dialog').close('cancel'));
    $('btn-delete-x').addEventListener('click', () => $('delete-dialog').close('cancel'));
    $('btn-delete-confirm').addEventListener('click', handleConfirmDelete);

    // API Key modal
    $('apikey-form').addEventListener('submit', handleApiKeySubmit);
    $('btn-apikey-clear').addEventListener('click', handleApiKeyClear);
    $('btn-apikey-cancel').addEventListener('click', () => $('apikey-dialog').close('cancel'));
    $('btn-apikey-x').addEventListener('click', () => $('apikey-dialog').close('cancel'));

    // Notification detail modal
    $('btn-notification-close').addEventListener('click', () => $('notification-dialog').close('close'));
    $('btn-notification-x').addEventListener('click', () => $('notification-dialog').close('close'));
    $('btn-notification-replay').addEventListener('click', () => {
      if (state.activeNotificationDetail) {
        handleReplayNotification(state.activeNotificationDetail.id);
      }
    });

    // Operator keyboard shortcuts
    document.addEventListener('keydown', (e) => {
      const openModal = document.querySelector('dialog[open]');
      if (openModal) return;

      const tag = (e.target && e.target.tagName) || '';
      const inField = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || e.target.isContentEditable;

      if (e.key === '/' && !inField && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        $('service-search').focus();
      } else if (e.key === 'r' && !inField && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        refreshAll(true);
      } else if (e.key === 'n' && !inField && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        openServiceDialog(null);
      } else if (e.key === 'Escape' && !inField && state.selectedServiceId) {
        closeInspector();
      }
    });

    window.addEventListener('beforeunload', stopSseStream);
  }

  // =========================================================================
  // Bootstrap
  // =========================================================================

  function init() {
    installDialogFallbacks();
    updateApiKeyIndicator();
    bindEvents();
    refreshAll(false);
    connectSseStream();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
