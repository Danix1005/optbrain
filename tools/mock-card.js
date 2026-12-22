// Звіт «Картка клієнта» для mock-server.js і mock-site.js у розмітці справжнього звіту. Дані вигадані.
// Документи за останні 120 днів: накладні, оплати в гривнях, зарахована комісія й фінансові послуги.
const pad = n => String(n).padStart(2, '0');
const dmy = d => `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()}`;
// Суми в копійках, щоб не накопичувати похибку.
const num = c => { const s = (Math.abs(c) / 100).toFixed(2).split('.'); return (c < 0 ? '-' : '') + s[0].replace(/\B(?=(\d{3})+(?!\d))/g, '&nbsp;') + ',' + s[1]; };
const span = t => `<SPAN STYLE="white-space:nowrap;max-width:0px;">${t}</SPAN>`;
const tail = '<TD><SPAN></SPAN></TD>\n<TD></TD>\n</TR>\n';
const goods = [['U0200001', 'Ноутбук тестовий 15.6" FHD', 51240], ['U0200002', 'Монітор тестовий 27" IPS', 14890],
  ['U0200003', 'Миша бездротова тестова', 1125], ['U0200004', 'SSD тестовий 1 ТБ NVMe', 7130]];
const stores = ['Львів__БУЗКОВА_ГОЛОВНИЙ', 'Київ__ТЕСТОВИЙ_СКЛАД'];
const RATE = 41.5;

/** orders: замовлення тестового сервера, щоб із накладної можна було перейти до замовлення. */
function documents(orders) {
  const today = new Date(); today.setHours(0, 0, 0, 0);
  const list = [];
  for (let i = 120; i >= 0; i--) {
    const date = new Date(today.getTime() - i * 864e5), d = dmy(date);
    if (i % 3 === 0) {
      const lines = [goods[i % 4], goods[(i + 1) % 4]].slice(0, 1 + i % 2).map((g, k) => ({ code: g[0], name: g[1], qty: 1 + (i + k) % 3, price: g[2] }));
      const o = orders.filter(o => o.date <= date).sort((a, b) => b.date - a.date)[i % 4];
      list.push({ date, out: lines.reduce((s, l) => s + l.qty * l.price, 0), kind: 'sale', no: `РТУК${String(9000 + i).padStart(8, '0')}`,
        title: `Реалізація товарів і послуг (${stores[i % 2]})`, order: `40-${o ? o.orderID : 26000000 + i}`, ordered: `${o ? dmy(o.date) : d} 10:40:19`,
        shipped: `${d} 18:00:00`, lines });
    }
    if (i % 10 === 5) {
      const inc = 100000 + (i % 5) * 25000;
      list.push({ date, inc, out: Math.round(inc * 0.012), kind: 'pay', no: `ППвК${String(700000 + i).padStart(12, '0')}`,
        title: `Платіжне доручення вхідне (${num(Math.round(inc * RATE))} грн курс: 41,5) `, order: `40-${25000000 + i}`, ordered: `${d} 14:45:41` });
    }
    if (i % 7 === 2) {
      const inc = 4000 + (i % 9) * 350, till = dmy(new Date(date.getTime() - 14 * 864e5));
      list.push({ date, inc, kind: 'fix', no: String(630000 + i * 2).padStart(9, '0'),
        title: `Коригування взаєморозрахунків та балансів (${num(Math.round(inc * RATE))} грн. курс: 41,5) <br>( Зарахована комісія по замовленнях до ${till} ) ` });
      const out = Math.round(inc * 0.15);
      list.push({ date, out, kind: 'fix', no: String(630001 + i * 2).padStart(9, '0'),
        title: `Коригування взаєморозрахунків та балансів (${num(-Math.round(out * RATE))} грн. курс: 41,5) <br>( Зараховано фін послуги по замовленнях до ${till} ) ` });
    }
  }
  let balance = 150000;
  for (const x of list) { x.inc = x.inc || 0; x.out = x.out || 0; balance += x.inc - x.out; x.balance = balance; }
  return list;
}

