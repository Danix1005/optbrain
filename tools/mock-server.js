// Тестовий сервер, що імітує API Brain: node tools/mock-server.js
// Дані вигадані. Дозволяє перевіряти дії без реальних замовлень.
// Логін test, пароль test: повний доступ. Логін limited, пароль test: користувач,
// якому Brain на список замовлень і більшість звітів відповідає помилкою 34, а каталог, кошик, доставку
// і звіт «Замовлення (логістика)» показує.
// Сайт (вхід усередині додатка) імітує mock-site.js: логін test, пароль test.
// Кошик, як у Brain: один на користувача API, а кожен вхід на сайт має власний список і записує його поверх. Керування:
//   /mock/browser?put=1004:2   додає товар на сайті в «іншому браузері»; без put лише відкриває там сторінку
//   /mock/refuse?id=1003       Brain приймає запит, але цього товару в кошик не кладе; без id вимикає
//   /mock/lose?on=1            замовлення створюється, але відповідь губиться; ?on=0 вимикає
//   /mock/lose?on=action       бронювання й відвантаження виконуються, але відповідь губиться
//   /mock/lose?on=cart         зміна кошика виконується, але відповідь губиться; ?on=cart-skip не виконується; ?on=cart-blind виконується,
//                              а прочитати кошик теж не вдається
//   /mock/deny?on=1            бронювати й відвантажувати через API не можна (помилка 34); ?on=0 вимикає
//   /mock/stale?on=1           після бронювання, відвантаження чи загубленого створення список замовлень відповідає помилкою 45; ?on=0 вимикає
//   /mock/slow?ms=4000         відповідь на створення замовлення затримується; ms=0 вимикає
//   /mock/hide?on=1            нових замовлень не видно ні в API, ні на сайті; ?on=0 вимикає
//   /mock/price?x=1.1          ціни в кошику змінилися в стільки разів; x=1 повертає
//   /mock/accounting?on=1      Brain створює чернетки одразу з бухобліком; ?on=0 вимикає
//   /mock/race?put=1004:1      сайт встигає замінити кошик цим товаром за мить до наступного замовлення (один раз)
//   /mock/order?id=26000099&status=Закрите&amount=5  змінює замовлення так, ніби це зробили на сайті
//   /mock/today?on=1           бронювати можна лише до кінця дня, хоч яку дату просити; ?on=0 вимикає
//   /mock/dirs?address=2        на сайті додали адресу доставки: тепер їх дві; ?targets=0 — Brain не повертає жодного способу доставки, ?targets=1 повертає
//   /mock/xls?ms=20000         файл Excel готується стільки мілісекунд; ms=0 вимикає
//   /mock/password?on=1        пароль на сайті змінено: старий вхід не приймається; ?on=0 вимикає
const http = require('http');
const site = require('./mock-site');
const pad = n => String(n).padStart(2, '0');
const day = (shift = 0) => { const d = new Date(Date.now() + shift * 864e5); return d; };
const dmy = d => `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()}`;
const ymd = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} 10:15:00`;

const names = ['Ноутбук тестовий 15.6" FHD, 16 ГБ, SSD 512 ГБ', 'Монітор тестовий 27" IPS 100 Гц', 'Миша бездротова тестова',
  'Клавіатура механічна тестова', 'SSD тестовий 1 ТБ NVMe', 'Маршрутизатор тестовий Wi-Fi 6'];
const usd = [612.4, 148.9, 11.25, 47.6, 71.3, 39.95];
const products = Array.from({ length: 120 }, (_, i) => {
  const k = i % 6, p = usd[k] + Math.floor(i / 6);
  // Артикул виробника буває схожий на код Brain, як у товару 1008.
  return { productID: 1000 + i, product_code: 'U' + String(200000 + i).padStart(7, '0'), articul: i === 8 ? 'SM157236' : 'TST-' + (100 + i), name: `${names[k]} #${i + 1}`,
    brief_description: 'Короткий опис', description: '<p>Повний опис <b>тестового</b> товару.</p>', warranty: '24', is_archive: false,
    price: i === 5 ? '0.00' : p.toFixed(2), price_uah: i === 5 ? '0.00' : (p * 42).toFixed(2), retail_price_uah: (p * 50).toFixed(2),
    quantity_package_sale: 0, reservation_limit: 0, non_returnable: i % 4 === 0 ? 1 : 0, categoryID: i % 2 ? 21 : 12,
    options: [{ name: 'Виробник', value: 'Test' }, { name: 'Гарантія, міс', value: '24' }] };
});
// quotation API теж називає рахунком, але фільтр type=invoice його не віддає.
const types = { new: 'Чернетка', invoice: 'Рахунок', quotation: 'Рахунок', reserved: 'Бронь', ordered: 'Відвантаження', prepaid: 'Відвантаження по передоплаті', preordered: 'Попереднє замовлення' };
let nextId = 26000100; // вісім цифр, як у Brain: у документах перед ними стоїть 40-
// Як у Brain: amount і price — сума замовлення, actual_amount і actual_price — скільки той самий товар коштував би зараз.
// Про закриття каже лише status: closed у закритих замовлень порожній або "0". shipingdate є завжди. Справжня вона лише в того,
// що вже поїхало: тоді терміни в товарах порожні. В інших це умовний час, "якби відвантажити зараз", найпізніший із термінів
// у товарах, а зрідка 1970 рік.
function order(kind, shift, lines, extra = {}) {
  const now = shift < 0 ? 0.95 : 1, sent = ['Відвантажене', 'Частково відвантажене'].includes(extra.status);
  const items = lines.map(([i, q]) => ({ productID: String(products[i].productID), quantity: String(q), price: products[i].price_uah,
    actual_price: (products[i].price_uah * now).toFixed(2), invoice_price: '0.00', reservedquantity: kind === 'reserved' ? String(q) : '0', delivery_time: sent ? '' : dmy(day(2)) + ' 16:25' }));
  const total = key => +items.reduce((s, x) => s + x.quantity * x[key], 0).toFixed(2), amount = total('price');
  return { orderID: String(nextId++), kind, date: day(shift), status: kind === 'ordered' ? 'Логістика' : 'Нове', currency: 'UAH',
    quantity: lines.reduce((s, l) => s + l[1], 0), amount, actual_amount: total('actual_price'), addressID: '128', targetID: '4',
    reserveddate: kind === 'reserved' ? dmy(day(1)) : '', reservedquantity: kind === 'reserved' ? lines.reduce((s, l) => s + l[1], 0) : 0,
    shipingdate: sent ? dmy(day(shift)) + ' 16:00' : dmy(day(2)) + ' 16:25', accounting: '0', closed: null, items,
    comments: [{ publication_time: ymd(day(shift)), author: 'Веб-автомат', text: 'Тестовий коментар\n------------------------\n' }], ...extra };
}
const kinds = ['new', 'reserved', 'ordered', 'invoice', 'ordered'];
const orders = Array.from({ length: 70 }, (_, i) => order(kinds[i % 5], -Math.floor(i / 3), [[i % 6 === 5 ? 0 : i % 6, 1 + i % 3], [(i + 7) % 24 || 1, 2]],
  { 6: { status: 'Закрите', closed: '0' }, 7: { status: 'Виконаний', shipingdate: dmy(day(4)) + ' 16:15', closed: '0' }, 8: { kind: 'quotation', status: 'Сформований рахунок' },
    9: { status: 'Відвантажене' }, 12: { status: 'Частково відвантажене' }, 13: { status: 'Закрите', shipingdate: '01.01.1970 00:00' } }[i]));
