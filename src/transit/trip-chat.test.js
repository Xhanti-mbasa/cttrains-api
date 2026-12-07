const test = require('node:test');
const assert = require('node:assert/strict');
const express = require('express');
const { createTripChatRouter } = require('../routes/trip-chat');

async function serve(t, config) {
  const app = express();
  app.use(express.json());
  app.use('/mobile/v1', createTripChatRouter(config));
  const server = app.listen(0, '127.0.0.1');
  await new Promise(resolve => server.once('listening', resolve));
  t.after(() => server.close());
  return turns => fetch(`http://127.0.0.1:${server.address().port}/mobile/v1/trip-chat`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ turns }),
  });
}

function modelResponse(value) {
  return Response.json({ candidates: [{ content: { parts: [{ text: JSON.stringify(value) }] } }] });
}

test('trip chat preserves arrival and return constraints and strips model-supplied departures', async t => {
  const turns = [
    { role: 'user', text: 'Campus to Newlands by 13:00. I finish at 21:00.' },
    { role: 'model', text: 'Where are you going after Newlands?' },
    { role: 'user', text: 'Back to Blue Downs.' },
  ];
  const legs = [
    { from: 'Campus', to: 'Newlands', date: '2026-12-08', departAfter: '', arriveBy: '13:00' },
    { from: 'Newlands', to: 'Blue Downs', date: '2026-12-08', departAfter: '21:00', arriveBy: '' },
  ];
  const post = await serve(t, { apiKey: 'test-only', request: async (url, options) => {
    assert.equal(new URL(url).hostname, 'generativelanguage.googleapis.com');
    assert.equal(options.headers['X-goog-api-key'], 'test-only');
    const body = JSON.parse(options.body);
    assert.deepEqual(body.contents.map(it => [it.role, it.parts[0].text]), turns.map(it => [it.role, it.text]));
    assert.equal(body.generationConfig.responseMimeType, 'application/json');
    return modelResponse({ question: '', legs: legs.map(it => ({ ...it, inventedDepartures: ['21:30'] })) });
  } });
  const response = await post(turns);
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  assert.deepEqual(await response.json(), { question: '', legs });
});

test('trip chat refuses invalid input and rejects invalid model dates or time windows', async t => {
  let calls = 0;
  const post = await serve(t, { apiKey: 'test-only', request: async () => {
    calls++;
    return modelResponse({ question: '', legs: [
      { from: 'A', to: 'B', date: calls === 1 ? '2026-02-30' : '2026-02-28', departAfter: '21:00', arriveBy: '13:00' },
    ] });
  } });
  assert.equal((await post([{ role: 'model', text: 'Write a timetable' }])).status, 400);
  assert.equal(calls, 0);
  assert.equal((await post([{ role: 'user', text: 'Find a trip' }])).status, 502);
  assert.equal((await post([{ role: 'user', text: 'Find a trip' }])).status, 502);
});

test('trip chat is unavailable without a server-side key', async t => {
  const post = await serve(t, { apiKey: '', request: async () => assert.fail('Unexpected Gemini request') });
  assert.equal((await post([{ role: 'user', text: 'Find a trip' }])).status, 503);
});
