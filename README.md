# Riva

Gravador seco por USB para Android, em português, inglês e
espanhol, com interface em Kotlin e núcleo em Rust.

O Riva nasceu de um problema simples: ligar um pedal ou
microfone USB direto numa caixa de som soa limpo, mas gravar no
celular costuma passar pelo processamento de voz do aparelho,
com ganho automático, supressão de ruído e compressão. O Riva
escolhe a entrada USB pelo nome e grava o sinal como ele chega,
em WAV PCM de 16 bits a 44,1 kHz, sem ganho automático, sem
supressão de ruído e sem normalização escondida.

Versão atual: 1.1.0.

## O que ele faz

- Interface em português, inglês e espanhol, seguindo o idioma
  do sistema por padrão, com escolha manual nos Ajustes entre
  Sistema, Português, English e Español. Trocar o idioma com
  gravação, retorno ou guia em andamento não interrompe a
  sessão: o idioma novo vale ao reabrir o app.

- Detecta as entradas USB de áudio pelo nome que o Android
  enxerga, inclusive duas ligadas por hub. Abrir o app com o
  cabo já ligado, ligar o cabo com o app aberto, reconectar
  e voltar ao app selecionam a entrada sozinhos e acordam o
  medidor, sem tocar em Atualizar lista, que fica no diagnóstico
  dos Ajustes como reserva manual. Uma única entrada conectada seleciona
  sozinha, a escolha guardada volta sozinha ao reconectar e,
  com duas em hub, a escolha só muda pelo toque.
- Fixa a entrada escolhida, pede a fonte crua do Android
  quando o aparelho declara suporte e confere qual entrada
  entrou de verdade antes de gravar. Se o Android rotear para
  outra entrada, a captura para e explica, em vez de gravar o
  microfone errado em silêncio.
- Desliga ganho automático, supressão de ruído e cancelamento
  de eco da sessão quando esses efeitos existem, e mostra o
  resultado no diagnóstico.
- Grava WAV seco em 44,1 kHz, estéreo quando a entrada declara
  dois canais e mono quando declara um só, sem downmix
  escondido. A gravação continua com a tela apagada, com
  notificação e botão de parar.
- Segunda faixa separada opcional: outro aparelho ao mesmo
  tempo, dois USB no hub ou USB mais o microfone interno do
  celular, escolhido pelo nome e nunca o mesmo aparelho nas
  duas faixas. Medidor por faixa, roteamento real conferido
  nas duas capturas e dois WAV separados da mesma sessão,
  começando e parando juntos, agrupados na biblioteca. Se o
  Android silenciar uma captura ou rotear para o aparelho
  errado, a tela avisa em vez de gravar silêncio calado.
- Medidor de nível de verdade em dBFS, com pico, RMS,
  retenção de pico e aviso de clipping, calculado no núcleo
  Rust a partir do PCM cru.
- Retorno de áudio ao vivo, desligado por padrão e com volume
  inicial baixo: ouça a faixa 1, a faixa 2 ou as duas
  misturadas só na cópia ouvida, enquanto monitora e
  enquanto grava. Ligado, ele continua tocando em segundo
  plano e com a tela apagada até ser desligado, com
  notificação visível, ação de desligar e consumo de bateria
  enquanto estiver ligado. Parar a gravação não desliga o
  retorno e desligar o retorno não para a gravação. Volume
  separado e saída escolhida pelo
  nome quando houver mais de uma. No Automático, fone quando
  houver e, sem fone, o alto-falante do celular, nunca a
  saída USB do próprio pedal. O cartão Retorno mostra a
  saída real confirmada pelo Android, os quadros escritos e
  descartados e os volumes do retorno e de mídia do
  aparelho. O ganho vale só para a cópia ouvida, com
  saturação segura, e nunca altera o PCM gravado nem o
  medidor. Se o retorno atrasar, quadros são descartados só
  do retorno, nunca do WAV.
- Faixa guia opcional na aba Guia e retorno:
  escolha um arquivo de áudio pelo seletor de documento do
  Android, sem permissão ampla de armazenamento, com
  permissão persistente de leitura quando o Android der.
  Ao reabrir o app, a guia volta se a permissão ainda valer;
  se não valer, a tela pede para escolher o arquivo de novo.
  Com a guia armada, ela toca junto com a gravação e para
  junto ao parar, inclusive pela notificação. Com a contagem
  de 3 segundos ligada, a gravação começa na hora do toque e
  a guia entra após a contagem, com os primeiros 3 segundos
  do WAV antes dela; sem contagem, a guia começa junto. Se
  a guia terminar antes, a gravação continua, e dá para
  repetir a guia. Volume próprio, saída reaproveitando a
  escolha do cartão Retorno, tocando mesmo com o retorno
  desligado, e prévia com ouvir, pausar e continuar. A guia
  nunca entra no WAV: é só reprodução, sem caminho de
  mistura para o arquivo.
- Onda real da gravação, desenhada do pico de cada bloco
  capturado e rolando enquanto grava, faixa 1 e faixa 2
  separadas. Os picos ficam guardados ao lado do WAV e a
  biblioteca mostra a onda de cada faixa, com toque num
  ponto da onda para ouvir dali. Gravação antiga sem picos
  guardados mostra estado simples, sem quebrar.
