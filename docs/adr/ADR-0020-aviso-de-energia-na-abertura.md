# ADR-0020 — Aviso de consumo na abertura da prévia S21

**Estado** · Aceito pelo titular para a prévia do Galaxy S21.

O titular solicitou em 4 de dezembro de 2026 que o aplicativo apresente um aviso de maior consumo de bateria ao abrir e permita continuar usando o Cortex e a voz. Esta decisão substitui no ADR-0016 a exigência de confirmação de energia por pedido, inclusive quando a condição muda durante uma interação.

A abertura da interface apresenta um único aviso informativo de que usar o O.R.I.O.N. pode fazer a bateria acabar mais rápido. Pedidos iniciados pelo usuário no Chat, em Falar ou na sessão do assistente continuam diretamente. Carga, economia de energia, estado térmico e ausência dessas leituras dispensam decisão por toque ou por voz. O Android mantém autoridade para limitar ou interromper a execução.

O botão Falar do painel inicia a captura no painel. A retirada da pergunta encerra o uso do alias de redirecionamento e do canal IPC privado que ouvia “sim” e “não” para energia no ADR-0016. Os contratos do ingresso de voz e das confirmações de ações continuam vigentes.

O MAIN continua consultando o ResourceGovernor antes do carregamento e da inferência. Os controles de memória, recuperação após morte de processo, orçamento agregado, presença do usuário e descarregamento ao terminar continuam aplicáveis. A escuta ambiental e o trabalho autônomo em segundo plano mantêm sua política própria. O aviso de abertura é informativo e não autoriza uma Skill.
