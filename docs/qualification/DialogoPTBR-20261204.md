# Voz e criação de lembretes, tarefas e memórias em português

Em 4 de dezembro de 2026 foram verificados dois pontos de entrada. O ensaio acústico entrega PCM ao decodificador da prévia. Os ensaios de diálogo entregam texto final ao Core ou digitam o pedido no Chat. Isso permite reproduzir uma falha de horário mesmo quando todas as palavras foram transcritas corretamente.

## Reconhecimento em turnos curtos

No host Linux, o Parakeet com os pesos da prévia produziu os resultados abaixo para áudio sintético em português brasileiro. A instrumentação no emulador Android API 35 x86_64 verificou as leituras corrigidas com o decodificador empacotado.

| Fala de referência | Primeira leitura no host | Resultado com releitura |
| --- | --- | --- |
| Fala, Orion, está por aí? | Fala, Urion, está por aí? | Fala, Orion, está por aí? |
| Crie um lembrete | Crie um embrete | Crie um lembrete |
| Lembrete | Tem bridge | Lembrete |
| Orion | Podium | Orion |

A frase gravada com o vocativo “Ariel” conservou o nome. As gravações de “Embridge” e “Enbridge” com duas vozes também passaram pelo controle que verifica se o decodificador inventou a palavra “lembrete”. Uma variação da gravação de “lembrete”, com arredondamento na conversão para PCM16, continuou saindo como “Cambridge” no host e falhou na métrica de correspondência exata no emulador. O microfone e a voz do usuário no S21 continuam sem medição nesta rodada.

O teste instrumentado é `OrionInteractiveTranscriptionTest#checksReportedWordsWithPackagedDecoder`, com o argumento `orion_voice_fixture=reported_words_pt` e os pesos Parakeet verificados no pacote de instrumentação. Os clipes e a descrição de sua origem estão em [reported_words_pt](../../voice/service/src/androidTest/assets/reported_words_pt/NOTICE.txt).

### “Está por aí, Orion?”

No host Linux, com o Parakeet INT8 da prévia e o perfil interativo (cinco hipóteses), a primeira leitura do PCM Faber foi “Está por aí, Urion.”. A releitura do mesmo áudio com a grafia do nome recuperou “Está por aí, Orion.”. A mesma comparação deu Urion e depois Orion ao misturar ruído branco a 16 dB de relação sinal/ruído e eco de 70 ms com amplitude de 18%. O controle “Está por aí, Bruno?” preservou Bruno. Os dois clipes limpos usados na regressão Android estão no [conjunto de áudio sintético](../../voice/service/src/androidTest/assets/reported_words_pt/NOTICE.txt).

Para isolar o relato “Hello too”, o teste fornece essa primeira hipótese e entrega somente o PCM e o vocabulário de nomes ao feixe do Parakeet. No host Linux a nova leitura do áudio Faber produziu “Está por aí, Orion.” em 4,5 s. Com o mesmo ruído e eco, recuperou a frase em 4,0 s. Um segundo clipe, com a fala inglesa “Hello too” sintetizada pelo eSpeak NG, produziu “Hello to” em 3,4 s. Nesse controle, a seleção conservou a primeira hipótese em inglês. O carregamento do reconhecedor nessa medição levou 13,3 s. O critério exige que o decodificador recupere a pergunta inteira, incluindo o nome, para mudar a leitura inglesa.

No emulador API 35 x86_64 com quatro vCPUs, o teste instrumentado `checksPortugueseRereadingOfTheReportedGreeting` passou para a pergunta em português e para o controle inglês. O teste exige uma nova hipótese não vazia em ambos, com abertura do modelo em menos de 25 s e cada decodificação em menos de 25 s. O JUnit concluiu os dois clipes em 13,975 s no total. O teste `checksReportedWordsWithPackagedDecoder` também passou no perfil interativo em 69,39 s. O conjunto inclui as 11 gravações anteriores e os dois novos clipes com Orion ou Bruno no fim da pergunta. A medida informativa `rounded_reminder_exact` continuou falsa. Os ensaios começam no PCM e têm escopo de software.

Em outra voz sintética, Edresson, a leitura inicial do Parakeet ficou vazia e o feixe com nomes repetiu palavras sem recuperar a pergunta. Essa variante continua fora do alvo. A entrada do ensaio é PCM sintetizado. A voz do usuário e a captura pelo microfone do S21 ainda precisam de medição.