function row(x) {
  const cell = c => `<TD CLASS="R6C10">${c ? span(num(c)) : '<SPAN></SPAN>'}</TD>\n`;
  let h = `<TR CLASS=R3>\n<TD CLASS="R6C0" COLSPAN=2>${span(dmy(x.date))}</TD>\n<TD CLASS="R6C2" COLSPAN=2>${span(x.no)}</TD>\n` +
    `<TD CLASS="R6C4" COLSPAN=6>${x.title}</TD>\n${cell(x.inc)}${cell(x.out)}<TD CLASS="R6C10" COLSPAN=2>${span(num(x.balance))}</TD>\n${tail}`;
  if (x.kind === 'sale') {
    h += `<TR CLASS=R7>\n<TD CLASS="R7C0"><SPAN></SPAN></TD>\n<TD CLASS="R7C1">${span('Рах.:')}</TD>\n` +
      `<TD CLASS="R7C2" COLSPAN=4>${span(`№&nbsp;${x.order}&nbsp;&nbsp;&nbsp;від&nbsp;${x.ordered.replace(' ', '&nbsp;')}`)}</TD>\n` +
      `<TD CLASS="R7C6" COLSPAN=2>${span('контрагент:')}</TD>\n<TD CLASS="R7C8" COLSPAN=3>Тестовий Дилер +380 (00) 000-00-00.</TD>\n` +
      '<TD CLASS="R7C11"><SPAN></SPAN></TD>\n'.repeat(3) + tail;
    h += `<TR CLASS=R3>\n<TD CLASS="R8C0"><SPAN></SPAN></TD>\n<TD CLASS="R8C1" COLSPAN=5>${span(`Дата&nbsp;відвантаження:&nbsp;${x.shipped.replace(' ', '&nbsp;')}`)}</TD>\n` +
      `<TD CLASS="R8C6" COLSPAN=2>${span('автор&nbsp;зам.&nbsp;WEB:')}</TD>\n<TD CLASS="R8C8" COLSPAN=3>Тестовий Дилер</TD>\n` + '<TD CLASS="R3C4"><SPAN></SPAN></TD>\n'.repeat(3) + tail;
    x.lines.forEach((l, k) => {
      h += `<TR CLASS=R7>\n<TD CLASS="R7C0" COLSPAN=2><SPAN></SPAN></TD>\n<TD CLASS="R9C2">${span(k + 1)}</TD>\n<TD CLASS="R9C3">${span(l.code + '&nbsp;&nbsp;&nbsp;')}</TD>\n` +
        `<TD CLASS="R9C4" COLSPAN=6>${l.name}</TD>\n<TD CLASS="R9C10">${span(l.qty)}</TD>\n<TD CLASS="R9C10">${span(num(l.price))}</TD>\n<TD CLASS="R9C12" COLSPAN=2><SPAN></SPAN></TD>\n` + tail;
    });
  }
  if (x.kind === 'pay') h += `<TR CLASS=R3>\n<TD CLASS="R8C0"><SPAN></SPAN></TD>\n<TD CLASS="R19C1">${span('Рах.:')}</TD>\n` +
    `<TD CLASS="R19C2" COLSPAN=9>№ ${x.order} від ${x.ordered}, курс 41,5, платник: ТОВ "ТЕСТОВИЙ ПЛАТНИК"</TD>\n` + '<TD CLASS="R3C4"><SPAN></SPAN></TD>\n'.repeat(3) + tail;
  return h;
}

const total = (label, inc, out, balance) => `<TR CLASS=R3>\n<TD CLASS="R168C0" COLSPAN=10>${span(label.replace(/ /g, '&nbsp;'))}</TD>\n` +
  `<TD CLASS="R168C10">${inc == null ? '<SPAN></SPAN>' : span(num(inc))}</TD>\n<TD CLASS="R168C10">${out == null ? '<SPAN></SPAN>' : span(num(out))}</TD>\n` +
  `<TD CLASS="R168C10" COLSPAN=2>${balance == null ? '<SPAN></SPAN>' : span(num(balance))}</TD>\n${tail}`;

