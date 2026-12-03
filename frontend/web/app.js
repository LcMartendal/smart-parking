'use strict';

const $ = (seletor) => document.querySelector(seletor);
const CHAVE_SESSAO = 'sessao';
const INTERVALO_ATUALIZACAO_MS = 3000;
const ROTULOS_STATUS = {
  AGUARDANDO_PAGAMENTO: 'Aguardando pagamento',
  CONFIRMADO: 'Confirmado',
  CANCELAMENTO_SOLICITADO: 'Cancelamento solicitado',
  CANCELADO: 'Cancelado',
  EXPIRADO: 'Expirado',
};

const ultimoRenderizado = {};
let sessao = carregarSessao();
let timer = null;
let avisoTimer = null;

function carregarSessao() {
  try {
    return JSON.parse(localStorage.getItem(CHAVE_SESSAO));
  } catch {
    return null;
  }
}

function gravarSessao(valor) {
  try {
    if (valor) localStorage.setItem(CHAVE_SESSAO, JSON.stringify(valor));
    else localStorage.removeItem(CHAVE_SESSAO);
  } catch {}
}

function aviso(texto, erro = false) {
  const a = $('#aviso');
  clearTimeout(avisoTimer);
  a.textContent = texto;
  a.className = erro ? 'erro' : '';
  a.hidden = !texto;
  if (texto && !erro) avisoTimer = setTimeout(() => { a.hidden = true; }, 8000);
}

async function api(metodo, caminho, corpo) {
  const cabecalhos = { 'Content-Type': 'application/json' };
  if (sessao) cabecalhos.Authorization = `Bearer ${sessao.token}`;
  const resposta = await fetch(caminho, {
    method: metodo,
    headers: cabecalhos,
    body: corpo ? JSON.stringify(corpo) : undefined,
  });
  const tipo = resposta.headers.get('content-type') || '';
  const dados = tipo.includes('json') ? await resposta.json() : await resposta.text();
  if (resposta.status === 401 && sessao) {
    sair();
    throw new Error('Sessão expirada. Entre de novo.');
  }
  if (!resposta.ok) {
    throw new Error((dados && (dados.message || dados.detail || dados.erro)) || `Erro ${resposta.status}`);
  }
  return dados;
}

