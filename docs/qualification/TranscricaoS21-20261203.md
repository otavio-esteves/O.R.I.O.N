# Transcrição local em português no Galaxy S21

Ensaio de desenvolvimento de 3 de dezembro de 2026 em `PHYSICAL_DEVICE`, Samsung Galaxy S21 SM-G991B, Android 15 / API 35, firmware `G991BXXSJHZC2`. O aparelho recebeu áudio público em PCM mono de 16 bits a 16 kHz. A medição começa nos quadros de áudio e termina no texto final. Captação pelo microfone, interpretação de comandos e agendamento ficam fora dessa medição. [Contrato de voz](../adr/ADR-0013-escuta-ambiental-e-avisos-proativos.md)

## Palavras baixas no início e no fim de um turno

O botão **Falar** acompanha a voz durante a gravação e depois estima um recorte a partir do volume de toda a gravação. Quando o Silero estava indisponível ou retornava baixa confiança, essa segunda estimativa podia excluir palavras já detectadas nos quadros de áudio. A correção estende a extremidade afetada quando a fala observada ultrapassa o recorte. O teste JVM verifica amostra por amostra que as palavras suaves chegam inteiras ao reconhecedor. [Teste do recorte](../../voice/service/src/test/kotlin/network/orion/voice/service/OrionSpeechEndpointTest.kt)

O teste físico usou o Parakeet TDT 0.6B v3 INT8 com busca gulosa. Cada condição reutiliza as mesmas três gravações da partição de desenvolvimento do FLEURS pt_br, com 33 palavras de referência no total. As gravações são `1088555081702852536.wav`, `1331833229962432141.wav` e `136235502130033299.wav`. O teste conta inserções, substituições e omissões após normalizar acentos, maiúsculas e pontuação. [Instrumentação](../../voice/service/src/androidTest/kotlin/network/orion/voice/service/OrionInteractiveTranscriptionTest.kt) · [FLEURS pt_br](https://huggingface.co/datasets/google/fleurs/tree/main/data/pt_br)

| Condição, 33 palavras por linha | Silero antes → depois | Detector por energia antes → depois |
| --- | ---: | ---: |
| Original | 1 → 1 | 1 → 1 |
| Atenuação, ruído e eco | 2 → 2 | 2 → 2 |
| Volume baixo constante | 1 → 1 | 1 → 1 |
| Início e fim atenuados em 33 dB | 2 → 2 | 4 → 4 |
| Mesma atenuação com tom de fundo contínuo | 2 → 2 | 11 → 5 |

Na última condição, somou-se ao PCM um tom de 156,25 Hz com amplitude de pico 120. Sem Silero, as três frases passaram de 4, 4 e 3 erros para 1, 3 e 1. A duração selecionada passou de 2,64–2,68 s para 3,68–3,87 s, e a mediana de decodificação passou de 523 para 604 ms. Uma tentativa intermediária que sempre ampliava a margem também acrescentou um erro no controle de ruído e eco com Silero. A versão final conservou os recortes anteriores nos nove controles. O denominador é de 33 palavras de fala lida por condição. A precisão em conversa espontânea requer uma medição própria.

Para repetir a comparação, usar os mesmos arquivos `files/orion_public_stt/{index.tsv,<id>.pcm}` no pacote `network.orion.voice.service.test` nas duas versões. Cada linha do TSV contém o identificador, o fim da gravação em amostras e a referência, separados por tabulação. Executar `comparesInteractiveCaptureOnTheSameUtterances` com `orion_voice_fixture=endpoint_pt`, `orion_engine=parakeet` e `orion_endpoint_vad=silero` ou `energy`. Comparar o campo `new_errors` entre versões para cada condição. O campo `old_errors` é um controle interno baseado no volume global.

## Frase repetida pelo Whisper ambiental

Na gravação `13009426109299278463.wav` do FLEURS pt_br/test, o Whisper Small Q5_1 em busca por feixe produziu 129 tokens e atingiu o limite sem emitir o token de fim. Nessa condição, o serviço faz uma segunda leitura do mesmo áudio com busca gulosa. As duas leituras compartilham o modelo carregado, o cancelamento e o prazo de 21 segundos. Se a segunda leitura também se esgotar, o serviço descarta a hipótese incompleta. [Implementação JNI](../../voice/service/src/main/cpp/orion_whisper_jni.cpp)

| Condição, 12 palavras | Erros antes | Erros depois | Tempo antes | Tempo depois |
| --- | ---: | ---: | ---: | ---: |
| Original, recorte de 5,38 s | 85 | 0 | 11,97 s | 16,28 s |
| Mesma fala com ruído | 1 | 1 | 4,79 s | 4,57 s |

Os tempos incluem o carregamento do modelo e a decodificação em uma chamada JNI por condição. O teste instrumentado `whisper_transport` também passou no S21, com as 12 palavras corretas nas duas chamadas à API de produção (perfil interativo e ambiental).

Para preparar esse teste, converter o WAV original em PCM16 little-endian multiplicando cada amostra por 32768, truncando em direção a zero e saturando em 16 bits. Acrescentar 4.800 amostras de silêncio antes da fala e 64.000 depois. O arquivo `1-limpo.pcm` tem 308.480 bytes e SHA-256 `0bfb3bf86c68c647b0bc96186924a814f74c6c709135cd4c8df24d9c76fe8add`. O recorte usado pelo teste tem 86.080 amostras.

## Escopo operacional

As mudanças atuam no PCM efêmero do processo `:voice_session`. A perda do processo interrompe o turno em andamento. O Core continua recebendo apenas transcrições finais pelo IPC existente. Os testes usam o pacote de instrumentação separado e áudio público. O fluxo mantém as permissões, o esquema persistente e a política de retenção atuais (INV-003, INV-011, INV-024 e INV-034).

No Docker, `:voice:service:testDebugUnitTest` passou nos 64 testes, `perl scripts/validate-module-boundaries.pl` validou as dependências e `:app:assembleS21CortexPreview` gerou o APK de prévia. O `:voice:service:lintS21CortexPreview` concluiu com um aviso sobre suporte x86_64 para ChromeOS no perfil ARM64. A assinatura do APK passou na verificação com `apksigner verify`.
