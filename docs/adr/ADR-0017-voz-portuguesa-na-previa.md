# ADR-0017 — Voz escolhida para a prévia em português

**Estado** · Aceito pelo usuário para a prévia do Galaxy S21, em 2 de dezembro de 2026.

Na audição do aviso “Só um instante” seguido de uma pergunta sobre uma reunião, o usuário considerou robótica a fala de `pm_alex`. Depois de ouvir quatro alternativas com o volume equilibrado, escolheu a quarta. Essa amostra usa Supertonic 3 INT8, idioma `pt`, locutor 5, velocidade 1, oito passos de síntese e PCM mono a 44.100 Hz.

A prévia aceita o perfil explícito `orionNeuralVoiceProfile=supertonic-pt`. A escolha do modelo e do locutor substitui a do ADR-0012 exclusivamente nesse perfil. O arquivo de pesos é verificado por SHA-256 e os termos do modelo acompanham o pacote. O reconhecedor e o sintetizador usam o mesmo Sherpa-ONNX 2.0.3. O processo de sessão usa a reserva de trabalho nativo e os limites de interrupção da prévia.

As respostas sobre bateria, as falas agendadas e o texto de conversa usam o locutor escolhido. O aviso de espera e a resposta de presença usam dois áudios curtos gerados com os mesmos pesos, idioma e locutor. Isso permite dar retorno enquanto o Cortex usa a reserva nativa. A confirmação de um lembrete e as condições de entrega seguem a política existente.

No SM-G991B, a mesma frase de 7,17 s levou 7,73–7,74 s de síntese com dois threads e 7,00–7,04 s com quatro, em duas execuções por configuração no ART do aparelho. A leitura de PSS após a segunda execução foi de 380.738 KiB e 382.323 KiB, respectivamente. A prévia seleciona quatro threads nesse modelo de aparelho quando a economia de energia está desligada e o estado térmico está normal ou leve. Nos outros casos, usa dois.

[ADR-0012](ADR-0012-fixed-local-voice-preview.md) · [Modelo e termos](https://huggingface.co/Supertone/supertonic-3) · [Sherpa-ONNX 2.0.3](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3)