const fmt = (iso) => (iso ? new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' }) : '–');
const hoje = () => new Date().toLocaleDateString('sv-SE');
const rotulo = (status) => ROTULOS_STATUS[status] || status.replaceAll('_', ' ').toLowerCase();
const PERFIS = { USUARIO: 'usuário', OPERADOR: 'operador', ADMIN: 'administrador' };

function quando(iso) {
  if (!iso) return '–';
  const d = new Date(iso);
  const hora = d.toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
  const chave = (x) => x.toLocaleDateString('sv-SE');
  if (chave(d) === hoje()) return `Hoje às ${hora}`;
  if (chave(d) === chave(new Date(Date.now() + 86400000))) return `Amanhã às ${hora}`;
  const dia = d.toLocaleDateString('pt-BR', { weekday: 'long', day: '2-digit', month: '2-digit' });
  return `${dia} às ${hora}`;
}

function el(tag, props = {}, ...filhos) {
  const elemento = document.createElement(tag);
  for (const [chave, valor] of Object.entries(props)) {
    if (chave.includes('-')) elemento.setAttribute(chave, valor);
    else elemento[chave] = valor;
  }
  elemento.append(...filhos);
  return elemento;
}

const pilula = (status) => el('span', { className: `st st-${status}`, textContent: rotulo(status) });

function renderizarSePreciso(chave, dados, montar) {
  const json = JSON.stringify(dados);
  if (ultimoRenderizado[chave] === json) return;
  ultimoRenderizado[chave] = json;
  montar(dados);
}

function mostrar() {
  clearInterval(timer);
  $('#tela-login').hidden = !!sessao;
  $('#quem').hidden = !sessao;
  $('#tela-usuario').hidden = !sessao || sessao.perfil !== 'USUARIO';
  $('#tela-operador').hidden = !sessao || sessao.perfil === 'USUARIO';
  if (!sessao) return;
  $('#quem-nome').textContent = `${sessao.nome} (${PERFIS[sessao.perfil] || sessao.perfil.toLowerCase()})`;
  if (sessao.perfil === 'USUARIO') {
    carregarUsuario();
    timer = setInterval(carregarUsuario, INTERVALO_ATUALIZACAO_MS);
  } else {
    $('#area-admin').hidden = sessao.perfil !== 'ADMIN';
    $('#form-dia').dia.value ||= hoje();
    carregarOperador();
  }
}

function sair() {
  sessao = null;
  gravarSessao(null);
  fecharQr();
  mostrar();
}

async function carregarUsuario() {
  if (document.hidden) return;
  try {
    const [reservas, notificacoes, notas] = await Promise.all([
      api('GET', '/api/agendamentos'),
      api('GET', '/api/notificacoes').catch(() => []),
      api('GET', '/api/notas').catch(() => []),
    ]);
    renderizarSePreciso('reservas', reservas, mostrarReservas);
    renderizarSePreciso('proxima', proximaReserva(reservas), mostrarProxima);
    renderizarSePreciso('notificacoes', notificacoes, mostrarNotificacoes);
    renderizarSePreciso('notas', notas, mostrarNotas);
  } catch (e) {
    aviso(e.message, true);
  }
}

function proximaReserva(reservas) {
  const limite = Date.now() - 60 * 60 * 1000;
  return reservas
    .filter((r) => r.status === 'CONFIRMADO' && new Date(r.inicio).getTime() >= limite)
    .sort((a, b) => new Date(a.inicio) - new Date(b.inicio))[0] || null;
}

function mostrarProxima(reserva) {
  const painel = $('#proxima');
  painel.hidden = !reserva;
  if (!reserva) return;
  $('#proxima-hora').textContent = quando(reserva.inicio);
  $('#proxima-qr').onclick = () => mostrarQr(reserva.id);
}

function mostrarReservas(reservas) {
  const tbody = $('#lista-agendamentos');
  if (!reservas.length) {
    tbody.replaceChildren(el('tr', {}, el('td', { colSpan: 3, className: 'vazio', textContent: 'Você ainda não tem reservas. Escolha um dia e uma hora acima.' })));
    return;
  }
  tbody.replaceChildren(...reservas.map((r) => {
    const acoes = el('td', { className: 'acoes', 'data-label': 'Ações' });
    if (r.status === 'CONFIRMADO') {
      acoes.append(
        el('button', { className: 'pequeno', textContent: 'Ver QR', onclick: () => mostrarQr(r.id) }),
        el('button', { className: 'pequeno perigo', textContent: 'Cancelar', onclick: () => cancelar(r.id) }),
      );
    }
    return el('tr', {},
      el('td', { 'data-label': 'Horário' }, el('strong', { textContent: quando(r.inicio) })),
      el('td', { 'data-label': 'Status' }, pilula(r.status)),
      acoes);
  }));
}

function mostrarNotificacoes(notificacoes) {
  $('#lista-notificacoes').replaceChildren(...(notificacoes.length
    ? notificacoes.map((n) => el('li', {}, n.mensagem, n.criadaEm ? el('div', { className: 'data', textContent: fmt(n.criadaEm) }) : ''))
    : [el('li', { className: 'vazio', textContent: 'Nenhuma notificação por enquanto.' })]));
}

function mostrarNotas(notas) {
  $('#lista-notas').replaceChildren(...(notas.length
    ? notas.map((n) => {
      const item = el('li', {}, el('strong', { textContent: `Entrada em ${fmt(n.criadaEm)}` }));
      item.append(el('div', { className: 'data', textContent: `Foto: ${n.fotoStatus}` }));
      if (n.fotoUrl) item.append(el('button', { className: 'link', textContent: 'Ver foto', onclick: () => verFoto(n.fotoUrl) }));
      return item;
    })
    : [el('li', { className: 'vazio', textContent: 'Nenhuma entrada registrada ainda.' })]));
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
    const painel = $('#qr-caixa');
    painel.hidden = false;
    painel.scrollIntoView({ behavior: 'smooth', block: 'start' });
    painel.focus({ preventScroll: true });
  } catch (e) {
    aviso(e.message, true);
  }
}

function fecharQr() {
  $('#qr-caixa').hidden = true;
}

async function cancelar(id) {
  if (!confirm('Cancelar esta reserva? O reembolso é de 100% até 30 min após a confirmação e 50% depois.')) return;
  try {
    const r = await api('POST', `/api/agendamentos/${id}/cancelamento`);
    aviso(`Cancelamento solicitado. Reembolso de ${Math.round(Number(r.percentualReembolso) * 100)}%.`);
    carregarUsuario();
  } catch (e) {
    aviso(e.message, true);
  }
}

async function verFoto(url) {
  try {
    const r = await fetch(url, { headers: { Authorization: `Bearer ${sessao.token}` } });
    if (!r.ok) return aviso('Não foi possível abrir a foto.', true);
    window.open(URL.createObjectURL(await r.blob()), '_blank', 'noopener');
  } catch {
    aviso('Não foi possível abrir a foto.', true);
  }
}

async function carregarOperador() {
  const dia = $('#form-dia').dia.value;
  try {
    const [reservas, acessos] = await Promise.all([
      api('GET', `/api/operador/agendamentos?dia=${dia}`),
      api('GET', `/api/acessos?dia=${dia}`),
    ]);
    renderizarSePreciso('op-reservas', reservas, mostrarReservasDoDia);
    renderizarSePreciso('op-acessos', acessos, mostrarAcessosDoDia);
  } catch (e) {
    aviso(e.message, true);
  }
}