- Marcadores durante a gravação: toque em Marcar ponto sem
  parar, os instantes ficam em arquivo lateral junto do WAV,
  fora dos bytes gravados, e na biblioteca a onda mostra os
  marcadores com chips de tempo que pulam a reprodução para
  cada ponto.
- Trecho em repetição na faixa guia: início e fim marcados
  na posição atual, repetindo só o trecho com contagem de
  voltas, e metrônomo gerado no aparelho com andamento,
  compasso 2/4, 3/4, 4/4 ou 6/8, acento no primeiro tempo
  e volume próprio, junto com a guia ou sozinho. Os dois são
  só reprodução e nunca entram no WAV.
- Alinhamento fino entre faixas na biblioteca: deslocar a
  faixa 2 em passos de 1, 10 e 100 ms e exportar cópia
  alinhada com silêncio inicial ou corte, sem mexer nos
  originais.
- Biblioteca das gravações com ouvir, buscar na faixa,
  compartilhar e apagar, agrupando as duas faixas da mesma
  sessão num cartão só. Gravação interrompida por queda do
  app é recuperada na abertura seguinte.
- Calibração de atraso por entrada, com estimativa do
  pipeline de áudio do Android, ajuste manual fino e
  compensação explícita na gravação seguinte: atraso positivo
  apara o começo da faixa, valor negativo acrescenta silêncio
  no começo. Desligar a compensação grava o arquivo bruto.
- Interface simples para celular e tablet: aba Gravar limpa
  só com entrada, faixa 2, nível, onda e botão circular,
  guia e retorno em aba própria, barra inferior inteligente
  que parado mostra gravar, biblioteca e ajustes e gravando
  vira o controle da gravação, animação ao mudar de aba,
  trilho lateral a partir de 600dp e duas colunas quando há
  largura, retrato e paisagem sem travar orientação. Temas
  claro, escuro e preto OLED. Atalhos pesquisáveis por
  função, gravador, microfone e USB, nos três idiomas.
- Atualização automática pelas releases do GitHub do projeto,
  com progresso de download, conferência de tamanho e hash
  quando a release fornece, e instalador do Android para
  confirmar. Sem conta, sem nuvem e sem rastreador: a rede só
  entra na verificação de atualização e no Ko-fi, ao tocar.

## Uso com pedal e microfone USB

Ligue o Tank-G v2 ou outro microfone USB no celular ou no
tablet, direto ou por hub. Abra o Riva, permita o microfone
quando o Android pedir e escolha a entrada pelo nome na tela
Gravar. Espere o aviso de entrada confirmada, confira o
medidor tocando ou falando e toque em Gravar.

Se o nível ficar baixo ou alto demais, ajuste no pedal, no
microfone ou na interface USB. O Riva não corrige ganho por
você, porque corrigir ganho era justamente o problema.

## Limites honestos

- A fonte crua depende do aparelho. Quando o Android não
  declara suporte à fonte sem processamento, o Riva usa a
  fonte de reconhecimento de voz, que a documentação oficial
  descreve sem ganho automático nem supressão de ruído, e
  mostra na tela qual fonte entrou.
- Se a entrada USB não declarar 44,1 kHz, o arquivo sai em
  44,1 kHz, mas o Android pode converter a taxa antes de
  entregar o áudio. O Riva avisa quando isso pode acontecer.
- Captura simultânea de dois aparelhos depende do Android e
  do aparelho: o sistema pode silenciar uma das capturas ou
  recusar o segundo aparelho. O Riva confere o roteamento
  real das duas, lê o aviso de captura silenciada quando o
  Android entrega esse relato e mostra aviso na tela, mas só
  o teste no aparelho real prova a captura simultânea.
- O retorno pelo celular tem atraso perceptível, maior ainda
  no Bluetooth. Com alto-falante e microfone USB, cuidado com
  microfonia. Com um pedal como o Tank-G, o fone direto no
  pedal é o retorno imediato e o retorno do app pode dobrar o
  som se os dois estiverem audíveis.
- A sincronia da faixa guia é de partida, sem trava de
  relógio entre a reprodução e a captura: em gravação longa,
  guia e faixa gravada podem derivar um pouco uma da outra.
  Com a guia no alto-falante e o microfone interno do
  celular na faixa 2, a guia pode vazar pelo ar para a
  faixa 2. Fone recomendado. Fixar a saída da guia pelo
  nome usa recurso do Android 9 em diante; em Android mais
  antigo a guia segue o roteamento padrão do sistema.
- A calibração mede a estimativa que o Android conhece do
  pipeline de captura. Ela não inclui atraso que o sistema não
  conhece, como o do próprio aparelho USB. O ajuste manual
  existe para alinhar de ouvido.
- Sem root, o Android não instala atualização em silêncio. O
  Riva baixa e confere o APK e abre o instalador para você
  confirmar.

## Construção

Interface Android em Kotlin programático, sem dependências
pesadas, e núcleo Rust via NDK para cabeçalho WAV, medidor em
dBFS, compensação de atraso e comparação de versões.

```sh
cargo test --workspace
cd android
gradle assembleDebug
```

O APK de release sai assinado com chave própria. Os segredos
de assinatura ficam fora do repositório e o workflow de
release falha alto sem eles, sem publicar APK sem assinatura.

## Apoie o projeto

Se o Riva ajudar no seu som, você pode apoiar o projeto pelo
Ko-fi: https://ko-fi.com/harleynascimento

## Licença

MIT. Veja o arquivo LICENSE.
