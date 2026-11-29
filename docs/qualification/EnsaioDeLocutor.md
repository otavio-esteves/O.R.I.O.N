# Ensaio de similaridade de voz no Galaxy S21

A instrumentação compara uma referência com três conjuntos independentes e informa a contagem de erros por limiar de similaridade de cosseno. O APK de teste roda sob o pacote `network.orion.voice.service.test`. As gravações e os resultados ficam fora do fluxo de autorização de compromissos. [ADR de escuta ambiental](../adr/ADR-0013-escuta-ambiental-e-avisos-proativos.md)

## Preparar as amostras

Use gravações consentidas. Prepare cada trecho como PCM bruto mono, assinado de 16 bits, little-endian, a 16 kHz, com 1 a 8 segundos. Em uma pasta local fora do repositório, separe os arquivos assim.

| Entrada | Gravação |
| --- | --- |
| `enrollment.pcm` | Uma frase do titular, usada somente como referência. |
| `holdout/*.pcm` | Novas falas do titular, com frases e sessões diferentes das usadas no cadastro. |
| `others/*.pcm` | Falas de outras pessoas que consentiram com o ensaio, em condições comparáveis. |
| `replay/*.pcm` | Falas do titular reproduzidas por alto-falante e captadas novamente pelo microfone do S21. |

Uma conversão local com FFmpeg pode preservar um trecho já escolhido. O exemplo usa `-n` para proteger um arquivo de saída que já exista.

```bash
ffmpeg -nostdin -n -i "$TRECHO_DE_AUDIO" -ac 1 -ar 16000 -c:a pcm_s16le -f s16le "$SAIDA_PCM"
```

Cada conjunto de avaliação comporta de 1 a 64 trechos. Evite dividir uma mesma gravação entre referência e avaliação. O ensaio rejeita PCM idêntico repetido. Registre as condições de captura, o dispositivo e os limiares candidatos antes de medir.

## Executar

Obtenha o AAR `sherpa-onnx-static-link-onnxruntime-1.12.33.aar` e o modelo `3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx`. Coloque os dois em `build/speaker-qualification` com os nomes `sherpa-1.12.33.aar` e `speaker.onnx`. O build verifica o hash do AAR e o extrator verifica o do modelo. [Runtime fixado](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.33) · [Modelo 3D-Speaker](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models)

Na raiz do projeto, compile a instrumentação no Docker. No host, use o serial do aparelho selecionado, a pasta de gravações e os limiares previamente escolhidos, separados por vírgulas e escritos com ponto decimal.

```bash
docker compose run --rm android-build :voice:service:assembleDebugAndroidTest \
  -PorionAmbientQualification=true \
  -PorionAmbientSpeakerAar=build/speaker-qualification/sherpa-1.12.33.aar
adb -s "$SERIAL" install -r -t voice/service/build/outputs/apk/androidTest/debug/service-debug-androidTest.apk
scripts/android/measure-speaker-cohorts.sh "$SERIAL" build/speaker-qualification/speaker.onnx \
  "$PASTA_DE_AMOSTRAS" "$LIMIARES"
```

O script copia os arquivos pela conexão ADB selecionada para uma pasta privada de sessão da instrumentação, calcula as métricas e remove as cópias do aparelho ao encerrar. Se a conexão cair durante a limpeza, desinstalar somente `network.orion.voice.service.test` remove os dados dessa instalação de teste.

## Ler o resultado

O JSON traz `samples` para cada conjunto. Para cada `cosine`, a semelhança igual ou superior ao limiar conta como correspondência. Divida `false_rejections` por `holdout.samples` para obter a fração de falas genuínas recusadas. Calcule a fração de falsas aceitações separadamente para `others` e `replay`, cada uma com o próprio denominador. Uma correspondência de voz pode ocorrer também em uma reprodução.

O tamanho dos conjuntos determina a precisão das estimativas. Se as primeiras medições servirem para escolher um limiar, valide a escolha com gravações reservadas para outra rodada antes de avaliar o uso no produto. As contagens agregadas produzidas pela instrumentação servem para essa avaliação.

## Evidência sintética de 29 de novembro de 2026

O mesmo APK de teste e os mesmos quatro PCM foram usados no emulador Android 15 x86_64 e no Galaxy S21 SM-G991B com Android 15 arm64. Os dois ambientes produziram estas contagens com os limiares pré-selecionados. Cada coluna representa um trecho.

| Limiar de cosseno | Nova frase da voz de referência recusada | Outra voz sintética aceita | Reprodução artificial aceita |
| --- | --- | --- | --- |
| 0,50 | 0 de 1 | 0 de 1 | 1 de 1 |
| 0,75 | 1 de 1 | 0 de 1 | 1 de 1 |

A síntese usou eSpeak NG 1.52.0 com configurações padrão. A voz `pt-br` disse “O encontro no escritório será amanhã.” no cadastro e “Preciso buscar minha filha na escola.” na avaliação. A voz `pt-br+f2` disse “Tenho uma reunião hoje à noite.”. Os PCM foram reamostrados por interpolação linear a 16 kHz. A reprodução artificial foi gerada da referência por `round((x[i] + x[max(0, i-1)]) / 4)`, com arredondamento ao inteiro par nos empates.

Aumentar o limiar para 0,75 bloqueou a segunda frase da voz de referência e continuou aceitando sua cópia alterada. O ensaio acústico com reprodução por alto-falante e nova captura no S21, as sessões independentes do titular e as vozes consentidas de terceiros continuam pendentes.
