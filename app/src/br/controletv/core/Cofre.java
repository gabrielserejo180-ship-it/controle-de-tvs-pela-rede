package br.controletv.core;

/** Guarda chaves e certificados entre aberturas do app. */
public interface Cofre {
    String ler(String chave);
    void gravar(String chave, String valor);
}