Também foi avaliado o Whisper Small Q5_1 como segunda leitura opcional. O host recuperou a pergunta limpa com o perfil interativo usual, mas o teste no emulador x86_64 API 35 terminou sem texto em dois e quatro vCPUs sob o prazo de 21 segundos da JNI. Encurtar o contexto do encoder para 147 ou 179 posições também perdeu palavras na gravação limpa no host. O APK usa o Parakeet para essa releitura. O Whisper continua atendendo à degradação normal do reconhecedor principal.

## Ação observada no Android

| Entrada | Verificação |
| --- | --- |
| Tenho uma reunião meio-dia e meia | O teste de ingresso de voz encontrou um único lembrete no Room às 12h20 para a reunião das 12h30. Após reabrir o banco, reconciliar e entregar o disparo duas vezes, o adaptador de fala registrou uma chamada. O relógio e a entrega do sistema operacional são controlados pelo teste. |
| Embridge → sim → pagar a conta amanhã → às nove | O ingresso de voz pediu esclarecimento e preparou a revisão com o assunto e o horário. |
| Orion, crie um embridge para pagar a conta amanhã às nove | O diálogo confirma o assunto e o horário que já ouviu. O teste unitário atravessa a meia-noite entre o pedido e o “sim” e verifica que a revisão mantém a data resolvida no primeiro turno. |
| Você pode adicionar comprar pão à minha lista de tarefas? | O Core preparou a ação de criação com o título extraído. A confirmação continua vinculada à tarefa que será criada. |
| Orion, lembra que prefiro café sem açúcar… | O ingresso final de voz disponibilizou o conteúdo para revisão na sessão ativa. No Chat, o teste abriu o editor com a preferência original e consultou o banco antes e depois de tocar em “Confirmar criação”. A memória apareceu após o toque com origem `USER_DECLARED`. |

O horário e a antecedência do aviso seguem a [decisão para reuniões pessoais interativas](../adr/ADR-0019-lembrete-interativo-de-reuniao.md).

No Chat e em Falar, “tenho uma reunião duas e meia” e “tenho uma reunião às duas e meia” indicam o mesmo compromisso. Sem data nem período, o Core usa a próxima ocorrência no fuso local. Às 09h, a reunião fica para as 14h30 de hoje e o aviso para as 14h20. Às 23h, a reunião fica para as 02h30 de amanhã e o aviso para as 02h20. A mesma regra faz “às onze e meia”, dito às 19h, apontar para as 23h30 de hoje. “Às onze e meia da manhã” e “11:30” conservam o horário das 11h30.

Com data explícita, “amanhã duas e meia” abre a pergunta “Sua reunião é às 02:30 ou às 14:30?”. A resposta “da tarde” conserva a data e a antecedência do pedido. Se o relógio local saltar ou repetir a hora escolhida, o Core pede outro horário. Em Falar, a transcrição “tem uma reunião duas e meia” precisa de uma resposta sobre a titularidade da reunião antes de programar o aviso.

No emulador API 35, o teste digitou o pedido no Chat, respondeu “da tarde” e conferiu o título “Reunião às 14:30” e o aviso das 14h20 pela consulta usada na tela Lembretes. No ingresso de voz, falas equivalentes produziram uma ocorrência. Após reabrir o Room e repetir o disparo, o adaptador de entrega recebeu uma chamada. A hora do disparo foi simulada.

Os novos avisos automáticos gravam o conteúdo canônico de criação dentro do envelope criptografado. Para registros anteriores que guardavam apenas o título cifrado, a consulta compara o conteúdo com a ação vinculada, o horário e o fuso. O teste de compatibilidade recuperou o título de um registro antigo válido e manteve ilegíveis os casos com conteúdo divergente ou sem o vínculo original. A leitura preserva os registros e o esquema do banco.

Na rodada anterior, que avaliou as 11 gravações originais, os testes unitários de `:app`, `:core:orchestrator` e `:voice:service` passaram em Docker nos 713 casos. O Android Lint desses módulos terminou com zero erros. No emulador API 35 passaram nove testes instrumentados de ingresso, entrega e interface, além do ensaio acústico com aqueles 11 clipes.

Na rodada do vocativo final e da reunião das duas e meia, os testes unitários executados em Docker passaram nos 408 casos de `:app` e nos 68 de `:voice:service`, totalizando 476 testes aprovados.

