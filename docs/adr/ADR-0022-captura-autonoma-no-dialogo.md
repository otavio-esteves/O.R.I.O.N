# ADR-0022 — Captura autônoma no diálogo ativo

O usuário delega ao O.R.I.O.N. a criação de tarefas, lembretes e timers locais durante o Chat e Falar. O MAIN pode registrar uma obrigação pessoal afirmativa como tarefa, agendar um aviso para consulta ou compromisso pessoal simples com data e hora resolvidas, e iniciar um timer quando o usuário pedir uma duração. O retorno informa o que o Core registrou. Uma frase hipotética, negada, citada ou sobre outra pessoa não concede essa autorização. Ausência de duração não inicia um timer. Perguntar a informação faltante de um compromisso usa o contexto já mantido pelo diálogo.

Esta decisão amplia apenas a política de criação interativa das três ações. A revisão de criação pelos formulários e as regras de edição, conclusão e cancelamento continuam sob suas políticas. As permissões, a Startup Barrier, o Action Outbox e o controle de execução continuam em MAIN. O Cortex pode responder à conversa e sugerir ações. Texto gerado, histórico, escuta ambiental e entradas de outros aplicativos não autorizam uma criação pela delegação.

Tarefas e timers vindos desse caminho recebem uma versão de política própria e uma autorização do Core vinculada ao payload exato. O ingresso cifrado conserva a identidade do turno e pode ser reprocessado sem duplicar a ação. Uma admissão curta impede que um pedido de timer antigo seja iniciado após a janela da conversa. A criação, o evento e a conclusão da ActionRequest compartilham uma transação. Lembretes usam a entrega local do ADR-0021. Aplicam-se as regras da Arquitetura V3.2 §§ 59–60 e INV-004–009, INV-014–019, INV-021–025 e INV-035.

## Validação de software

No emulador Android 15, o teste reabriu o Room depois de criar a tarefa e reenviou a mesma submissão. A tarefa e seu evento continuaram únicos. O teste do timer avançou o relógio monotônico em 30 segundos e reenviou o pedido. A contagem conservou o tempo restante. O teste de Falar encaminhou transcrições finais de pedidos locais sem chamar o Cortex. Os timers usam a contagem local existente e os lembretes usam o agendamento de avisos do Android.

Os testes de interface verificaram a criação direta de uma tarefa no Chat, a recuperação do registro após recriar a tela e o cancelamento pelo Arquivo de um timer iniciado no Chat. A admissão por voz fora de uma sessão ativa de Falar continuou a exigir a revisão da tarefa.
