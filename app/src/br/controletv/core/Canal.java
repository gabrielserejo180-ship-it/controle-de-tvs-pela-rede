package br.controletv.core;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/** Um caminho de controle (protocolo) de uma TV específica. */
public abstract class Canal {
    public enum Estado {
        /** A TV já respondeu a um comando ou consulta de controle sem pedir autorização. */
        LIVRE,
        /** O protocolo não costuma pedir autorização, mas esta TV ainda não confirmou. */
        PROVAVEL,
        /** Só funciona depois de uma autorização, que este app sabe pedir. */
        PRECISA_AUTORIZAR,
        /** Não dá para usar; o motivo diz por quê. */
        BLOQUEADO
    }

    /** A TV recusou o acesso. A mensagem é mostrada ao usuário. */
    public static class Negado extends IOException {
        public Negado(String m) { super(m); }
    }

    public final String id, nome, ip;
    public volatile Estado estado;
    public volatile String motivo = "";
    /** A TV está mostrando um código e espera que ele seja digitado aqui. */
    public volatile boolean pedeCodigo;
    public String tvNome = "", marca = "", modelo = "", mac = "";
    public final Set<String> teclas = new LinkedHashSet<>();

    protected Canal(String id, String nome, String ip, Estado estado) {
        this.id = id; this.nome = nome; this.ip = ip; this.estado = estado;
    }

    protected Canal com(Collection<String> t) { teclas.addAll(t); return this; }

    public boolean utilizavel() { return estado == Estado.LIVRE || estado == Estado.PROVAVEL; }

    /** Envia a tecla. Lança Negado se a TV recusar, IOException se a rede falhar. */
    public abstract void enviar(String tecla) throws Exception;

    /** Pede autorização (aviso na TV ou chave informada pelo usuário). */
    public void autorizar(String chave) throws Exception { throw new Negado(motivo); }

    /** TRUE ligada, FALSE em espera, null se este caminho não sabe dizer. */
    public Boolean ligada() { return null; }

    /** Apaga a autorização guardada. */
    public void esquecer() {}

    public void fechar() {}
}