orders.forEach((o, i) => { o.orderID = String(26000099 - i); }); // новіші мають більший номер
nextId = 26000100;
orders[1].items[0].delivery_time = 'blocked';
let cart = [];
let browser = [], refused = '', lose = '', deny = false, stale = '', slow = 0, hide = 0, rate = 1, accounting = '0', race = null, changed = false, today = false, addressCount = 1, blind = false, noTargets = false, xls = 0; // стан для /mock/…
const box = { get: () => cart, set: v => { cart = v.map(c => ({ ...c })); } };
const gone = p => p.productID % 7 === 0;
/** Наявність Brain віддає лише в картці товару. Коли товару немає, там порожні масиви. */
const withStock = p => ({ ...p, stocks: gone(p) ? [] : [1], available: gone(p) || p.productID % 5 === 0 ? [] : { 1: 2, 58: 3 },
  stocks_expected: gone(p) ? [] : { 19: `${ymd(day(3)).slice(0, 10)} 05:30:00`, 29: `${ymd(day(1)).slice(0, 10)} 14:00:00` } });
/** Як у документації products: голий текст шукається цілим рядком, а JSON {"and":["a",{"or":["b","c"]}]} — окремими словами. */
const searched = (text, field) => {
  let rule; try { rule = JSON.parse(text); } catch { rule = text; }
  const match = r => r && r.and ? r.and.every(match) : r && r.or ? r.or.some(match) : field.includes(String(r).toLowerCase());
  return match(rule && typeof rule === 'object' ? rule : text);
};
const reportAt = {};
let session = Date.now(); // щоб після перезапуску SID не повторювались
let sessions = {}; // SID -> логін

