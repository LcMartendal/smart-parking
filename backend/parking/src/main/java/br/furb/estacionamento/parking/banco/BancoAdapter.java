package br.furb.estacionamento.parking.banco;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Contrato com o banco (D-11). O Parking só conhece estes dois pedidos; a implementação atual é
 * simulada. Os dois são idempotentes pela chave: a mesma chave devolve sempre o mesmo resultado (RN-15).
 */
public interface BancoAdapter {

    boolean cobrar(UUID chave, BigDecimal valor) throws InterruptedException;

    boolean estornar(UUID chave, BigDecimal valor) throws InterruptedException;
}
