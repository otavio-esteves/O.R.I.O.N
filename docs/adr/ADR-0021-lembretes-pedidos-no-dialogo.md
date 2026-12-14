# ADR-0021 — Lembretes pedidos no diálogo ativo

O pedido do usuário autoriza o MAIN a criar um lembrete pessoal único no Chat ou em Falar assim que o assunto e o horário estiverem definidos. O Core pergunta pelo dado faltante. Se a transcrição deixar o pedido incerto, uma resposta explícita à pergunta tem efeito sobre o assunto e o horário apresentados naquele diálogo. Uma resposta isolada, uma recusa ou uma mudança de assunto não autoriza um aviso.

Essa decisão amplia a exceção à revisão individual dos ADRs 0018 e 0019 apenas para pedidos explícitos de lembrete no diálogo ativo. O pedido autoriza uma notificação genérica. O assunto fica cifrado e aparece no O.R.I.O.N. O Core usa o ingresso durável, o Action Outbox com autorização de política vinculada aos dados exatos e a reconciliação existente. A mesma submissão conserva sua identidade. Um novo pedido tem identidade própria. O sucesso depende do registro persistido. A disponibilidade de entrega é verificada na admissão e revalidada na execução.

Continuam aplicáveis as regras da Arquitetura V3.2 §§ 59–60, os controles de edição e cancelamento, e os limites dos ADRs 0013 e 0019 para declarações espontâneas e escuta ambiental. A decisão cobre o ingresso interativo do usuário em MAIN. Uma sugestão gerada pelo Cortex continua sujeita à política aplicável e não constitui autorização. Aplicam-se INV-004–009, INV-014–019, INV-021–025 e INV-035.

## Validação de software

No emulador Android 15, os testes usaram Room e adaptadores de alarme e notificação. Um pedido completo no Chat foi gravado sem revisão. Em Falar, “sim, pode criar” concluiu o pedido cuja transcrição trouxe “embrete”, preservando o assunto e o horário oferecidos. A reabertura do banco e a repetição do disparo produziram uma única notificação. O teste também verificou a recusa de uma nova submissão com o mesmo identificador e outro assunto. A validação de microfone e entrega no Galaxy S21 depende do aparelho.
