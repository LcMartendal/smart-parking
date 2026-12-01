package br.furb.estacionamento.parking.banco;

import java.math.BigDecimal;
import java.util.UUID;

public interface BancoAdapter {

    boolean cobrar(UUID chave, BigDecimal valor) throws InterruptedException;

    boolean estornar(UUID chave, BigDecimal valor) throws InterruptedException;
}
