# Comparação do Parakeet em português brasileiro

Ensaio de desenvolvimento em `HOST_LINUX`, 4 de dezembro de 2026. Comparamos os pesos INT8 de dois reconhecedores Parakeet TDT 0.6B v3 no Sherpa-ONNX 2.0.3, em CPU x86_64 com três threads. Os dois receberam exatamente as mesmas amostras PCM mono de 16 bits a 16 kHz. A comparação começa no áudio já segmentado e termina na primeira hipótese do reconhecedor. A captura Android, a releitura contextual do nome, o fallback para Whisper e as ações do Core exigem testes próprios.

## Palavras reconhecidas

A taxa de erro por palavra (WER) é a soma de substituições, inserções e omissões dividida pelo número de palavras de referência. A contagem ignora caixa, pontuação e acentos e mantém a grafia dos números. As porcentagens abaixo usam os totais de palavras de cada lote. Os nove clipes do FLEURS se repetem na condição com ruído.

| Conjunto, busca gulosa | Clipes | Palavras | Multilíngue, erros (WER) | Ajustado para pt-BR, erros (WER) |
| --- | ---: | ---: | ---: | ---: |
| CORAA, linhas 0–23 | 24 | 165 | 38 (23,0%) | 15 (9,1%) |
| CORAA, linhas 24–47 | 24 | 312 | 50 (16,0%) | 31 (9,9%) |
| FLEURS, limpo | 9 | 94 | 2 (2,1%) | 3 (3,2%) |
| FLEURS, volume reduzido, eco e ruído | 9 | 94 | 10 (10,6%) | 5 (5,3%) |
| Controles sintéticos | 13 | 30 | 13 (43,3%) | 8 (26,7%) |

Nos 48 clipes CORAA, os erros passaram de 88 para 46 em 477 palavras (18,4% para 9,6%). O ajuste melhorou 23 clipes, empatou em 22 e piorou três. No primeiro lote, “mais perfeita mais” passou de “Might be the” à referência completa. “Parece um alfinetinho assim” passou de “That's nice” a “parece uma simetria assim”. No FLEURS limpo, uma das diferenças foi “Aero Smith” para o nome escrito “Aerosmith”. Nos controles sintéticos, a leitura comum passou de “Crie um embrete” a “Crie um lembrete”. O nome isolado “Orion” na voz Edresson produziu “Odium” e “Olha um”, respectivamente. O controle inglês “Hello too” produziu “Hello to” nas duas leituras.

### Horários falados em turnos curtos

Na gravação sintética de “tenho uma reunião duas e meia”, a leitura inicial de Falar mostrou “Tem uma reunião, 12h30.” no host e no emulador Android. O mesmo áudio de 33.600 amostras, passado por um filtro passa-baixas de três amostras, produziu “Tem uma reunião, duas e meia.” em ambos. Uma terceira leitura, a 88% da velocidade, confirmou “duas e meia” no host e produziu “Tem uma reunião do 12h30.” no emulador. Reduzir a banda do sinal a 4 kHz também produziu 12h30 no emulador.

Nos turnos curtos, o serviço verifica horários numéricos de 1 a 12 horas e 30 minutos ao final da frase. Adota a leitura por extenso quando as duas releituras concordam na hora, no restante da frase e na modalidade. Se a leitura filtrada diverge na hora e a terceira hipótese não a confirma, Falar pede para repetir e encerra o turno antes de encaminhar texto ao Core. Entre dez clipes sintéticos de relógio comparados no host, as falas “doze e meia”, “meio-dia e meia” e “quatro e meia” conservaram seus horários. O controle negativo preservou o “não”. [Critérios da releitura](../../voice/service/src/main/kotlin/network/orion/voice/service/OrionClockReading.kt) · [Sonda reproduzível no Android](../../app/src/androidTest/kotlin/network/orion/app/voice/OrionEverydayRecordedSpeechTest.kt)

No emulador, o primeiro turno do clipe ambíguo terminou com pedido de repetição. Na repetição com “às quatorze horas e trinta minutos”, o reconhecedor conservou a hora e perdeu o sujeito, produzindo “Em uma reunião às catorze horas e trinta minutos.”. O diálogo ofereceu um aviso para as 14h20 sobre a reunião das 14h30. Aceitar e recusar foram verificados em cópias independentes do mesmo diálogo. Dois controles de meio-dia produziram “Tem uma reunião doze e meia.” e “Em uma reunião às 12h30.”. Nos clipes de negação e pergunta, o emulador perdeu o “não” e o ponto de interrogação, respectivamente. Nenhuma das duas leituras autorizou um compromisso automático. [Instrumentação do aplicativo](../../app/src/androidTest/kotlin/network/orion/app/voice/OrionEverydayRecordedSpeechTest.kt) · [Origem e hashes dos clipes](../../app/src/androidTest/assets/orion_everyday_stt/NOTICE.txt)

