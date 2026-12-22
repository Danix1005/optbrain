// Імітація сайту opt.brain.com.ua для mock-server.js: сторінка входу, журнал і GET /get_orders. Дані вигадані.
// Логін і пароль сайту: test / test. Звіти: GET /get_report (картка клієнта з mock-card.js).
// Термін доставки: GET /get_product/ID, кожного сьомого товару немає в наявності. Керування під час перевірки:
//   /mock-site/expire             завершує сеанс
//   /mock-site/check?on=1         «перевірка браузера» (403), сторінка якої сама себе перезавантажує; ?on=0 вимикає
//   /mock-site/broken?as=html     замість замовлень звичайна сторінка; ?as=redirect перенаправляє на головну; ?as= вимикає
const { randomUUID } = require('crypto');
const card = require('./mock-card');
// Звіти, які сайт видає за адресою /get_report. Серійних номерів і продажів Lenovo там немає.
const REPORTS = new Set(['client_card', 'payment_shedule', 'order_report_logistics', 'shipment_balance_short', 'shipment_balance', 'warranty_list',
  'rejects_movements', 'rejects_report', 'reserves', 'postal_declarations', 'b2bsales', 'payments', 'bonuses', 'client_card_commission', 'commission_sales',
  'commission_sales_processing', 'shipment_balance_commission', 'payments_commission', 'rejects_report_commission', 'warranty_list_commission',
  'com_returns', 'unclosed_com_docs']);
