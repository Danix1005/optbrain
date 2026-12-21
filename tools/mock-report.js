// Вигаданий звіт «Замовлення (логістика)» у вигляді, який віддає Brain. Використовують mock-server.js і тест LogisticsReportTest:
//   node tools/mock-report.js > app/src/test/resources/order_report_logistics.html
const pad = n => String(n).padStart(2, '0');
const dmy = d => `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()}`;
const nb = s => String(s).replace(/ /g, '&nbsp;');
const td = (v = '', span = 1) => `<TD CLASS="R7C3"${span > 1 ? ` COLSPAN=${span}` : ''}>${v === '' || v === 0 ? '<SPAN></SPAN>' : `<SPAN STYLE="white-space:nowrap;max-width:0px;">${v}</SPAN>`}</TD>`;
const tail = '<TD><SPAN></SPAN></TD>\n<TD></TD>';

const th = (v, rows = 1, cols = 1) => `<TD CLASS="R3C0"${rows > 1 ? ` ROWSPAN=${rows}` : ''}${cols > 1 ? ` COLSPAN=${cols}` : ''}>${v}</TD>`;
const head = `<TR CLASS=R3>
${th('№', 2)}${th('Номенклатура', 1, 2)}${th('Кількість у замовленні', 2)}${th('Списано', 2)}${th('Видано', 2)}${th('Залишилося відвантажити', 2)}${th('Всього доступно', 2)}
${th('Резерви', 1, 3)}${th('Залишок на складі<BR>', 2)}${th('Транзит', 1, 3)}${th('Під замовлення', 1, 2)}${tail}
</TR>
<TR CLASS=R4>
${['Код', 'Найменування', 'Склад', 'Кількість', 'Час прибуття', 'Док.', 'Кількість', 'Час прибуття', 'Кількість', 'Час прибуття'].map(v => th(v)).join('')}${tail}
</TR>`;

const stock = r => `${td(r.stock)}${td(r.reserved)}${td(r.reservedAt)}`;
const item = (n, i) => `<TR CLASS=R7>\n${td(n)}${td(i.code)}${td(i.name)}${td(i.ordered)}${td(i.issued)}${td(i.issued)}${td(i.ordered - i.issued)}${td(i.ordered)}` +
  `${stock(i)}${td()}${td(i.doc)}${td(i.transit)}${td(i.transitAt)}${td(i.onOrder)}${td(i.onOrderAt)}${tail}\n</TR>`;

const order = o => `<TR CLASS=R5>
${td(`Замовлення ${o.number} від ${o.created}`, 3)}${td(nb('Дата відвантаження:'))}${td(nb(o.shipping), 2)}${td(nb('Дата замовлення:'))}${td(nb(o.shipping), 2)}${td(nb('Бронь до:'))}${td(nb(`${o.reserved} 0:00:00`), 2)}${td(o.status, 5)}${tail}
</TR>
<TR CLASS=R6>
${td()}${td()}${td()}${td(nb('Пункт видачі:'))}${td(nb('Львів, Головний'), 4)}${td('Клієнт:')}${td(nb('Тестовий Покупець +380 (00) 000-00-00.'), 8)}${tail}
</TR>
${o.items.map((i, n) => item(n + 1, i)).join('\n')}`;

module.exports = (today = new Date()) => {
  const at = shift => { const d = new Date(today); d.setDate(d.getDate() + shift); return dmy(d); };
  const name = (n, s) => `${s} Тестовий товар ${n}`;
  const orders = [
    { number: '40-00000101', created: `${at(-9)} 10:40:19`, shipping: `${at(-4)} 18:00:00`, reserved: at(2), status: 'Частково відвантажено', items: [
      { code: 'U0200001', name: name(1, 'Блок живлення 600W &quot;ATX&quot;, 2x6+2 pin'), ordered: 1, issued: 1 },
      { code: 'U0200002', name: name(2, 'Монітор'), ordered: 4, issued: 4 },
      { code: 'U0200003', name: name(3, 'Перехідник HDMI M to VGA F'), ordered: 2, issued: 0, doc: 'Т-1', transit: 2, transitAt: `${at(1)} 14:00:00` }] },
    { number: '40-00000102', created: `${at(-6)} 9:04:06`, shipping: `${at(-5)} 11:00:00`, reserved: at(1), status: 'Відвантажено', items: [
      { code: 'U0200004', name: name(4, 'Радіатор'), ordered: 5, issued: 5 }] },
    { number: '40-00000103', created: `${at(-2)} 16:56:15`, shipping: `${at(3)} 11:00:00`, reserved: at(5), status: 'Заброньовано', items: [
      { code: 'U0200005', name: name(5, 'Мишка'), ordered: 8, issued: 0, stock: 'Київ', reserved: 3, reservedAt: `${at(1)} 10:00:00`, onOrder: 5, onOrderAt: `${at(4)} 0:00:00` }] },
    { number: '40-00000090', created: `${at(-45)} 12:00:00`, shipping: `${at(-44)} 11:00:00`, reserved: at(-40), status: 'Відвантажено', items: [
      { code: 'U0200006', name: name(6, 'Кабель'), ordered: 12, issued: 12 }] }];
  return `<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.0 Transitional//EN">
<HTML>
<HEAD>
<META HTTP-EQUIV="Content-Type" CONTENT="text/html; CHARSET=windows-1251"/>
<TITLE></TITLE>
<STYLE TYPE="text/css">
body { background: #ffffff; margin: 0; font-family: Arial; font-size: 8pt; }
td.R3C0 { background-color: #f4ecc5; text-align: center; border: #a0a0a0 1px solid; }
td.R7C3 { background-color: #fbf9ec; vertical-align: top; border: #ccc085 1px solid; }
</STYLE>
</HEAD>
<BODY STYLE="background: #ffffff; margin: 0; font-family: Arial; font-size: 8pt; font-style: normal; ">
<TABLE style="text-align: left; width:100%; height:0px; " CELLSPACING=0>
<TR CLASS=R0>
<TD COLSPAN=17><SPAN STYLE="white-space:nowrap;max-width:0px;">${nb('Звіт по замовленнях')}</SPAN></TD>${tail}
</TR>
<TR CLASS=R1>
<TD COLSPAN=17><SPAN STYLE="white-space:nowrap;max-width:0px;">${nb(`за період з ${at(-90)} по ${at(0)}`)}</SPAN></TD>${tail}
</TR>
${head}
${orders.map(order).join('\n')}
</TABLE>
</BODY>
</HTML>`;
};
if (require.main === module) process.stdout.write(module.exports(new Date(2026, 11, 20)));
