'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');

test('all inline dashboard JavaScript parses as valid JavaScript', () => {
  const scripts = [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)]
    .filter(([, attributes]) => !/\bsrc\s*=/i.test(attributes))
    .map(([, , source]) => source);
  assert.ok(scripts.length > 0, 'dashboard contains inline JavaScript');
  scripts.forEach((source, index) => {
    assert.doesNotThrow(
      () => new vm.Script(source, {filename: 'dashboard-inline-' + (index + 1) + '.js'}),
      'inline dashboard script ' + (index + 1) + ' parses',
    );
  });
});
assert.match(html, /controlSupported:'Available'/, 'available capabilities use a neutral availability label');
assert.match(html, /controlSupported:'Dostępne'/, 'Polish availability label is neutral');
assert.match(html, /controlUnavailable:'Unavailable'/, 'unavailable capabilities do not imply an Android-version limitation');
assert.match(html, /controlUnavailable:'Niedostępne'/, 'Polish unavailable label is generic');
const start = html.indexOf('async function updateRouterEventHistory()');
const end = html.indexOf('\nasync function pollRouterTraffic()', start);
assert.ok(start >= 0 && end > start, 'Router event renderer is present');
const source = html.slice(start, end);

const copy = {
  en: {
    eventHistory: 'Recent network events',
    noNetworkEvents: 'No network changes recorded yet.',
    eventHistoryFailed: 'Network event history is temporarily unavailable.',
    networkEventsService: 'Network-state events are collected while the server service is running.',
    trafficSamplingDashboard: 'Byte-rate samples are collected while the Router dashboard polls.',
    eventHistoryStorage: 'History is stored in app-private storage and cleared when app data is cleared.',
  },
  pl: {
    eventHistory: 'Ostatnie zdarzenia sieciowe',
    noNetworkEvents: 'Nie zarejestrowano jeszcze zmian sieci.',
    eventHistoryFailed: 'Historia zdarzeń sieciowych jest tymczasowo niedostępna.',
    networkEventsService: 'Zmiany stanu sieci są rejestrowane, gdy działa usługa serwera.',
    trafficSamplingDashboard: 'Próbki prędkości transferu są zbierane podczas odświeżania panelu Router.',
    eventHistoryStorage: 'Historia jest zapisywana w prywatnych danych aplikacji i usuwana po wyczyszczeniu jej danych.',
  },
};

async function render(response, locale = 'en', failure = false) {
  const target = {innerHTML: ''};
  const calls = [];
  const context = vm.createContext({
    document: {querySelector: selector => selector === '#routerEventHistory' ? target : null},
    routerText: () => copy[locale],
    esc: value => String(value ?? '').replace(/[&<>"']/g, ch => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    })[ch]),
    api: async route => {
      calls.push(route);
      if (failure) throw new Error('offline');
      return response;
    },
    Date,
    Number,
  });
  await vm.runInContext(source + '\nupdateRouterEventHistory();', context);
  return {html: target.innerHTML, calls};
}

test('Router event history renders service callback identifiers and escapes untrusted event text', async () => {
  const result = await render({retentionLimit: 100, items: [{
    type: 'NETWORK_AVAILABLE',
    networkKey: 'android-network-a1',
    interfaceName: null,
    observedAtEpochMs: 1760000000000,
    message: '<img src=x onerror=alert(1)>',
  }]});
  assert.deepEqual(result.calls, ['router/v1/events']);
  assert.match(result.html, /NETWORK AVAILABLE/);
  assert.match(result.html, /android-network-a1/);
  assert.match(result.html, /&lt;img src=x onerror=alert\(1\)&gt;/);
  assert.doesNotMatch(result.html, /<img src=x/);
  assert.match(result.html, /server service is running/);
  assert.match(result.html, /dashboard polls/);
});

test('Router event history uses Polish copy and handles an empty history', async () => {
  const result = await render({retentionLimit: 100, items: []}, 'pl');
  assert.match(result.html, /Ostatnie zdarzenia sieciowe/);
  assert.match(result.html, /Nie zarejestrowano jeszcze zmian sieci/);
  assert.match(result.html, /działa usługa serwera/);
  assert.match(result.html, /panelu Router/);
});

test('Router event history shows a localized fallback when the API is unavailable', async () => {
  const result = await render({}, 'pl', true);
  assert.match(result.html, /Ostatnie zdarzenia sieciowe/);
  assert.match(result.html, /Historia zdarzeń sieciowych jest tymczasowo niedostępna/);
});
