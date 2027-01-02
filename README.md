# Controle de TVs pela rede

App Android que acha as TVs da rede e as controla pelos caminhos que o fabricante deixa abertos, sem pedir autorização na TV sempre que isso é possível.

## Como decide

1. Ouve os anúncios SSDP e testa as portas de TV nos endereços da rede do celular.
2. Testa todos os protocolos que cada TV oferece.
3. Para cada tecla, usa primeiro o caminho que já respondeu sem autorização e passa ao seguinte se falhar.
4. Só pede autorização quando você toca em "Liberar setas e botões". A chave recebida fica salva.
5. Quando a TV bloqueia, o diagnóstico mostra o motivo.

## Caminhos

| Caminho | TVs | Teclas | Autorização |
|---|---|---|---|
| Roku ECP | Roku | todas, menos Entrada e Parar | não, salvo se "Controle por apps móveis" estiver limitado |
| JointSpace | Philips antigas | todas | não; modelos com PIN são só identificados |
| Viera | Panasonic antigas | todas | não; modelos criptografados são só identificados |
| IRCC-IP | Sony | todas | chave criada uma vez na TV, ou nenhuma se ela estiver configurada assim |
| DLNA | várias marcas | volume, mudo, play, pausa, parar | normalmente não |
| Google Cast | Android TV, Google TV, Chromecast | volume, mudo | não |
| DIAL | várias marcas | abrir YouTube e Netflix | normalmente não |
| Tizen | Samsung 2016 em diante | todas | aviso na TV na primeira vez; a chave continua valendo se o IP mudar |
| Porta 55000 | Samsung 2010 a 2013 | todas, menos Início | aviso na TV na primeira vez |
| Android TV Remote v2 | Android TV, Google TV | todas | código mostrado na TV, uma vez |
| webOS | LG | todas, menos Entrada | aviso na primeira vez |
| Infravermelho | Samsung, LG, Sony | quase todas | nunca; o celular precisa ter emissor |
| Wake-on-LAN | TVs que informam o MAC | ligar | não |

Só identificadas, ainda sem controle: Vizio, Hisense VIDAA e Samsung 2014 e 2015. Todas exigem um código ou aceite na TV.

O app não tenta adivinhar PIN, não usa chaves de terceiros e não explora falhas.

## Ligar e desligar

Com a TV ligada, o app usa um caminho já autorizado e, quando a TV informa o próprio estado, confere se ela desligou mesmo. Com a TV desligada, manda Wake-on-LAN, que só funciona na mesma rede e se a TV permitir.

## Sem Wi-Fi

- Perto da TV: ligue o ponto de acesso do celular e conecte a TV nele.
- Longe de casa: é preciso uma VPN até a rede da TV. Digite o IP na aba "Pelo IP".
- "Descobrir por tentativa" testa a faixa do celular, as das TVs conhecidas e as mais comuns dos roteadores.

## Pastas

- `app/src/br/controletv/core`: protocolos, sem dependência do Android
- `app/src/br/controletv/MainActivity.java` e `app/assets/index.html`: app e tela
- `app/testar.sh`: testa os protocolos com TVs simuladas
- `app/compilar.sh`: gera `app/saida/ControleTV.apk`
- `descobrir-tv.html`: versão anterior, só busca o IP pelo navegador

Os testes usam TVs simuladas. Falta confirmar em aparelhos reais.

## Referências

Protocolos conferidos com [samsung-tv-ws-api](https://github.com/xchwarze/samsung-tv-ws-api) (LGPL-3.0) e [androidtvremote2](https://github.com/tronikos/androidtvremote2) (Apache-2.0). O código deste app é próprio; a segunda só é usada nos testes.
