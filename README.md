# Controle de TVs pela rede

App Android que acha as TVs da rede e as controla pelos caminhos que o fabricante deixa abertos, sem pedir autorização na TV sempre que isso é possível.

## Como decide

1. Ouve os anúncios SSDP e testa as portas de TV nos endereços da rede do celular.
2. Testa todos os protocolos que cada TV oferece.
3. Para cada tecla, usa primeiro o caminho que já respondeu sem autorização e passa ao seguinte se falhar.
4. Só pede autorização quando você toca em "Pedir autorização agora". A chave recebida fica salva.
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
| Tizen | Samsung 2016 em diante | todas | modelos com chave podem mostrar um aviso na primeira vez |
| webOS | LG | todas, menos Entrada | aviso na primeira vez |
| Infravermelho | Samsung, LG, Sony | quase todas | nunca; o celular precisa ter emissor |
| Wake-on-LAN | TVs que informam o MAC | ligar | não |

Só identificadas, ainda sem controle: Vizio, Hisense VIDAA, Samsung 2010 a 2015 e as setas do Android TV. Todas exigem um código ou aceite na TV.

O app não tenta adivinhar PIN, não usa chaves de terceiros e não explora falhas.

## Pastas

- `app/src/br/controletv/core`: protocolos, sem dependência do Android
- `app/src/br/controletv/MainActivity.java` e `app/assets/index.html`: app e tela
- `app/testar.sh`: testa os protocolos com TVs simuladas
- `app/compilar.sh`: gera `app/saida/ControleTV.apk`
- `descobrir-tv.html`: versão anterior, só busca o IP pelo navegador

Os testes usam TVs simuladas. Falta confirmar em aparelhos reais.