const pad = n => String(n).padStart(2, '0');
const stamp = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} 10:15:00`;
const parse = s => { const [d, m, y] = s.split('.').map(Number); return new Date(y, m - 1, d); };
const page = (title, body) => `<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>${title}</title></head><body>${body}</body></html>`;
const status = { new: '34', invoice: '9', quotation: '9', reserved: '11', ordered: '14', prepaid: '16' };
const named = { 'Закрите': '10', 'Відвантажене': '14', 'Виконаний': '47' };
const exit = '<a href="/dealer/logout">Вихід</a>';
// Сеанс -> власний кошик цього входу.
let sessions = new Map(), check = false, broken = '';

/** Замовлення у вигляді, який віддає сайт: інші назви полів, назви товарів усередині, числа рядками. */
function siteOrder(o, products) {
  const done = o.kind === 'ordered';
  return { OrderID: o.orderID, Type: o.kind, StatusID: named[o.status] || status[o.kind] || '1', DocumentNumber: `40-${o.orderID}  `, Currency: o.currency,
    AddDate: stamp(o.date), Amount: +(+o.amount).toFixed(2), ActualAmount: o.actual_amount, Quantity: o.quantity,
    Reserveddate: o.reserveddate, Reservedquantity: o.reservedquantity || '', Shipingdate: done ? '23.12, після 18:25' : '24.12, після 11:00',
    Accounting: o.accounting, Closed: o.closed, TargetID: o.targetID, AddressID: o.addressID, IsDelete: '0', NewCommentsCount: o.kind === 'reserved' ? 1 : 0,
    Items: o.items.map(i => { const p = products.find(p => p.productID == i.productID);
      return { ProductID: i.productID, ProductCode: p.product_code, Name: p.name, NameUa: p.name, Quantity: i.quantity, Price: i.price,
        ActualPrice: i.actual_price, Amount: (i.quantity * i.price).toFixed(2), Reservedquantity: i.reservedquantity === '0' ? '' : i.reservedquantity, DeliveryTime: '24.12, після 11:00' }; }) };
}

/** Повертає true, якщо запит стосувався сайту. */
module.exports = (req, res, u, form, orders, products, cart) => {
  const html = (code, text) => { res.statusCode = code; res.setHeader('Content-Type', 'text/html; charset=utf-8'); res.end(text); return true; };
  const go = to => { res.statusCode = 302; res.setHeader('Location', to); res.end(); return true; };
  const path = u.pathname, q = u.searchParams;
  if (path === '/mock-site/expire') { sessions = new Map(); return html(200, 'ok'); }
  if (path === '/mock-site/check') { check = q.get('on') === '1'; return html(200, 'ok'); }
  if (path === '/mock-site/broken') { broken = q.get('as') || ''; return html(200, 'ok'); }
  const product = /^\/get_product\/(\d+)$/.exec(path);
  if (!product && !['/', '/orders', '/get_orders', '/get_report', '/dealer/login', '/dealer/logout'].includes(path)) return false;
  // GET /orders/<sid> належить API, тут лише точна адреса сторінки.
  if (check) {
    res.setHeader('cf-mitigated', 'challenge');
    return html(403, page('Just a moment...', '<h1>Перевірка браузера</h1><script>setTimeout(() => location.reload(), 1500)</script>'));
  }
  const sid = (/(?:^|; )mocksite=([^;]+)/.exec(req.headers.cookie || '') || [])[1];
  if (path === '/dealer/login') {
    if (req.method !== 'POST') return html(200, page('Вхід', `<div style="height:900px">Вітаємо на тестовому порталі</div>
      <form method="post"><input name="username" placeholder="Логін сайту"><br><input name="password" type="password" placeholder="Пароль сайту"><br><button>Увійти на портал</button></form>`));
    if (form.get('username') !== 'test' || form.get('password') !== 'test') return go('/dealer/login');
    const id = randomUUID(); sessions.set(id, []);
    res.setHeader('Set-Cookie', `mocksite=${id}; Path=/; HttpOnly`); return go('/');
  }
  if (path === '/dealer/logout') { sessions.delete(sid); return go('/dealer/login'); }
  if (!sessions.has(sid)) return go('/dealer/login');
  // Кожна сторінка сайту після завантаження записує кошик свого сеансу поверх спільного.
  if (path === '/' || path === '/orders') cart.set(sessions.get(sid));
  if (path === '/') return html(200, page('Портал', exit + '<h1>Головна порталу</h1>'));
  if (path === '/orders') return html(200, page('Журнал', `${exit}<h1>Журнал замовлень</h1><p>Замовлень: ${orders.length}</p><button onclick="alert('Тестова дія')">Тестова дія</button>`));
  if (broken === 'redirect') return go('/');
  if (broken) return html(200, page('Оголошення', '<h1>Оголошення порталу</h1>'));
  if (product) {
    const p = products.find(p => p.productID == product[1]), gone = p && p.productID % 7 === 0;
    if (!p) return html(500, '');
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({ status: 1, product: { product_id: p.productID, title: p.name, isarchive: false,
      delivery_time_self: gone ? '' : p.productID % 3 ? '23.12, після 18:25' : 'В будь-який час', delivery_time_home: gone ? '' : 'за графіком Служби доставки 24.12' } }));
    return true;
  }
  if (path === '/get_report') {
    const type = q.get('reportType') || '';
    // Як і справжній сайт, на невідомий тип і завеликий період відповідає голим текстом.
    if (!REPORTS.has(type)) return html(200, 'Некоректний тип звіту');
    const start = parse(q.get('startDate')), finish = parse(q.get('finishDate'));
    if ((finish - start) / 864e5 + 1 > 92) return html(200, 'Максимальна кількість днів 92');
    const report = type.startsWith('client_card') ? card(start, finish, orders)
      : `<h3>Звіт ${type} із сайту</h3><table><tr><th>Дата</th><th>Документ</th><th>Сума</th></tr><tr><td>${q.get('startDate')}</td><td>Тестовий документ</td><td>100,00</td></tr></table>`;
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({ status: 1, report }));
    return true;
  }
  const from = parse(q.get('dateStart')), to = parse(q.get('dateFinish')); to.setHours(23, 59);
  const kinds = (q.get('type') || '').split(',').filter(Boolean), number = q.get('orderSearch') || '';
  const list = orders.filter(o => o.date >= from && o.date <= to && (!kinds.length || kinds.includes(o.kind)) && o.orderID.includes(number));
  const n = +q.get('page') || 1, last = Math.ceil(list.length / 10);
  const pages = Array.from({ length: last }, (_, i) => ({ pageName: i + 1, pageNum: i + 1, isCurrent: i + 1 === n }));
  if (n < last) pages.push({ pageName: 'Наступна', pageNum: n + 1, isCurrent: false, isNext: true });
  res.setHeader('Content-Type', 'application/json');
  res.end(JSON.stringify({ status: 1, orders: list.slice((n - 1) * 10, n * 10).map(o => siteOrder(o, products)), pages: last > 1 ? pages : [] }));
  return true;
};
