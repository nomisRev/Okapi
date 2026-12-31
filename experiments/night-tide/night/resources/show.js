'use strict';

const $ = id => document.getElementById(id);
const money = cents => '€' + (cents / 100).toFixed(2);
const svg = 'http://www.w3.org/2000/svg';
for (let i = 0; i < 17; i++) {
  const ring = document.createElementNS(svg, 'circle');
  ring.setAttribute('cx', 300);
  ring.setAttribute('cy', 413);
  ring.setAttribute('r', 158 + i * 4);
  $('grooves').append(ring);
}
for (let i = 0; i < 34; i++) {
  const wave = document.createElementNS(svg, 'use');
  wave.setAttribute('href', '#wave');
  wave.setAttribute('transform', 'translate(' + 48 * Math.sin(i / 5) + ' ' + (437 + i * 5.3) + ')');
  wave.setAttribute('stroke-width', 1.5 + .8 * Math.cos(i / 3));
  $('water').append(wave);
}

let listing, stock, busy = false, live = false;
let seats = Number.parseInt(sessionStorage.getItem('seats'), 10) || 1;
const limit = () => Math.min(stock?.remaining ?? 0, 4);
const note = message => { $('note').textContent = message; };
const choose = n => {
  seats = Math.max(1, Math.min(n, limit()));
  sessionStorage.setItem('seats', seats);
  render();
};

function render() {
  const ticket = listing?.ticket;
  const held = ticket?.expiresAt != null;
  const buyer = listing?.buyer;
  const sold = stock?.remaining === 0;
  $('live').classList.toggle('on', live);
  $('live').textContent = live ? stock.remaining + ' left' : 'Connecting…';
  $('user').textContent = buyer ?? '';
  $('login').hidden = !!buyer;
  $('logout').hidden = !buyer;
  $('heading').textContent = held ? 'Tickets on hold' : ticket ? 'Booking confirmed' : 'General admission';
  $('select').hidden = !!ticket;
  $('receipt').hidden = !ticket;
  $('release').hidden = !held;
  $('release').disabled = busy;
  $('hint').textContent = held ? 'Confirm before the timer ends. No payment required.'
    : ticket ? 'Your booking is saved to this demo account.'
    : 'Up to four tickets per account · No payment required';
  $('count').value = seats;
  $('less').disabled = busy || seats <= 1;
  $('more').disabled = busy || seats >= limit();
  $('price').textContent = listing ? money(listing.price) + ' per ticket' : 'Loading price…';
  $('total').textContent = listing ? money(ticket?.cents ?? listing.price * seats) : '—';
  if (ticket) {
    $('summary').textContent = buyer + ' · ' + ticket.seats + (ticket.seats === 1 ? ' ticket' : ' tickets');
    if (held) countdown();
    else $('expires').textContent = 'Booking NT–' + ticket.key;
  }
  $('action').disabled = busy || (!!listing && !ticket && (!live || sold));
  $('action').textContent = busy ? 'Please wait…' : !listing ? 'Retry'
    : held ? 'Confirm booking →' : ticket ? 'Print ticket'
    : sold ? 'Sold out' : buyer ? 'Hold tickets →' : 'Sign in to book →';
}

async function refresh() {
  const response = await fetch('/api/show');
  if (!response.ok) throw new Error('Listing unavailable');
  listing = await response.json();
}

async function work(task) {
  if (busy) return;
  busy = true;
  note('');
  render();
  try {
    await task();
  } catch {
    listing = null;
    note('Could not reach the box office. Retry to check your booking.');
  } finally {
    busy = false;
    render();
  }
}

async function change(action) {
  const path = '/api/holds' + (action ? '/' + listing.ticket.key + '/' + action : '');
  const response = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: action ? null : JSON.stringify({ seats })
  });
  if (response.status === 401) {
    listing.buyer = listing.ticket = null;
    note('Your session expired. Sign in again.');
  } else if (response.status === 409 || response.status === 404) {
    await refresh();
    note('Availability changed. Check your selection and try again.');
  } else if (!response.ok) {
    throw new Error('Checkout unavailable');
  } else if (action === 'release') {
    listing.ticket = null;
    note('Tickets released.');
  } else if (action === 'confirm') {
    const result = await response.json();
    listing.ticket = result.ticket;
    if (result.expired) note('That hold expired. Please check your selection.');
  } else {
    listing.ticket = await response.json();
  }
}

function countdown() {
  const ticket = listing?.ticket;
  if (!ticket?.expiresAt) return;
  const seconds = Math.max(0, Math.ceil((ticket.expiresAt - Date.now()) / 1000));
  $('expires').textContent = 'Held for ' + Math.floor(seconds / 60) + 'm ' + String(seconds % 60).padStart(2, '0') + 's';
  if (seconds === 0 && !busy) work(async () => {
    await refresh();
    if (!listing.ticket) note('Your hold expired. You can choose tickets again.');
  });
}

// Each connection starts with a full snapshot. Keep partial lines across UTF-8 chunks.
async function watch() {
  while (true) {
    const controller = new AbortController();
    try {
      const response = await fetch('/api/live', { signal: controller.signal });
      if (!response.ok) throw new Error('No stream');
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
      let pending = '';
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        const lines = (pending + value).split('\n');
        pending = lines.pop();
        for (const line of lines) {
          if (!line.trim()) continue;
          stock = JSON.parse(line);
          live = true;
          choose(seats);
        }
      }
    } catch {
      // The next connection also recovers changes missed during a disconnect.
    } finally {
      controller.abort();
      live = false;
      render();
    }
    await new Promise(resolve => setTimeout(resolve, 1800));
  }
}

$('help').onclick = () => document.querySelector('dialog').showModal();
$('less').onclick = () => choose(seats - 1);
$('more').onclick = () => choose(seats + 1);
$('release').onclick = () => work(() => change('release'));
$('action').onclick = () => {
  if (!listing) return work(refresh);
  if (!listing.buyer) return location.assign('/login');
  if (!listing.ticket) return work(() => change());
  if (listing.ticket.expiresAt) return work(() => change('confirm'));
  window.print();
};
window.addEventListener('pageshow', event => { if (event.persisted) work(refresh); });
window.addEventListener('focus', () => { if (listing) work(refresh); });
setInterval(countdown, 1000);
work(refresh);
watch();
