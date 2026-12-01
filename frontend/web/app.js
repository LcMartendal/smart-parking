// Interface mínima, sem framework (D-07). Tudo passa pelo gateway.
'use strict';

const $ = (s) => document.querySelector(s);
let sessao = null;
try { sessao = JSON.parse(localStorage.getItem('sessao')); } catch { sessao = null; }
let timer = null;

function aviso(texto, erro = false) {
  const a = $('#aviso');
  a.textContent = texto;
  a.className = erro ? 'erro' : '';
  a.hidden = !texto;
}

async function api(metodo, caminho, corpo) {
  const cab = { 'Content-Type': 'application/json' };
  if (sessao) cab.Authorization = `Bearer ${sessao.token}`;
  const r = await fetch(caminho, { method: metodo, headers: cab, body: corpo ? JSON.stringify(corpo) : undefined });
  const tipo = r.headers.get('content-type') || '';
  const dados = tipo.includes('json') ? await r.json() : await r.text();
  if (r.status === 401 && sessao) { sair(); throw new Error('Sessão expirada. Entre de novo.'); }
  if (!r.ok) throw new Error((dados && (dados.message || dados.detail || dados.erro)) || `Erro ${r.status}`);
  return dados;
}

const fmt = (iso) => iso ? new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' }) : '–';
const hoje = () => new Date().toLocaleDateString('sv-SE');
const el = (tag, props = {}, ...filhos) => {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...filhos);
  return e;
};

// ------------------------------------------------------------------ telas
function mostrar() {
  clearInterval(timer);
  $('#tela-login').hidden = !!sessao;
  $('#quem').hidden = !sessao;
  $('#tela-usuario').hidden = !sessao || sessao.perfil !== 'USUARIO';
  $('#tela-operador').hidden = !sessao || sessao.perfil === 'USUARIO';
  if (!sessao) return;
  $('#quem-nome').textContent = `${sessao.nome} (${sessao.perfil.toLowerCase()})`;
  if (sessao.perfil === 'USUARIO') {
    carregarUsuario();
    timer = setInterval(carregarUsuario, 3000); // R3: o cliente consulta o status
  } else {
    $('#area-admin').hidden = sessao.perfil !== 'ADMIN';
    $('#form-dia').dia.value ||= hoje();
    carregarOperador();
  }
}

function sair() {
  sessao = null;
  try { localStorage.removeItem('sessao'); } catch {}
  mostrar();
}

// ------------------------------------------------------------------ usuário
async function carregarUsuario() {
  try {
    const [ags, nots, notas] = await Promise.all([
      api('GET', '/api/agendamentos'),
      api('GET', '/api/notificacoes').catch(() => []),
      api('GET', '/api/notas').catch(() => []),
    ]);
    const tb = $('#lista-agendamentos');
    tb.replaceChildren(...ags.map((a) => {
      const acoes = el('td', { className: 'acoes' });
      if (a.status === 'CONFIRMADO') {
        acoes.append(
          el('button', { className: 'pequeno', textContent: 'QR', onclick: () => mostrarQr(a.id) }), ' ',
          el('button', { className: 'pequeno perigo', textContent: 'Cancelar', onclick: () => cancelar(a.id) }),
        );
      }
      return el('tr', {},
        el('td', {}, fmt(a.inicio), el('div', { className: 'id', textContent: a.id })),
        el('td', {}, el('span', { className: `st st-${a.status}`, textContent: a.status.replaceAll('_', ' ') })),
        acoes);
    }));
    if (!ags.length) tb.replaceChildren(el('tr', {}, el('td', { colSpan: 3, textContent: 'Nenhum agendamento.' })));

    $('#lista-notificacoes').replaceChildren(...(nots.length ? nots : [{ mensagem: 'Nenhuma notificação.' }]).map((n) =>
      el('li', {}, n.mensagem, n.criadaEm ? el('div', { className: 'data', textContent: fmt(n.criadaEm) }) : '')));

    $('#lista-notas').replaceChildren(...(notas.length ? notas : [null]).map((n) => {
      if (!n) return el('li', { textContent: 'Nenhuma nota.' });
      const li = el('li', {}, `Entrada em ${fmt(n.criadaEm)} · foto: ${n.fotoStatus}`);
      if (n.fotoUrl) li.append(' ', el('button', { className: 'link', textContent: 'ver foto', onclick: () => verFoto(n.fotoUrl) }));
      return li;
    }));
  } catch (e) {
    aviso(e.message, true);
  }
}

async function mostrarQr(id) {
  try {
    const r = await api('GET', `/api/agendamentos/${id}/qr`);
    const caixa = $('#qr');
    caixa.replaceChildren();
    if (window.QRCode) new QRCode(caixa, { text: r.qr, width: 240, height: 240, correctLevel: QRCode.CorrectLevel.L });
    else caixa.append(el('textarea', { value: r.qr, rows: 6, cols: 40, readOnly: true }));
    $('#qr-validade').textContent = fmt(r.validoAte);
    $('#qr-texto').value = r.qr;
    $('#qr-caixa').hidden = false;
    $('#qr-caixa').scrollIntoView({ behavior: 'smooth' });
  } catch (e) { aviso(e.message, true); }
}

