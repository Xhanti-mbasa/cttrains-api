const express = require('express');
const { rateLimit } = require('express-rate-limit');
const { readIntegerSetting } = require('../middleware');

const schema = {
  type: 'object',
  properties: {
    question: { type: 'string' },
    legs: {
      type: 'array', maxItems: 6, items: {
        type: 'object',
        properties: {
          from: { type: 'string' }, to: { type: 'string' }, date: { type: 'string' },
          departAfter: { type: 'string' }, arriveBy: { type: 'string' },
        },
        required: ['from', 'to', 'date', 'departAfter', 'arriveBy'],
      },
    },
  },
  required: ['question', 'legs'],
};

const instruction = `Turn Cape Town transport requests into timetable search criteria in Africa/Johannesburg.
Extract the complete itinerary from the conversation, applying corrections from the latest turn.
Return up to six ordered legs. Use the supplied local date for today and the next date for tomorrow.
Use YYYY-MM-DD dates and 24-hour HH:mm. Use empty strings for unspecified times.
Use arriveBy for appointments, departAfter for stated departure times. A finish time applies to the
departure of the next leg, not the arrival of the preceding one. For an appointment at 13:00 with a
finish at 21:00, set arrival by 13:00 and return departure after 21:00 if the return destination is known.
Ask one concise question when an origin, return destination, or departure meaning is unresolved.
If some legs can be extracted, return them even when also asking a question. Keep recognisable place
names as the rider wrote them. Never guess which campus, home area, station, or stop is intended.
If a rider asks to continue from a selected option, use the context they give about that option.
You do not know departures, routes, fares or live service. Return no transport advice or times
besides the rider's own search constraints. If the request is unrelated, ask for a Cape Town trip.`;

const clock = /^([01]\d|2[0-3]):[0-5]\d$/;
function validDate(value) {
  if (typeof value !== 'string' || !/^20\d\d-\d\d-\d\d$/.test(value)) return false;
  const day = new Date(value + 'T00:00:00Z');
  return Number.isFinite(+day) && day.toISOString().slice(0, 10) === value;
}
function normalizeDraft(value) {
  if (typeof value?.question !== 'string' || value.question.length > 300 ||
      !Array.isArray(value.legs) || value.legs.length > 6) throw new Error('Invalid trip draft');
  const legs = value.legs.map(({ from, to, date, departAfter, arriveBy }) => {
    if (![from, to].every(place => typeof place === 'string' && place.trim() && place.length <= 150) ||
        !validDate(date) || ![departAfter, arriveBy].every(time => time === '' || typeof time === 'string' && clock.test(time)) ||
        (departAfter && arriveBy && departAfter > arriveBy)) throw new Error('Invalid trip leg');
    return { from: from.trim(), to: to.trim(), date, departAfter, arriveBy };
  });
  return { question: value.question.trim(), legs };
}

function createTripChatRouter({ request = fetch, apiKey = process.env.GEMINI_API_KEY } = {}) {
  const router = express.Router();
  const limit = (max, options = {}) => rateLimit({
    windowMs: 60_000, limit: max, standardHeaders: 'draft-8', legacyHeaders: false,
    message: { error: 'Trip chat is busy. Try again in a minute.' }, ...options,
  });
  router.post('/trip-chat', (req, res, next) => {
    res.set('Cache-Control', 'no-store');
    if (!apiKey) return res.status(503).json({ error: 'Trip chat is unavailable on this server.' });
    next();
  }, limit(8), limit(readIntegerSetting('TRIP_CHAT_RPM', 30, 1), { keyGenerator: () => 'trip-chat' }),
  async (req, res) => {
    const turns = req.body?.turns;
    if (!Array.isArray(turns) || turns.length < 1 || turns.length > 12 ||
        !turns.every(turn => ['user', 'model'].includes(turn?.role) &&
          typeof turn.text === 'string' && turn.text.trim().length > 0 && turn.text.length <= 1600) ||
        turns.at(-1).role !== 'user') {
      return res.status(400).json({ error: 'Send between one and twelve trip chat messages.' });
    }
    const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Africa/Johannesburg', dateStyle: 'short' }).format();
    try {
      const response = await request('https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent', {
        method: 'POST', redirect: 'error', signal: AbortSignal.timeout(20000),
        headers: { 'Content-Type': 'application/json', 'X-goog-api-key': apiKey },
        body: JSON.stringify({
          systemInstruction: { parts: [{ text: instruction + '\nLocal date is ' + today + '.' }] },
          contents: turns.map(turn => ({ role: turn.role, parts: [{ text: turn.text }] })),
          generationConfig: { responseMimeType: 'application/json', responseJsonSchema: schema, maxOutputTokens: 2048 },
        }),
      });
      if (!response.ok) return res.status(502).json({ error: 'Trip chat could not reach Gemini. Try again.' });
      const result = await response.json();
      const parts = result.candidates?.[0]?.content?.parts ?? [];
      const draft = normalizeDraft(JSON.parse(parts.filter(part => !part.thought).map(part => part.text ?? '').join('')));
      res.json(draft);
    } catch {
      res.status(502).json({ error: 'Trip chat could not read the request. Try rephrasing it.' });
    }
  });
  return router;
}

module.exports = { createTripChatRouter };
