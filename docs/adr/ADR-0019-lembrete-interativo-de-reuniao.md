# ADR-0019 — Lembrete de reunião pessoal no diálogo

Em 3 de dezembro de 2026, o usuário pediu que uma declaração como “Cara, tenho uma reunião às onze e meia” criasse um lembrete automaticamente.

No chat ativo ou no turno final de Falar, uma declaração pessoal afirmativa de reunião com horário civil pode autorizar um aviso local único. O MAIN reconhece a declaração e vincula a autorização à reunião, ao horário, ao fuso e à antecedência. Uma pergunta, citação, negação, menção impessoal ou simples transcrição ambiental fica fora desse escopo. Compromissos com descrição livre ou participantes conservam a revisão existente.

O aviso antecede a reunião em dez minutos por padrão e admite de dez a quinze minutos quando especificado. Quando restam menos minutos que a antecedência, programar para o horário da reunião. Sem data explícita, usar a próxima ocorrência do horário civil e comunicar o dia no retorno. Um horário passado com data explícita não autoriza transferir a reunião para outro dia. Horários locais inexistentes ou duplicados exigem esclarecimento.

A exceção à revisão individual de criação e entrega se limita a esse caso. O fluxo usa o descritor de reunião, o ingresso durável, a autorização exata do Action Outbox e o agendamento reconciliável do MAIN. A resposta de sucesso depende da ocorrência persistida. Repetições equivalentes mantêm uma ocorrência. Aplicam-se as mesmas garantias de recuperação, presença e capacidade do ADR-0018.

Se a transcrição de Falar trouxer “tem uma reunião”, o Orion pergunta se a reunião é do usuário e conserva data e horário durante a resposta. Uma resposta negativa ou uma mudança de assunto encerra a pergunta. O reconhecedor e o Cortex continuam sem autoridade para criar uma ocorrência.

## Verificação da transcrição no Galaxy S21

No SM-G991B, a versão das 22h16 e a candidata receberam os mesmos 26 áudios sintetizados em português brasileiro, com duas vozes, Faber e Edresson. A comparação passou pelo detector de fala e pelo decodificador instalado, sem usar o microfone. As referências somaram 136 palavras. A contagem desconsiderou caixa, acentos e pontuação e preservou diferenças entre números por extenso e algarismos.

A versão anterior teve 43 erros de palavra e 7 transcrições exatas. A candidata teve 36 erros e 10 transcrições exatas. Das dez perguntas dirigidas ao Orion, passaram a coincidir integralmente cinco, frente a duas antes. Os dezesseis controles ficaram sem inserção do nome. Com Faber, “Fala Orion, está por aí?” passou de dois erros a zero. Com Edresson, a mesma frase ainda teve dois erros. Na gravação humana fornecida, o teste encontrou os três marcadores de referência em recortes previamente identificados, sem uma referência integral para calcular a taxa de erro. [Decodificação contextual do sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/hotwords/index.html) · [Parakeet TDT v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3)

Na prévia instalada às 22h48, o teste no S21 enviou duas transcrições finais equivalentes da reunião por uma sessão ativa do ingresso de voz. O retorno incluiu o aviso às 11h20 e a reunião às 11h30. O Room de teste continha uma só ocorrência. Após fechar e reabrir o banco, o agendador reconciliou a ocorrência com um adaptador de alarme de teste, persistiu a geração registrada e entregou a fala uma vez ao adaptador de voz mesmo repetindo o disparo. O horário civil e o disparo foram simulados. O teste de regressão da saída do trabalho também passou.