async function cancelar(id) {
  if (!confirm('Cancelar este agendamento? O reembolso é de 100% até 30 min após a confirmação e 50% depois.')) return;
  try {
    const r = await api('POST', `/api/agendamentos/${id}/cancelamento`);
    aviso(`Cancelamento solicitado. Reembolso de ${Math.round(Number(r.percentualReembolso) * 100)}%.`);
    carregarUsuario();
  } catch (e) { aviso(e.message, true); }
}

async function verFoto(url) {
  const r = await fetch(url, { headers: { Authorization: `Bearer ${sessao.token}` } });
  if (!r.ok) return aviso('Não foi possível abrir a foto.', true);
  window.open(URL.createObjectURL(await r.blob()), '_blank');
}

// ------------------------------------------------------------------ operador
async function carregarOperador() {
  const dia = $('#form-dia').dia.value;
  try {
    const [ags, acessos] = await Promise.all([
      api('GET', `/api/operador/agendamentos?dia=${dia}`),
      api('GET', `/api/acessos?dia=${dia}`),
    ]);
    $('#op-agendamentos').replaceChildren(...(ags.length ? ags.map((a) => el('tr', {},
      el('td', { textContent: fmt(a.inicio) }),
      el('td', {}, el('span', { className: `st st-${a.status}`, textContent: a.status.replaceAll('_', ' ') })),
      el('td', { className: 'id', textContent: a.id }))) : [el('tr', {}, el('td', { colSpan: 3, textContent: 'Nenhum.' }))]));
    $('#op-acessos').replaceChildren(...(acessos.length ? acessos.map((a) => el('tr', {},
      el('td', { textContent: fmt(a.entradaEm) }),
      el('td', { textContent: fmt(a.saidaEm) }),
      el('td', { textContent: a.origem + (a.motivo ? ` (${a.motivo})` : '') }),
      el('td', { className: 'id', textContent: a.agendamentoId }))) : [el('tr', {}, el('td', { colSpan: 4, textContent: 'Nenhuma.' }))]));
  } catch (e) { aviso(e.message, true); }
}

// ------------------------------------------------------------------ formulários
$('#form-login').onsubmit = async (ev) => {
  ev.preventDefault();
  const f = ev.target;
  try {
    sessao = await api('POST', '/api/auth/login', { email: f.email.value, senha: f.senha.value });
    try { localStorage.setItem('sessao', JSON.stringify(sessao)); } catch {}
    aviso('');
    mostrar();
  } catch (e) { aviso(e.message, true); }
};

$('#form-cadastro').onsubmit = async (ev) => {
  ev.preventDefault();
  const f = ev.target;
  try {
    await api('POST', '/api/auth/cadastro', { nome: f.nome.value, email: f.email.value, senha: f.senha.value });
    $('#form-login').email.value = f.email.value;
    aviso('Conta criada. Entre com seu e-mail e senha.');
  } catch (e) { aviso(e.message, true); }
};

$('#form-agendar').onsubmit = async (ev) => {
  ev.preventDefault();
  const f = ev.target;
  const inicio = new Date(`${f.dia.value}T${f.hora.value}:00`).toISOString();
  try {
    const r = await api('POST', '/api/agendamentos', { inicio });
    aviso(`Agendamento recebido (${r.status.replaceAll('_', ' ').toLowerCase()}). A cobrança está em processamento.`);
    carregarUsuario();
  } catch (e) { aviso(e.message, true); }
};

$('#form-dia').onsubmit = (ev) => { ev.preventDefault(); carregarOperador(); };

$('#form-manual').onsubmit = async (ev) => {
  ev.preventDefault();
  const f = ev.target;
  try {
    await api('POST', '/api/operador/abertura-manual', { agendamentoId: f.agendamentoId.value.trim(), motivo: f.motivo.value });
    aviso('Cancela aberta e entrada registrada.');
    f.reset();
    carregarOperador();
  } catch (e) { aviso(e.message, true); }
};

$('#form-limpeza').onsubmit = async (ev) => {
  ev.preventDefault();
  const ate = ev.target.ate.value;
  if (!confirm(`Apagar todas as notas e fotos anteriores a ${ate}?`)) return;
  try {
    const r = await api('POST', `/api/admin/notas/limpeza?ate=${ate}`);
    aviso(`${r.notasApagadas} notas e ${r.fotosApagadas} fotos apagadas.`);
  } catch (e) { aviso(e.message, true); }
};

$('#sair').onclick = sair;
$('#qr-fechar').onclick = () => { $('#qr-caixa').hidden = true; };

// horas cheias e dia padrão (amanhã)
const horas = $('#form-agendar').hora;
for (let h = 0; h < 24; h++) horas.append(el('option', { value: String(h).padStart(2, '0') + ':00', textContent: `${String(h).padStart(2, '0')}:00` }));
horas.value = '08:00';
const amanha = new Date(Date.now() + 86400000);
$('#form-agendar').dia.value = amanha.toLocaleDateString('sv-SE');
$('#form-agendar').dia.min = hoje();

mostrar();
