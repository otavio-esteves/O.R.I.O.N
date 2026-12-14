# Proposta de ADR — Autonomia para sugestões do Cortex

O usuário pediu que o Cortex possa criar o que considerar útil. Hoje, o modelo produz respostas e propostas, e o MAIN detém a autoridade de execução. A decisão sobre quais inferências podem resultar em mutação sem confirmação individual afeta a autoridade do Policy Engine e as regras para conteúdo não confiável.

O [ADR-0022](../ADR-0022-captura-autonoma-no-dialogo.md) autoriza a captura de tarefas, lembretes e timers que o próprio usuário comunica no diálogo ativo. Esta proposta trata das iniciativas originadas pelo modelo ou por observações fora desse diálogo.

Para a escuta ambiental, o [ADR-0013](../ADR-0013-escuta-ambiental-e-avisos-proativos.md) autoriza avisos de compromissos atribuídos ao titular. Uma extensão para tarefas e timers deve exigir a mesma prova de atribuição, delimitar as frases que autorizam cada criação e vincular sua duração ou assunto ao pedido verificado. O timer também precisa de um limite de idade para o áudio, de forma que a recuperação da fila preserve o sentido de um pedido para começar agora.

Propor um conjunto explícito de Skills locais e reversíveis que o usuário possa delegar. Cada delegação deve definir a origem das evidências, o escopo de dados, a duração, um limite de operações e a forma de revogação. O MAIN deve validar a proposta, registrar a origem da autorização e vincular a execução ao payload normalizado. As confirmações obrigatórias da Arquitetura V3.2 §§ 59–60 continuam aplicáveis.

A aceitação exige testes de repetição após morte de processo, revogação antes da execução, dados externos que tentam instruir o Cortex, propostas fora do escopo e inspeção do registro da decisão. O conjunto inicial de Skills delegáveis e a forma de configurar a delegação aguardam decisão.