Nos clipes cotidianos `3-limpo` e `4-limpo`, o filtro preservou as primeiras hipóteses “Saiu às seis e meia da tarde” e “em uma consulta amanhã ao meio-dia”. O diálogo verifica a interpretação com o usuário quando essas frases deixam o sujeito incerto. [Controles do diálogo](../../app/src/test/kotlin/network/orion/app/voice/OrionSpokenTimeRepairTest.kt)

## Protocolo

- O CORAA vem da divisão pública `test` do DynamicSuperb, revisão `a0151805a46b2f1600263e72e2cebaf2db75207c`. Usamos os primeiros 48 registros em ordem, com a referência no campo `label`. O segundo lote acrescenta outras gravações sem alterar os parâmetros. Os recortes duram de 1,02 a 12,07 segundos. [Fonte do CORAA](https://huggingface.co/datasets/DynamicSuperb/PTBRSpeechRecognition_CORAA/tree/a0151805a46b2f1600263e72e2cebaf2db75207c)
- Os nove arquivos FLEURS pt_br e a ordem dos identificadores estão no script. São seis de `test` e três de `dev`, revisão `70bb2e84b976b7e960aa89f1c648e09c59f894dd`. Reaproveitamos as amostras de fala lida do ensaio anterior e suas referências oficiais. O PCM recebe 4.800 amostras de silêncio à esquerda e 4.000 à direita. Na segunda condição a fala tem ganho 0,13 e o eco tem ganho 0,04 com atraso de 50 ms. Somam-se ruído gaussiano com desvio 42 e tom de 90 Hz de amplitude 70 em unidades PCM16, com a semente fixa do script. [Acervo FLEURS](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/pt_br) · [Ensaio anterior](TranscricaoS21-20261203.md)
- Os controles sintéticos incluem nomes próprios, a palavra “lembrete”, duas grafias de empresas e uma frase em inglês. Cada PCM é lido exatamente como está no conjunto de instrumentação. [Origem das amostras sintéticas](../../voice/service/src/androidTest/assets/reported_words_pt/NOTICE.txt)
- Como controle do perfil de turno curto de Falar, usamos busca por feixe de cinco caminhos nas primeiras oito gravações CORAA de até três segundos. Em 33 palavras, a primeira hipótese passou de 19 erros (57,6%) no multilíngue para sete (21,2%) no pt-BR. Duas gravações tiveram correspondência exata no primeiro reconhecedor e quatro no segundo. O áudio entrou diretamente no feixe, sem a segunda leitura com vocabulário.
- Os resultados estimam a precisão nestes arquivos. A distribuição da fala de uma pessoa no microfone do aparelho pode ser diferente. O autor da exportação atribui o ajuste ao TAGARELA, com aproximadamente 8.972 horas de podcasts em português. Os cartões consultados não fornecem a lista dos áudios usados para treinar o checkpoint. A independência de cada gravação do ensaio em relação ao treinamento permanece sem verificação. [Cartão da exportação](https://huggingface.co/joaorura/parakeet-tdt-0.6b-v3-ptBR-sherpa-onnx-int8/blob/bf31b612b9ea9602c21b9faf0dec038ff2c9a3fc/README.md) · [Checkpoint de origem](https://huggingface.co/alexandreacff/parakeet-tdt-v3-ptBR-30s)

## Resultados no Android

Em 4 de dezembro, o ambiente de desenvolvimento completo gerou em Docker uma prévia `s21CortexPreview` com SHA-256 `e9c8c88f2490f38414b049d003d43faaa5a912c6a5da360860bcb5601801949a`. Essa compilação também incluía mudanças paralelas na síntese de voz. O hash identifica aquele APK histórico. Naquela árvore, passaram 78 testes unitários do serviço de voz e 28 testes de diálogo do aplicativo. A inspeção do APK conferiu os quatro arquivos do modelo com os originais, o aviso de atribuição e a assinatura v2. A avaliação física desse modelo pt-BR no S21 permanece pendente. As instruções abaixo reproduzem a configuração de reconhecimento em um APK de depuração com a voz padrão do Android.

A revisão isolada para publicação foi validada em Docker a partir da base Git `5b67a6f`. Passaram os 64 testes unitários do serviço de voz e os 37 do pacote de voz do aplicativo. Os dois módulos compilaram a instrumentação de depuração com Parakeet. O serviço também compilou na variante padrão, e a verificação das dependências entre módulos passou. No fluxo publicado, aceitar o horário proposto prepara o lembrete para a revisão e a confirmação já exigidas pelo aplicativo.

No emulador Android 15 (API 35, x86_64), três gravações CORAA somaram dez palavras de referência. Cada gravação passou pelo detector Silero e pelo recorte do modo em teste. O modelo anterior e o pt-BR receberam o mesmo recorte em cada comparação.

| Modo | Erros do multilíngue | Erros do pt-BR |
| --- | ---: | ---: |
| Escuta ambiental | 5 | 1 |
| Falar, turno curto | 3 | 2 |

Os dois modos passaram a reconhecer “mais perfeita mais” por inteiro. No trecho “problema de válvula”, o modelo anterior acertou as três palavras e o novo cometeu um erro na escuta ambiental e dois em Falar. São três gravações já incluídas no CORAA acima. [Teste dos dois modos](../../voice/service/src/androidTest/kotlin/network/orion/voice/service/OrionWhisperInstrumentedTest.kt)

O teste de atualização começou com os quatro arquivos verificados do multilíngue no diretório privado do aplicativo. A primeira abertura instalou o perfil pt-BR do APK no mesmo diretório. A conferência posterior dos quatro SHA-256 confirmou a substituição.

Os seis casos de diálogo cotidiano passaram no aplicativo. O usuário pôde confirmar ou recusar o horário do mercado e a consulta de amanhã, mesmo quando a primeira transcrição perdeu o sujeito. Uma negativa e uma reunião atribuída à irmã do falante terminaram sem lembrete. A gravação de “quatro e meia” passou pela sessão Falar até o lembrete das 16h30. [Diálogo com áudio sintético](../../app/src/androidTest/kotlin/network/orion/app/voice/OrionEverydayRecordedSpeechTest.kt) · [Fluxo do lembrete](../../app/src/androidTest/kotlin/network/orion/app/reminderdelivery/OrionReminderDeliveryPipelineTest.kt)

### Saudações, nomes isolados e fala comum

Com o perfil de turno curto no emulador API 35, a fala sintética “Pode ir” produziu **“Pode ir”**. Na comparação no host com os pesos anteriores, esse mesmo PCM produzia “Why you” na primeira leitura e “Orion” com o vocabulário de nomes. No emulador, “Oi, Orion”, “Fala, Orion, está por aí?” e “Está por aí, Orion?” também tiveram correspondência exata após normalizar pontuação, caixa e acentos. As perguntas dirigidas a Ariel e Bruno preservaram os nomes. [Instrumentação dos turnos curtos](../../voice/service/src/androidTest/kotlin/network/orion/voice/service/OrionInteractiveTranscriptionTest.kt)

O pt-BR errou nas duas gravações de “Orion” isolado. No emulador, a voz Edresson produziu “Olha um” e a Faber produziu “Júlio”. A gravação literal de “Olha um” também produziu “Olha um”. Em quatro variações de vocabulário com “Orion” e “Júlio” concorrendo, o PCM Faber de “Orion” e o primeiro PCM literal de “Júlio” tiveram resultados idênticos em cada comparação, “Júlio” ou “Júlio Júlio”. O aplicativo conservou “Júlio”. A saudação literal “Oi, Júlio” saiu correta. Uma segunda tomada de “Júlio” saiu como “Tchau, eu”. A instrumentação registra esses acertos e erros por gravação. [Origem e identificação dos clipes](../../voice/service/src/androidTest/assets/reported_words_pt/NOTICE.txt)

## Reprodução no host

O script compara as duas pastas de pesos locais e lê os conjuntos públicos em disco. Use Python 3.13 em um ambiente virtual. A preparação do script reproduziu byte a byte os 79 recortes usados nas medições. Os comandos abaixo partem da raiz do repositório. A etapa de preparação usa a rede e requer cerca de 3 GB de espaço para os conjuntos e os dois modelos. A inferência pode rodar offline. [Script de comparação](../../scripts/benchmark/compare-parakeet-ptbr.py)

```bash
work=build/qualificacao-asr-ptbr
mkdir -p "$work/data" "$work/ptbr"
python3 -m venv "$work/env"
"$work/env/bin/pip" install sherpa-onnx==2.0.3 numpy==2.5.5 soundfile==0.14.0 pyarrow==24.0.0

coraa=https://huggingface.co/datasets/DynamicSuperb/PTBRSpeechRecognition_CORAA/resolve/a0151805a46b2f1600263e72e2cebaf2db75207c
curl -fL "$coraa/data/test-00000-of-00001.parquet" -o "$work/data/coraa.parquet"
fleurs=https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/pt_br
for split in dev test; do
    curl -fL "$fleurs/$split.tsv" -o "$work/data/$split.tsv"
    curl -fL "$fleurs/audio/$split.tar.gz" -o "$work/data/$split.tar.gz"
done

baseline=sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8
curl -fL "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$baseline.tar.bz2" -o "$work/baseline.tar.bz2"
tar -xjf "$work/baseline.tar.bz2" -C "$work"
ptbr=https://huggingface.co/joaorura/parakeet-tdt-0.6b-v3-ptBR-sherpa-onnx-int8/resolve/bf31b612b9ea9602c21b9faf0dec038ff2c9a3fc
for file in encoder.int8.onnx decoder.int8.onnx joiner.int8.onnx tokens.txt; do
    curl -fL "$ptbr/$file" -o "$work/ptbr/$file"
done
"$work/env/bin/python" scripts/benchmark/compare-parakeet-ptbr.py \
    --data "$work/data" --baseline "$work/$baseline" --candidate "$work/ptbr"
```

O encoder multilíngue tem SHA-256 `1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479`. O encoder pt-BR tem SHA-256 `260aff7bf778b016b42385e186d88a57224bd6958001993dbb6070a9a75b6690`. O `tokens.txt` nos dois conjuntos tem SHA-256 `d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d`. [Distribuição multilíngue](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) · [Exportação pt-BR](https://huggingface.co/joaorura/parakeet-tdt-0.6b-v3-ptBR-sherpa-onnx-int8/tree/bf31b612b9ea9602c21b9faf0dec038ff2c9a3fc)

## Reprodução da comparação no emulador Android

A instrumentação usa três gravações públicas do primeiro lote CORAA. Para cada gravação, passa os quadros pelo detector ambiental e pelo detector do botão Falar com Silero. Cada modelo recebe o mesmo segmento dentro do respectivo perfil. São dez palavras de referência por modelo e perfil. A instrumentação informa a distância de edição por identificador e o total de erros, incluindo artigos inseridos. A asserção final compara a soma dos dois perfis. [Teste Android](../../voice/service/src/androidTest/kotlin/network/orion/voice/service/OrionWhisperInstrumentedTest.kt)

Partindo dos arquivos e do ambiente Python da reprodução no host, extraia os três PCMs com a mesma conversão usada para medir a WER. O script abaixo lê apenas as primeiras linhas do CORAA.

```bash
work=build/qualificacao-asr-ptbr
baseline=sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8
"$work/env/bin/python" - "$work" <<'PY'
from pathlib import Path
from runpy import run_path
import sys

work = Path(sys.argv[1])
clips = work / 'coraa-android'
clips.mkdir(exist_ok=True)
needed = {'127804_nurc_', '128020_nurc_', '128221_nurc_'}
fixtures = run_path('scripts/benchmark/compare-parakeet-ptbr.py')['fixtures']
for group, key, _, pcm in fixtures(work / 'data'):
    if group == 'CORAA-1' and key in needed:
        pcm.astype('<i2', copy=False).tofile(clips / (key + '.pcm'))
        needed.remove(key)
        if not needed:
            break
assert not needed, needed
PY
```

Compile o APK de instrumentação em Docker e instale pelo ADB do host. Os comandos usam `adb -e` com um único emulador Android x86_64 ativo. O preparo abaixo grava o modelo pt-BR em `no_backup/orion_parakeet_v3` e o multilíngue em `files/orion_public_stt/baseline/orion_parakeet_v3` no pacote de teste. O teste chama o verificador SHA-256 para cada conjunto antes de abrir os modelos.

```bash
curl -fL https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-static-link-onnxruntime-2.0.3.aar -o "$work/sherpa.aar"
docker compose run --rm android-build -PorionAmbientQualification=true \
    "-PorionAmbientParakeetAar=$work/sherpa.aar" :voice:service:assembleDebugAndroidTest
adb -e install -r -t voice/service/build/outputs/apk/androidTest/debug/service-debug-androidTest.apk
pkg=network.orion.voice.service.test
public=files/orion_public_stt
old=$public/baseline/orion_parakeet_v3
new=no_backup/orion_parakeet_v3
adb -e shell run-as "$pkg" mkdir -p "$old" "$new"
files=(encoder.int8.onnx decoder.int8.onnx joiner.int8.onnx tokens.txt)
tar -C "$work/$baseline" -cf - "${files[@]}" | adb -e shell -T run-as "$pkg" tar -xf - -C "$old"
tar -C "$work/ptbr" -cf - "${files[@]}" | adb -e shell -T run-as "$pkg" tar -xf - -C "$new"
tar -C "$work/coraa-android" -cf - 127804_nurc_.pcm 128020_nurc_.pcm 128221_nurc_.pcm | adb -e shell -T run-as "$pkg" tar -xf - -C "$public"
adb -e shell am instrument -w -r -e orion_voice_fixture coraa_pt_br \
    -e class 'network.orion.voice.service.OrionWhisperInstrumentedTest#recognizesShortBrazilianSpeechAfterBothCapturePaths' \
    "$pkg/androidx.test.runner.AndroidJUnitRunner"
```

### Reprodução dos horários sintéticos

Para empacotar o Parakeet no aplicativo de depuração, use a pasta de pesos pt-BR preparada no host e o AAR Sherpa verificado. O contêiner vê a raiz do projeto em `/workspace`. A variante debug usa o sintetizador da plataforma. O perfil `clock_readings` registra as hipóteses acústicas somente dos clipes sintéticos presentes no APK de testes. O perfil `colloquial_meeting` exercita a releitura de produção, o diálogo e os controles com negação, pergunta e meio-dia.

```bash
docker compose run --rm android-build -PorionAmbientQualification=true \
    "-PorionAmbientParakeetAar=$work/sherpa.aar" "-PorionAmbientParakeetWeights=/workspace/$work/ptbr" \
    :app:assembleDebug :app:assembleDebugAndroidTest
adb -e install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -e install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
clock_test=network.orion.app.voice.OrionEverydayRecordedSpeechTest
runner=network.orion.test/androidx.test.runner.AndroidJUnitRunner
adb -e shell am instrument -w -r -e orion_voice_fixture clock_readings \
    -e class "$clock_test#measuresSyntheticHalfHourReadings" "$runner"
adb -e shell am instrument -w -r -e orion_voice_fixture colloquial_meeting \
    -e class "$clock_test#recognizesEverydayRemindersAndRejectsNegatedAndReportedCommitments" "$runner"
```

## Captura pelo microfone virtual durante uma pausa do leitor

O ensaio em `ANDROID_EMULATOR` usou Android 15 (API 35, x86_64) e o mesmo clipe Faber de 1,937 s em todas as execuções. A referência é “Está por aí, Bruno?”. Um servidor PulseAudio privado reproduziu o clipe em um dispositivo de saída virtual. O emulador recebeu o áudio do monitor desse dispositivo. Uma atividade de teste em primeiro plano gravou com o `OrionVoiceRecorder` de produção. O detector encerrou a frase automaticamente e o Parakeet pt-BR transcreveu o PCM resultante. [Áudio e origem](../../voice/service/src/androidTest/assets/reported_words_pt/NOTICE.txt) · [Teste de captura](../../voice/service/src/androidTest/kotlin/network/orion/voice/service/OrionVirtualMicrophoneTest.kt)

Nas duas primeiras tentativas com o host ocupado e a fila anterior, uma captura entregou 25.280 amostras e “Está por aí”. Na outra, o detector terminou sem uma frase completa. A comparação abaixo introduz uma pausa conhecida para medir a perda de áudio em condições repetíveis.

O gravador solicitava ao Android uma fila de pelo menos 3.200 bytes, equivalentes a 100 ms de PCM16 mono a 16 kHz. A versão corrigida solicita pelo menos 32.000 bytes (1 s). Ambas respeitam o mínimo da plataforma. O tamanho das leituras interativas continua em até 20 ms. Para comparar a tolerância a atrasos, o ensaio suspendeu somente o processo de teste por 550 ms durante a frase. O servidor de áudio do Android e a reprodução continuaram ativos.

| Fila solicitada e condição | Amostras entregues ao STT | Texto normalizado |
| --- | ---: | --- |
| Anterior, controle sem pausa induzida | 30.720 (1,92 s) | está por aí bruno |
| Anterior, com pausa induzida | 24.640 (1,54 s) | está por aí |
| Corrigida, com a mesma pausa | 31.040 (1,94 s) | está por aí bruno |

A correlação entre trechos do PCM sintético e da gravação localizou a perda. Na captura anterior com pausa, o marco de 0,88 s da fonte apareceu 13 ms depois do esperado. Os marcos de 1,36 e 1,44 s apareceram 399 ms antes, indicando cerca de 412 ms de áudio perdido **dentro** da frase. Na versão corrigida, os 13 marcos amostrados entre 0,40 e 1,44 s mantiveram deslocamento de 4 ms. O controle e cada condição da tabela tiveram uma execução. As medidas abrangem o microfone virtual e um falante sintético. A captação física no S21 precisa de um ensaio próprio.

Em uma repetição com o APK final, o Android entregou 70.144 amostras (4,38 s) e o reconhecedor retornou texto vazio. Naquela configuração, o som de saída do Android também chegava ao dispositivo virtual que alimentava o microfone. Esse ensaio não identificou o conteúdo das amostras adicionais. Para isolar a reprodução, o cliente passou a exigir dois dispositivos virtuais separados, um para a saída do Android e outro para o clipe sintético.

### Diagnóstico com dispositivos de áudio separados no emulador dedicado

Nos três ensaios da tabela, `paplay` tocou PCM16 mono a 16 kHz em um único dispositivo virtual, com 200 ms de silêncio antes do arquivo e 3,5 s depois dele. O cliente iniciou a reprodução quando o gravador informou que estava ouvindo. Nas duas execuções com pausa, ele enviou `SIGSTOP` ao processo de teste 1,05 s após esse aviso e `SIGCONT` após aguardar 550 ms no host.

Para investigar a variação, o cliente abaixo separa a saída do Android da entrada sintética. As duas primeiras execuções nessa configuração, ambas com pausa, terminaram sem frase completa. No controle final sem pausa, o cliente esperou o emulador começar a ler o monitor. O Android entregou 77.760 amostras (4,86 s) e o Parakeet acertou as quatro palavras. No monitor do host, os quatro marcos de 0,48, 0,72, 1,20 e 1,44 s apareceram com o mesmo deslocamento e correlações de 0,978 a 0,999. Os testes com dispositivos separados confirmam que o clipe chega ao aplicativo em pelo menos uma execução. A duração adicional da captura e a variação entre execuções permanecem sem explicação.

O emulador 36.5.11 com Qt fechou ao executar a chamada gRPC `injectAudio`. Por isso, o cliente usa gRPC para selecionar o monitor e envia o clipe com `paplay`. O cliente gera os stubs em memória a partir de `$ANDROID_HOME/emulator/lib/emulator_controller.proto` e descobre a porta e o token locais do AVD. [Cliente de diagnóstico](../../scripts/android/verify-virtual-microphone.py)

Com `pulseaudio`, `pactl`, `paplay` e `xvfb-run` no PATH, inicie o servidor de áudio e o AVD na mesma sessão de shell. Substitua o nome do AVD e escolha portas livres.

```bash
avd=OrionSttPtBr
console_port=5556
grpc_port=8566
lab=$(mktemp -d)
export PULSE_SERVER="unix:$lab/native" PULSE_SINK=orion_guest PULSE_SOURCE=orion_virtual.monitor
PULSE_RUNTIME_PATH="$lab" pulseaudio -n --daemonize=no --use-pid-file=false --exit-idle-time=-1 \
  -L "module-native-protocol-unix socket=$lab/native" -L "module-null-sink sink_name=orion_virtual" \
  -L "module-null-sink sink_name=$PULSE_SINK" \
  >"$lab/pulse.log" 2>&1 &
xvfb-run -a "$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$console_port" \
  -grpc "$grpc_port" -grpc-use-token -gpu swiftshader -no-snapshot >"$lab/emulator.log" 2>&1 &
```

Após o boot, instale o APK e prepare os pesos pt-BR privados do pacote de teste conforme a seção anterior. A permissão abaixo vale para o pacote de instrumentação do emulador. Execute o controle e depois a mesma fala com o leitor suspenso.

```bash
serial="emulator-$console_port"
"$ANDROID_HOME/platform-tools/adb" -s "$serial" shell pm grant network.orion.voice.service.test android.permission.RECORD_AUDIO
python3 -m venv "$lab/env"
"$lab/env/bin/pip" install grpcio-tools
"$lab/env/bin/python" scripts/android/verify-virtual-microphone.py --serial "$serial" --avd-name "$avd"
"$lab/env/bin/python" scripts/android/verify-virtual-microphone.py --serial "$serial" --avd-name "$avd" --pause-reader
```
