# ADR-0015 — Intensidade visual durante a fala em primeiro plano

**Estado** · Aceito pelo usuário para implementação e atualização no Galaxy S21

A animação aprovada responde à intensidade da fala. No Android, o capturador existente em `:voice_session` recebe PCM. A atividade principal recebe pelo callback privado de push-to-talk o identificador da sessão, seu estado, texto e indicação de confirmação. Esse contrato permite representar escuta, transcrição e revisão.

Adota-se uma capacidade opcional de apresentação para o cliente de push-to-talk em primeiro plano. O capturador calcula RMS sobre os blocos que já lê, enviando apenas uma intensidade quantizada de 0 a 15, limitada a 15 atualizações por segundo. O cliente opta expressamente pela extensão versionada, com compatibilidade para o fluxo atual. O receptor aceita apenas a sessão ativa, durante a escuta, e descarta eventos tardios, desconhecidos ou fora da faixa. Ausência do observador ou falha de entrega não deve interromper a voz.

A finalidade é desenhar as películas durante uma interação iniciada pelo usuário. As amostras de intensidade são efêmeras, locais e sem persistência. A extensão não faz parte da escuta ambiental, do reconhecimento, da autorização ou do ingresso de comandos. Preserva a posse do microfone em `:voice_session` e as invariantes INV-003, INV-012, INV-017 e INV-024.

A aceitação autoriza apenas essa extensão privada de apresentação. A verificação deve cobrir clientes anteriores, faixa e cadência, término ou substituição da sessão e ausência de telemetria fora da escuta interativa.