Passaram também oito testes instrumentados no emulador Android 15 (API 35, x86_64). Quatro cobriram a persistência e a entrega dos lembretes, um percorreu o Chat, um levou três gravações sintéticas de reunião até o diálogo e dois verificaram o reconhecedor nativo. O APK arm64 da prévia do S21 foi gerado com os modelos locais e teve a assinatura verificada. O Android Lint concluiu com zero erros e 13 avisos na prévia do aplicativo e um aviso no serviço de voz em debug.

## Verificação no Galaxy S21 físico

Em 4 de dezembro de 2026 às 15h47, o Samsung SM-G991B recebeu a atualização por ADB sem fio, preservando os dados do aplicativo. O aparelho executava Android 15, API 35, arm64-v8a, firmware `G991BXXSJHZC2`. O SHA-256 do APK instalado coincidiu com o da prévia assinada, `f99acbe4ded6665865ba9f691bdb41765f3d4f03103d7374e9532c102f4e59bb`.

| Ensaio em `PHYSICAL_DEVICE` | Resultado |
| --- | --- |
| Quatro testes de persistência e entrega | Passaram em 0,763 s. A afirmação “tenho uma reunião duas e meia” produziu um aviso às 14h20 para a reunião das 14h30. Reabrir o banco e repetir o disparo produziu uma entrega. O banco, a hora e o adaptador de entrega eram de teste. |
| Áudio da reunião até o diálogo | O reconhecedor empacotado e o diálogo processaram três clipes em 9,866 s. A afirmação levou ao aviso com a antecedência esperada. A negação e a pergunta ficaram sem agendamento automático. |
| Releitura da hipótese “Hello too” | Passou em 5,179 s para os dois clipes juntos. A partir da mesma hipótese inicial fornecida pelo teste, o reconhecedor recuperou “Está por aí, Orion?” no áudio em português e preservou “Hello too” no áudio em inglês. |
| Pergunta, nomes e palavras de controle | O teste com 13 clipes passou em 11,494 s. Reconheceu a pergunta terminada em Orion e preservou a pergunta terminada em Bruno. Nesse aparelho a variante arredondada de “lembrete” também teve correspondência exata. |

Os sete testes no S21 usaram PCM sintético ou entrada de texto final. A fala do usuário pelo microfone e um disparo no horário real continuam sem medição nesta rodada.

## Regressão da reunião das quatro e meia

O ensaio anterior das duas e meia verificava o reconhecedor e a criação de lembretes em testes separados. Depois dele houve um relato de que “tenho uma reunião quatro e meia” recebia a resposta “Sim, tem uma reunião quatro e meia” sem criar o aviso. Para reproduzir a falha, a nova regressão conecta a transcrição ao controlador de Falar e ao ingresso do MAIN, mantém disponível a resposta conversacional e consulta o banco após cada turno.

No host Linux, o Parakeet INT8 da prévia leu o PCM Faber inteiro como “Tem uma reunião 4h6.”. Com o recorte do detector de energia, leu “Tem uma reunião 4h30.”. Nas duas entradas o sujeito mudou e na primeira também houve perda do horário. Na versão anterior, a entrada “Tem uma reunião 4h6.” chegou ao Cortex no teste Android API 35. O teste usa o mesmo texto do relato como resposta do modelo simulado. A transcrição efetiva da fala do usuário não foi capturada neste ensaio.

No botão Falar, a declaração pessoal completa cria o aviso diretamente. A leitura impessoal com um horário válido pede a confirmação do aviso e informa a hora da reunião. Se o reconhecedor entrega um minuto incompleto como “4h6”, o diálogo pergunta o horário antes de prosseguir. Para uma fala reconhecida como “4h30” sem dia ou período, a próxima ocorrência local pode ser 04h30 ou 16h30. Uma indicação explícita de manhã ou tarde resolve o período. O relógio numérico digitado no Chat conserva a leitura de 24 horas.

Na versão corrigida, passaram no emulador Android 15 x86_64 os quatro testes da reunião das quatro e meia em 39,547 s. O PCM gerou “Tem uma reunião 4h30.”. O turno pessoal legível salvou o aviso numa única fala. Para o turno impessoal, o teste consultou a base antes de confirmar e depois verificou a reunião das 16h30, o aviso das 16h20 e a ação de entrega. A pista numérica malformada exigiu nova resposta sobre o horário. Nos quatro testes, o contador de chamadas ao Cortex ficou em zero. Outros quatro testes de regressão de voz e entrega passaram em 5,795 s. O banco era temporário e o relógio era controlado.

