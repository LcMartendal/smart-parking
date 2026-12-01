// Simulador de catraca: lê o QR pela câmera (quando o navegador permite) e tira a foto do carro.
// A chave do dispositivo é digitada pelo operador e não é guardada em lugar nenhum.
(() => {
  const $ = (seletor) => document.querySelector(seletor);
  let camera = null;
  let detector = null;
  let leitura = null;
  let fotoB64 = null;

  function status(msg, erro) {
    const el = $('#status');
    el.textContent = msg;
    el.classList.toggle('erro', !!erro);
  }

  async function ligarCamera() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      return status('Este navegador não dá acesso à câmera. Abra pelo endereço localhost ou use HTTPS.', true);
    }
    try {
      camera = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
      const video = $('#video');
      video.srcObject = camera;
      await video.play();
      $('#btn-foto').disabled = false;
      if ('BarcodeDetector' in window) {
        detector = new BarcodeDetector({ formats: ['qr_code'] });
        leitura = setInterval(lerQr, 500);
        status('Câmera ligada. Aponte para o QR code na tela do celular.');
      } else {
        status('Câmera ligada. Este navegador não lê QR pela câmera: copie o código do QR no sistema e cole abaixo.');
      }
    } catch (e) {
      status('Não consegui usar a câmera (' + e.name + ').', true);
    }
  }

  async function lerQr() {
    try {
      const achados = await detector.detect($('#video'));
      if (achados.length && achados[0].rawValue && achados[0].rawValue !== $('#qr').value) {
        $('#qr').value = achados[0].rawValue;
        status('QR code lido.');
      }
    } catch (_) { /* quadro sem QR: segue lendo */ }
  }

  function tirarFoto() {
    const video = $('#video');
    if (!video.videoWidth) return status('A câmera ainda não está pronta. Tente de novo.', true);
    const canvas = $('#canvas');
    const escala = Math.min(1, 1280 / video.videoWidth);
    canvas.width = Math.round(video.videoWidth * escala);
    canvas.height = Math.round(video.videoHeight * escala);
    canvas.getContext('2d').drawImage(video, 0, 0, canvas.width, canvas.height);
    const url = canvas.toDataURL('image/jpeg', 0.85);
    fotoB64 = url.split(',')[1];
    $('#previa').src = url;
    $('#previa').hidden = false;
    status('Foto do carro capturada.');
  }

  async function chamar(caminho, corpo) {
    const chave = $('#chave').value.trim();
    if (!chave) { status('Informe a chave do dispositivo.', true); return null; }
    const r = await fetch(caminho, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Device-Key': chave },
      body: JSON.stringify(corpo),
    });
    const dados = await r.json().catch(() => ({}));
    return { codigo: r.status, dados };
  }

  function mostrar(titulo, classe, linhas) {
    const box = $('#resultado');
    box.className = 'resultado ' + classe;
    box.replaceChildren();
    const t = document.createElement('strong');
    t.textContent = titulo;
    box.append(t);
    const lista = document.createElement('dl');
    for (const [k, v] of linhas) {
      const dt = document.createElement('dt');
      dt.textContent = k;
      const dd = document.createElement('dd');
      dd.textContent = v;
      lista.append(dt, dd);
    }
    box.append(lista);
    box.hidden = false;
  }

  function recusado(codigo, dados, acao) {
    const motivo = dados.message || {
      401: 'chave de dispositivo inválida ou QR inválido',
      400: 'dados inválidos (verifique a foto em base64)',
      409: 'entrada recusada pelo sistema',
    }[codigo] || 'erro no servidor';
    mostrar(`${acao} recusada`, 'negado', [['Código HTTP', String(codigo)], ['Motivo', motivo]]);
    status(`${acao} recusada: ${motivo}.`, true);
  }

  async function registrarEntrada() {
    const qr = $('#qr').value.trim();
    if (!qr) return status('Leia ou cole o código do QR.', true);
    if (!fotoB64) return status('Tire a foto do carro antes de registrar a entrada.', true);
    const res = await chamar('/api/catraca/entrada', { qr, foto: fotoB64 });
    if (!res) return;
    if (res.codigo === 200) {
      fotoB64 = null;
      $('#previa').hidden = true;
      mostrar('Entrada registrada', 'ok', Object.entries(res.dados).map(([k, v]) => [k, String(v)]));
      status('Entrada registrada.');
    } else {
      recusado(res.codigo, res.dados, 'Entrada');
    }
  }

  async function registrarSaida() {
    const qr = $('#qr').value.trim();
    if (!qr) return status('Leia ou cole o código do QR.', true);
    const res = await chamar('/api/catraca/saida', { qr });
    if (!res) return;
    if (res.codigo === 200) {
      mostrar('Saída registrada', 'ok', Object.entries(res.dados).map(([k, v]) => [k, String(v)]));
      status('Saída registrada.');
    } else {
      recusado(res.codigo, res.dados, 'Saída');
    }
  }

  $('#btn-camera').addEventListener('click', ligarCamera);
  $('#btn-foto').addEventListener('click', tirarFoto);
  $('#btn-entrada').addEventListener('click', registrarEntrada);
  $('#btn-saida').addEventListener('click', registrarSaida);
  window.addEventListener('pagehide', () => {
    clearInterval(leitura);
    if (camera) camera.getTracks().forEach((t) => t.stop());
  });
})();