/** Картка за період from–to (дати Date). Як і сайт, включає наступний день після кінця періоду. */
module.exports = (from, to, orders = []) => {
  const all = documents(orders), end = new Date(to.getTime() + 864e5); end.setHours(23, 59);
  const list = all.filter(x => x.date >= from && x.date <= end);
  const contract = 'дилерський (Тест)';
  const goodsOut = list.filter(x => x.kind === 'sale').reduce((s, x) => s + x.out, 0);
  const money = list.filter(x => x.kind !== 'sale');
  const moneyIn = money.reduce((s, x) => s + x.inc, 0), moneyOut = money.reduce((s, x) => s + x.out, 0);
  return `<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.0 Transitional//EN">\n<HTML>\n<HEAD>\n<TITLE></TITLE>\n` +
    '<STYLE TYPE="text/css">\nbody { background: #ffffff; margin: 0; font-family: Arial; font-size: 8pt; }\ntable {table-layout: fixed; border-collapse:collapse; }\n</STYLE>\n</HEAD>\n' +
    '<BODY>\n<TABLE style="text-align: left; width:100%; height:0px; " CELLSPACING=0>\n' + [39, 41, 30, 76, 41, 78, 40, 70, 46, 85, 68, 69, 28, 44].map(w => `<COL WIDTH=${w}>\n`).join('') + '<COL>\n' +
    `<TR CLASS=R0>\n<TD CLASS="R0C0" COLSPAN=12>${span('Картка&nbsp;контрагента&nbsp;Тестовий&nbsp;Дилер&nbsp;+380&nbsp;(00)&nbsp;000-00-00.')}</TD>\n<TD COLSPAN=2><SPAN></SPAN></TD>\n${tail}` +
    `<TR CLASS=R0>\n<TD CLASS="R0C0" COLSPAN=12>${span(`за&nbsp;період&nbsp;з&nbsp;${dmy(from)}&nbsp;по&nbsp;${dmy(end)}`)}</TD>\n<TD COLSPAN=2><SPAN></SPAN></TD>\n${tail}` +
    `<TR CLASS=R3>\n<TD CLASS="R3C0" COLSPAN=2><SPAN></SPAN></TD>\n<TD CLASS="R3C2" COLSPAN=8>${span('Документ')}</TD>\n<TD CLASS="R3C0" COLSPAN=4><SPAN></SPAN></TD>\n${tail}` +
    `<TR CLASS=R3>\n<TD CLASS="R4C0" COLSPAN=2>${span('Дата')}</TD>\n<TD CLASS="R3C2" COLSPAN=2>${span('№/Код')}</TD>\n` +
    `<TD CLASS="R4C4" COLSPAN=6>${span('Документ&nbsp;/&nbsp;Номенклатура&nbsp;/&nbsp;Склад&nbsp;відвантаження')}</TD>\n<TD CLASS="R4C0">${span('Прих./К-сть')}</TD>\n` +
    `<TD CLASS="R4C0">${span('Розх./Ціна')}</TD>\n<TD CLASS="R4C0" COLSPAN=2>${span('Сальдо')}</TD>\n${tail}` +
    `<TR CLASS=R5>\n<TD CLASS="R5C0" COLSPAN=14>${span(`По&nbsp;договору:&nbsp;${contract.replace(/ /g, '&nbsp;')}`)}</TD>\n${tail}` +
    list.map(row).join('') +
    total(`Обороти за період по товару по договору: ${contract}`, null, goodsOut || null, goodsOut ? -goodsOut : null) +
    total(`Обороти за період по грошах по договору: ${contract}`, moneyIn || null, moneyOut || null, money.length ? moneyIn - moneyOut : null) +
    // Як і на сайті: сальдо після останнього документа звіту, а не на сьогодні.
    total(`Поточне САЛЬДО по договору: ${contract}`, null, null, list.length ? list[list.length - 1].balance : (all.filter(x => x.date < from).pop() || { balance: 150000 }).balance) +
    '</TABLE>\n</BODY>\n</HTML>\n';
};