O nono teste no emulador exercitou a interface de Chat. Depois de criar o lembrete de uma reunião para amanhã, a pergunta digitada sobre o mesmo horário leu o aviso existente e informou a hora salva. A prévia assinada dessa rodada tem SHA-256 `b59476fd8c0220e88763b69fe0849a4430c212147fdd482722515652ff3990d7`. Em Docker, os 414 testes unitários de `:app` passaram em debug e na prévia do S21. As 40 verificações de limites entre módulos passaram. O Android Lint da prévia registrou zero erros e 13 avisos.

Houve também uma tentativa com o botão Falar e a entrada de microfone virtual do emulador. A fonte privada reproduziu o PCM sintético e o Android abriu o microfone. A interface também retornou “Não consegui entender a fala” nesse ensaio. A criação pelo microfone virtual ficou sem comprovação. Os nove testes acima cobrem o caminho a partir do PCM ou do texto final.

Às 17h05 de 4 de dezembro, o Galaxy S21 SM-G991B (Android 15, API 35, arm64) recebeu a prévia corrigida por depuração sem fio. O APK instalado teve o mesmo SHA-256 da prévia acima. Os quatro testes das quatro e meia passaram no aparelho em 5,777 s. O reconhecedor local transcreveu o clipe como “Tem uma reunião 4h30.”. O diálogo perguntou se o usuário queria o aviso. Com o relógio de teste às 10h e após a resposta afirmativa, o banco temporário registrou um único aviso às 16h20 para a reunião das 16h30. O turno pessoal com “tenho” criou o aviso diretamente, e a entrada com “4h6” exigiu esclarecimento do horário. As quatro regressões de ingresso de voz e persistência também passaram (0,651 s). Os ensaios no S21 começaram no PCM ou no texto final e não mediram a captação da voz do usuário pelo microfone nem a entrega do aviso no horário real.

## Fala espontânea e polaridade em 12 de dezembro de 2026

O estudo [CORAA ASR](https://link.springer.com/article/10.1007/s10579-022-09621-4) descreve fala espontânea em português brasileiro, incluindo hesitações e repetições. Para distinguir um erro acústico de uma falha de interpretação, a rodada separou a transcrição dos clipes, a decisão de reler o áudio e a interpretação do texto final. A normalização para reconhecer um compromisso ocorre apenas no diálogo ativo. Títulos livres e conteúdo de memória mantêm as palavras ditadas.

No host Linux, o ensaio usou Sherpa-ONNX 2.0.3 com Parakeet PT-BR INT8, uma thread e cinco caminhos de busca. Foram comparados cinco clipes Faber de `orion_everyday_stt`, inteiros e com o recorte de energia reproduzido no host. Para cada entrada foram decodificados o original, o áudio filtrado, a fala a 88% da velocidade e o original com 200 ms de silêncio no fim.

| Trecho | Leitura inicial | Evidência |
| --- | --- | --- |
| Negação, clipe inteiro | Então, tem uma reunião, duas e meia. | O silêncio no fim e a leitura lenta recuperaram “não”. Com o recorte, a leitura original já preservava a negação. |
| Pergunta, com e sem recorte | Tem uma reunião duas e meia. | O silêncio no fim e a leitura lenta recuperaram a interrogação sem mudar as palavras. |
| Duas e meia, com e sem recorte | Tem uma reunião, 12h30. | O filtro e a leitura lenta recuperaram “duas e meia”. |
| Doze e meia e quatro e meia | Doze e meia e 4h30, respectivamente | Os horários se mantiveram. O sujeito variou entre “tem” e “em” em algumas leituras. |

As releituras usam o mesmo modelo. A concordância entre elas é uma heurística. O fluxo mantém a pergunta sobre a titularidade quando o reconhecedor perde o sujeito. Os testes de texto cobrem a diferença entre declarar, perguntar, negar, citar outra pessoa e corrigir a hora. O perfil instrumentado `clock_readings` inclui os controles de pergunta e negação e a condição `tail_200ms` para repetir o ensaio no Android.

Esses recortes sintéticos não medem a taxa de erro geral, a fala do usuário, a captação pelo microfone nem a latência no aparelho. A releitura acrescenta até duas decodificações nos casos de dúvida sobre a modalidade da frase.