http.createServer((req, res) => {
  let body = '';
  req.on('data', c => body += c).on('end', () => {
    const u = new URL(req.url, 'http://x'), q = u.searchParams, f = new URLSearchParams(body);
    const s = decodeURIComponent(u.pathname).split('/').filter(Boolean);
    console.log(req.method, u.pathname + u.search, s[0] === 'auth' ? '' : body ? decodeURIComponent(body) : '');
    if (s[0] === 'mock') {
      if (s[1] === 'browser') { if (q.get('put')) { const [productID, quantity] = q.get('put').split(':'); browser = browser.filter(c => c.productID != productID); if (+quantity) browser.push({ productID, quantity, comment: '' }); } box.set(browser); }
      if (s[1] === 'refuse') refused = q.get('id') || '';
      if (s[1] === 'lose') { lose = q.get('on') || ''; blind = false; }
      if (s[1] === 'price') rate = +q.get('x') || 1;
      if (s[1] === 'accounting') accounting = q.get('on') === '1' ? '1' : '0';
      if (s[1] === 'stale') stale = q.get('on') === '1' ? 'armed' : '';
      if (s[1] === 'slow') slow = +q.get('ms') || 0;
      if (s[1] === 'deny') deny = q.get('on') === '1';
      if (s[1] === 'hide') hide = q.get('on') === '1' ? orders.length : 0;
      if (s[1] === 'race') { const [productID, quantity] = q.get('put').split(':'); race = [{ productID, quantity, comment: '' }]; }
      if (s[1] === 'today') today = q.get('on') === '1';
      if (s[1] === 'dirs') { if (q.has('address')) addressCount = +q.get('address'); if (q.has('targets')) noTargets = q.get('targets') === '0'; }
      if (s[1] === 'xls') xls = +q.get('ms') || 0;
      if (s[1] === 'order') { const { id, ...set } = Object.fromEntries(q); Object.assign(orders.find(o => o.orderID === id) || {}, set); }
      if (s[1] === 'password') { changed = q.get('on') === '1'; sessions = {}; }
      return res.end(JSON.stringify({ cart, orders: orders.length, last: (({ orderID, kind, reserveddate, shipingdate, accounting, quantity }) => ({ orderID, kind, reserveddate, shipingdate, accounting, quantity }))(orders[0]) }));
    }
    const seen = hide ? orders.slice(-hide) : orders;
    if (site(req, res, u, f, seen, products, box)) return;
    const send = o => { res.setHeader('Content-Type', 'application/json'); res.end(JSON.stringify(o)); };
    const ok = (result, extra) => send({ status: 1, ...(result === undefined ? {} : { result }), ...extra });
    const err = (c, m = 'mock error') => send({ status: 0, error_code: c, error_message: m });
    if (s[0] === 'expire') { sessions = {}; return ok(1); }
    if (s[0] === 'auth') {
      const login = f.get('login');
      if (!['test', 'limited'].includes(login)) return err(58, 'Incorrect emailPhone or password');
      if (changed || f.get('password') !== '098f6bcd4621d373cade4e832627b4f6') return err(6, 'Incorrect login or password');
      const id = `sid${++session}`; sessions[id] = login; return ok(id);
    }
    const user = sessions[s.pop()];
    if (!user) return err(5, 'Session identifier is outdate');
    if (s[0] === 'logout') { delete sessions[u.pathname.split('/').pop()]; return ok('1'); }
    if (user === 'limited' && (s[0] === 'orders' || s[0] === 'report' && s[1] !== 'order_report_logistics')) return err(34, 'Not enough permissions. Connect to administrator.');
    const page = list => { const o = +q.get('offset') || 0; return { list: list.slice(o, o + (+q.get('limit') || 100)), count: list.length }; };
    const find = id => orders.find(o => o.orderID === id);
    const key = s.join('/');
    // Зміна кошика з загубленою відповіддю. cart-blind губить і читання кошика.
    if (lose === 'cart-skip' && (key === 'clear_cart' || req.method === 'POST' && ['order', 'order/delete'].includes(key))) return res.destroy();
    if (blind && req.method === 'GET' && key === 'order') return res.destroy();
    const cartDone = () => { if (!lose.startsWith('cart')) return ok('1'); blind = lose === 'cart-blind'; res.destroy(); };
    if (key === 'order' && req.method === 'GET') return ok(cart.map(c => { const p = products.find(p => p.productID == c.productID);
      return { productID: String(p.productID), product_code: p.product_code, articul: p.articul, quantity: String(c.quantity), comment: c.comment, price: (p.price * rate).toFixed(2), price_uah: (p.price_uah * rate).toFixed(2) }; }));
    if (key === 'order') { for (const r of JSON.parse(f.get('data'))) { cart = cart.filter(c => c.productID != r.productID); if (String(r.productID) !== refused) cart.push(r); } return cartDone(); }
    if (key === 'order/delete') { const d = JSON.parse(f.get('data')).map(r => String(r.productID)); cart = cart.filter(c => !d.includes(String(c.productID))); return cartDone(); }
    if (key === 'clear_cart') { cart = []; return cartDone(); }
    if (key === 'order/put') { if (race) { cart = race; race = null; } if (!cart.length) return err(46);
      const o = order('new', 0, cart.map(c => [c.productID - 1000, +c.quantity]), { targetID: f.get('targetID'), addressID: f.get('addressID') || '0', accounting });
      orders.unshift(o); cart = []; if (lose === '1') { if (stale) stale = 'on'; return res.destroy(); } return setTimeout(() => ok({ orderID: +o.orderID }), slow); }
    if (s[0] === 'order' && s[2]) { const o = find(s[1]); if (!o) return err(47); if (o.status === 'Закрите' || o.kind === 'ordered') return err(48);
      if (stale) stale = 'on';
      if (deny && s[2] !== 'close') return err(34, 'Not enough permissions. Connect to administrator.');
      const ok = (r, extra) => lose === 'action' ? res.destroy() : send({ status: 1, ...extra });
      if (s[2] === 'reserve') { o.kind = 'reserved'; o.reserveddate = today ? dmy(day()) : f.get('reserveddate') || dmy(day(1)); o.reservedquantity = o.quantity; return ok(undefined, { reserveddate: o.reserveddate }); }
      if (s[2] === 'ship') { o.kind = 'ordered'; o.status = 'Логістика'; if (f.get('shipingdate')) o.shipingdate = f.get('shipingdate'); if (f.get('accounting')) o.accounting = f.get('accounting'); return ok(); }
      if (s[2] === 'close') { o.status = 'Закрите'; o.closed = '0'; return ok(); } }
    if (key === 'orders' && stale === 'on') return err(45);
    if (key === 'orders') { const d = x => new Date(x.split('.').reverse().join('-') + 'T00:00:00'); const now = new Date();
      // Як у Brain: без обох дат береться період від першого числа поточного місяця до сьогодні.
      const own = q.get('date_start') && q.get('date_finish');
      const a = own ? d(q.get('date_start')) : new Date(now.getFullYear(), now.getMonth(), 1), b = own ? +d(q.get('date_finish')) + 864e5 : +now;
      return ok(page(seen.filter(o => (!q.get('type') || o.kind === q.get('type')) && (!q.get('orderID') || o.orderID === q.get('orderID')) && o.date >= a && o.date < b)
        .map(({ kind, date, ...o }) => ({ ...o, type: types[kind], add_time: ymd(date) })))); }
    if (key === 'categories') return ok([[11, 1, "Комп'ютери"], [21, 1, 'Ноутбуки'], [12, 11, 'Комплектуючі'], [13, 11, 'Монітори']].map(([categoryID, parentID, name]) => ({ categoryID, parentID, realcat: 0, name })));
    if (key === 'products/content') { const ids = (f.get('productIDs') || '').split(','); return ok({ list: products.filter(p => ids.includes(String(p.productID))) }); }
    if (s[0] === 'products') return ok(page(products.filter(p => (['1', '11'].includes(s[1]) || p.categoryID == s[1]) && searched((q.get('search') || '').toLowerCase(), `${p.name} ${p.articul}`.toLowerCase()))));
    if (s[0] === 'product') { const p = products.find(p => s[1] === 'product_code' ? p.product_code === s[2] : p.productID == s[1]); return p ? ok(withStock(p)) : err(23); }
    if (key === 'targets') return ok(noTargets ? [] : [['1', 'ПВ Дніпро', 'Самовивіз', 'Дніпро'], ['4', 'Відправка Новою поштою', 'Служба доставки', 'Київ'], ['5', 'Київ, маршрут №1', 'Маршрут', 'Київ']].map(([targetID, name, type, region]) => ({ targetID, name, type, region })));
    if (key === 'addresses') return ok([{ addressID: 128, name: 'Офіс', address: 'Київ, вул. Тестова, 1', targets: '4,5' }, { addressID: 129, name: 'Склад', address: 'Київ, вул. Нова, 2', targets: '4,5' }].slice(0, addressCount));
    if (key === 'contacts') return ok([{ contactID: 15, fullname: 'Тестовий Контакт', position: 'Закупівлі' }]);
    if (key === 'currencies') return ok([{ currencyID: 1, name: 'грн б/н', value: '42.5' }, { currencyID: 2, name: 'грн нал', value: '42' }]);
    if (s[0] === 'report') { if (Date.now() - (reportAt[s[1]] || 0) < 3e5) return err(54); reportAt[s[1]] = Date.now();
      if (q.get('file_type') === 'xls') { res.setHeader('Content-Type', 'application/vnd.ms-excel'); return setTimeout(() => res.end('mock xls'), xls); }
      // Справжній API кладе звіт у report, хоча в документації написано result.
      const report = html => res.end(JSON.stringify({ status: 1, report: html }));
      if (s[1] === 'order_report_logistics') return report(require('./mock-report')());
      const date = v => { const [d, m, y] = String(v).split('.').map(Number); return new Date(y, m - 1, d); };
      if (s[1].startsWith('client_card')) return report(require('./mock-card')(date(q.get('date_from')), date(q.get('date_to'))));
      return report(`<h3>Звіт ${s[1]}</h3><table><tr><th>Дата</th><th>Документ</th><th>Одержувач</th><th>Сума, грн</th></tr>${Array.from({ length: 25 }, (_, i) => `<tr><td>${dmy(day(-i))}</td><td>TTN-${1000 + i}</td><td>Тестовий одержувач</td><td>${(i * 731.5 + 100).toFixed(2)}</td></tr>`).join('')}</table>`); }
    err(48);
  });
}).listen(8099, '127.0.0.1', () => console.log('mock on 8099'));
