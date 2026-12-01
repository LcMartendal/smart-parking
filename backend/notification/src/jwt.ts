import { createHmac, timingSafeEqual } from 'node:crypto';
import { HttpException, HttpStatus } from '@nestjs/common';

export interface Usuario {
  id: string;
  perfil: string;
  email?: string;
}

/** Valida um JWT HS256 emitido pelo Parking. */
export function verificarJwt(authorization: string | undefined, chave: string): Usuario {
  if (!authorization?.toLowerCase().startsWith('bearer ')) {
    throw new HttpException('token ausente', HttpStatus.UNAUTHORIZED);
  }
  const partes = authorization.slice(7).split('.');
  if (partes.length !== 3) throw new HttpException('token inválido', HttpStatus.UNAUTHORIZED);
  const esperado = createHmac('sha256', chave).update(`${partes[0]}.${partes[1]}`).digest();
  const recebido = Buffer.from(partes[2], 'base64url');
  if (recebido.length !== esperado.length || !timingSafeEqual(recebido, esperado)) {
    throw new HttpException('token inválido', HttpStatus.UNAUTHORIZED);
  }
  let c: any;
  try {
    c = JSON.parse(Buffer.from(partes[1], 'base64url').toString('utf8'));
  } catch {
    throw new HttpException('token inválido', HttpStatus.UNAUTHORIZED);
  }
  if (typeof c.exp !== 'number' || c.exp < Date.now() / 1000) {
    throw new HttpException('token expirado', HttpStatus.UNAUTHORIZED);
  }
  return { id: c.sub, perfil: c.perfil, email: c.email };
}
