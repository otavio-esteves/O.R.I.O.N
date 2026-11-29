# ADR-0014 — Histórico local de transcrições

**Status** · Aceito pelo usuário para implementação.

## Contexto

O usuário quer consultar, no aplicativo, as transcrições produzidas ao longo do uso. O ADR-0013 § Decisão determina o descarte do texto integral da escuta ambiental após a análise. A prévia dos turnos interativos também vive em memória e é vinculada à sessão em tela. O fluxo ambiental atual encaminha somente transcrições finais dentro do limite de 240 caracteres da sonda e valida o formato de compromisso no Core. Por isso, uma tela ligada a esse resultado deixaria de fora falas que já foram transcritas. [ADR-0013](ADR-0013-escuta-ambiental-e-avisos-proativos.md#decisão) · [Prévia de voz](../../app/src/main/kotlin/network/orion/app/voice/OrionVoiceTranscriptPreview.kt) · [Envio ambiental](../../voice/service/src/ambientQualification/kotlin/network/orion/voice/service/OrionAmbientCaptureQualificationService.kt)

## Decisão

- Acrescentar **Voz → Histórico de transcrições** com o horário, a origem e o texto completo de cada resultado final admitido. O controle **Guardar transcrições** começa desligado e explica que a escuta ambiental pode transcrever vozes do ambiente. Ao desligar, o app deixa de guardar novos trechos. A exclusão de um item ou de todo o histórico é feita pelo usuário na própria tela.
- Alterar a cláusula de descarte do texto integral no ADR-0013 § Decisão somente durante a autorização de armazenamento. A gravação bruta continua efêmera. Incluir resultados finais dos turnos interativos e da escuta ambiental, inclusive falas sem compromisso ou comando reconhecido. Resultados cancelados, parciais ou indisponíveis seguem fora do histórico. A tela indica a partir de quando o armazenamento está ativo.
- Acrescentar o armazenamento de transcrições como capacidade opcional do gateway privado de voz no IPC 1.1. A admissão do arquivo considera o resultado final do reconhecimento antes do filtro de compromissos. O MAIN revalida a autorização, passa pelo `IngressCoordinator` e persiste no Room com deduplicação por identidade do resultado. Um recebimento anterior ao desligamento só pode entrar no arquivo se a gravação atômica tiver sido autorizada na mesma revisão. Uma falha de armazenamento fica visível no diagnóstico e nunca gera confirmação falsa de gravação.
- Guardar o texto localmente com o envelope versionado de criptografia de campo para conteúdo `SENSITIVE` ou `SECRET`. A consulta usa paginação por horário. O conteúdo do histórico fica fora do FTS, dos logs e do backup automático. Consultar ou guardar um trecho não cria memórias, compromissos ou autorização para executar ações.
- Manter os itens até exclusão pelo usuário. Reservar 128 MiB livres para o Core e contabilizar até 64 MiB para o histórico, incluindo uma margem por registro. Ao atingir a cota ou encontrar falta de espaço, suspender novas gravações e mostrar o motivo. A exclusão libera capacidade para novos registros.

## Alternativas e consequências

O arquivo manual de conversas existente atende a conversas específicas escolhidas pelo usuário. Um histórico somente em memória atende a uma sessão. A consulta de transcrições entre sessões requer armazenamento durável e uma autorização própria.

O histórico começa vazio e reúne somente os resultados admitidos após a ativação. Os trechos descartados pelo fluxo anterior são irrecuperáveis. Aplicam-se INV-001, INV-003, INV-007–012, INV-019, INV-023–025 e INV-035. O app continua sujeito às restrições de microfone e de qualificação do ADR-0013.

## Migração e aceite

- Migração aditiva do Room com histórico inicialmente vazio. A atualização preserva dados existentes e mantém a gravação desativada até autorização explícita.
- Com armazenamento ativo e dados sintéticos, verificar texto final sem comando, horário, origem, duplicatas, paginação e consulta após matar e recriar o processo. Exercitar também a concorrência entre entrada, desligamento e exclusão.
- Verificar a cota, a falta de espaço, a indisponibilidade da chave e a exclusão seletiva e total. Provar a ausência de texto bruto do histórico em logs, FTS e backup. Manter a gravação de resultados ambientais no APK de qualificação enquanto o gate do ADR-0013 estiver aberto.

## Evidência de implementação

O Debug de qualificação migra o Room de 13 para 14. No emulador Android 15, os testes de banco e interface verificaram a migração aditiva, a autorização desativada inicialmente, a consulta de texto sintético recebido pelo gateway, a paginação, a exclusão e a recusa de novas gravações por cota, espaço ou chave. Um segundo processo recuperou a transcrição sintética após `SIGKILL` do processo que a recebeu enquanto o Core estava em recuperação.

No S21, o APK atualizado abriu o armazenamento e concluiu a recuperação após a instalação sobre a versão anterior. O ensaio de gravação usou dados sintéticos no emulador.