function mostrarReservasDoDia(reservas) {
  $('#op-agendamentos').replaceChildren(...(reservas.length
    ? reservas.map((r) => el('tr', {},
      el('td', { 'data-label': 'Horário', textContent: fmt(r.inicio) }),
      el('td', { 'data-label': 'Status' }, pilula(r.status)),
      el('td', { 'data-label': 'Reserva', className: 'id', textContent: r.id })))
    : [el('tr', {}, el('td', { colSpan: 3, className: 'vazio', textContent: 'Nenhuma reserva neste dia.' }))]));
}

function mostrarAcessosDoDia(acessos) {
  $('#op-acessos').replaceChildren(...(acessos.length
    ? acessos.map((a) => el('tr', {},
      el('td', { 'data-label': 'Entrada', textContent: fmt(a.entradaEm) }),
      el('td', { 'data-label': 'Saída', textContent: fmt(a.saidaEm) }),
      el('td', { 'data-label': 'Origem', textContent: a.origem + (a.motivo ? ` (${a.motivo})` : '') }),
      el('td', { 'data-label': 'Reserva', className: 'id', textContent: a.agendamentoId })))
    : [el('tr', {}, el('td', { colSpan: 4, className: 'vazio', textContent: 'Nenhuma entrada neste dia.' }))]));
}

async function enviar(formulario, tarefa) {
  const botao = formulario.querySelector('button[type="submit"]');
  botao.disabled = true;
  botao.setAttribute('aria-busy', 'true');
  try {
    await tarefa();
  } catch (e) {
    aviso(e.message, true);
  } finally {
    botao.disabled = false;
    botao.removeAttribute('aria-busy');
  }
}

$('#form-login').onsubmit = (ev) => {
  ev.preventDefault();
  const f = ev.target;
  enviar(f, async () => {
    sessao = await api('POST', '/api/auth/login', { email: f.email.value, senha: f.senha.value });
    gravarSessao(sessao);
    aviso('');
    mostrar();
  });
};

$('#form-cadastro').onsubmit = (ev) => {
  ev.preventDefault();
  const f = ev.target;
  enviar(f, async () => {
    await api('POST', '/api/auth/cadastro', { nome: f.nome.value, email: f.email.value, senha: f.senha.value });
    $('#form-login').email.value = f.email.value;
    aviso('Conta criada. Entre com seu e-mail e senha.');
  });
};

$('#form-agendar').onsubmit = (ev) => {
  ev.preventDefault();
  const f = ev.target;
  enviar(f, async () => {
    const inicio = new Date(`${f.dia.value}T${f.hora.value}:00`).toISOString();
    const r = await api('POST', '/api/agendamentos', { inicio });
    aviso(`Reserva recebida (${rotulo(r.status).toLowerCase()}). A cobrança está em processamento.`);
    carregarUsuario();
  });
};

$('#form-dia').onsubmit = (ev) => {
  ev.preventDefault();
  carregarOperador();
};

$('#form-manual').onsubmit = (ev) => {
  ev.preventDefault();
  const f = ev.target;
  enviar(f, async () => {
    await api('POST', '/api/operador/abertura-manual', { agendamentoId: f.agendamentoId.value.trim(), motivo: f.motivo.value });
    aviso('Cancela aberta e entrada registrada.');
    f.reset();
    carregarOperador();
  });
};

$('#form-limpeza').onsubmit = (ev) => {
  ev.preventDefault();
  const ate = ev.target.ate.value;
  if (!confirm(`Apagar todas as notas e fotos anteriores a ${ate}?`)) return;
  enviar(ev.target, async () => {
    const r = await api('POST', `/api/admin/notas/limpeza?ate=${ate}`);
    aviso(`${r.notasApagadas} notas e ${r.fotosApagadas} fotos apagadas.`);
  });
};

function atualizarHoras() {
  const formulario = $('#form-agendar');
  const horas = formulario.hora;
  const agora = new Date();
  const mesmoDia = formulario.dia.value === hoje();
  for (const opcao of horas.options) {
    opcao.disabled = mesmoDia && Number(opcao.value.slice(0, 2)) <= agora.getHours();
  }
  if (horas.selectedOptions[0]?.disabled) {
    const primeira = [...horas.options].find((o) => !o.disabled);
    if (primeira) horas.value = primeira.value;
  }
}

$('#sair').onclick = sair;
$('#qr-fechar').onclick = fecharQr;
document.addEventListener('keydown', (ev) => {
  if (ev.key === 'Escape' && !$('#qr-caixa').hidden) fecharQr();
});
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && sessao?.perfil === 'USUARIO') carregarUsuario();
});

const formAgendar = $('#form-agendar');
const horas = formAgendar.hora;
for (let h = 0; h < 24; h++) {
  const valor = `${String(h).padStart(2, '0')}:00`;
  horas.append(el('option', { value: valor, textContent: valor }));
}
horas.value = '08:00';
const amanha = new Date(Date.now() + 86400000);
formAgendar.dia.value = amanha.toLocaleDateString('sv-SE');
formAgendar.dia.min = hoje();
formAgendar.dia.addEventListener('change', atualizarHoras);
setInterval(atualizarHoras, 60000);
atualizarHoras();

mostrar();
