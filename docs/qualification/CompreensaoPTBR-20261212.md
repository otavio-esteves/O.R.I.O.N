# Compreensão de português no Chat e em Falar

## O que foi medido

A comparação usa a versão `4157b1b` como referência. A entrada é texto de um turno final já admitido, com histórico sintético, sem memórias persistentes selecionadas. O foco é a resposta conversacional. O ensaio não mede reconhecimento de voz, permissões, criação de lembretes, latência no S21 ou o acionamento de uma Skill.

O conjunto [de desenvolvimento](../../scripts/benchmark/dialogue/development.tsv) guiou o estudo dos modelos. O [segundo conjunto](../../scripts/benchmark/dialogue/validation.tsv) serviu para diagnosticar erros da primeira versão, inclusive correções ignoradas. As 15 perguntas [de transferência](../../scripts/benchmark/dialogue/transfer.tsv) foram escritas depois das mudanças para verificar novos assuntos. Os três conjuntos são pequenos e sintéticos. Os históricos são prefixos fixos, iguais para todos os modelos, inclusive quando contêm respostas erradas do assistente.

O [LongMemEval](https://arxiv.org/abs/2410.10813) orientou a separação entre recuperar uma informação, atualizar o valor e reconhecer falta de evidência. O [CANARD](https://aclanthology.org/D19-1605/) motivou completar perguntas dependentes do turno anterior. O trabalho [Lost in the Middle](https://aclanthology.org/2024.tacl-1.9/) discute o efeito da posição da informação no contexto. Não foram usadas pontuações desses trabalhos para avaliar o Orion.

## Escolha do modelo

O ensaio em CONTAINER usou Ollama 0.35.0 em CPU x86_64, duas threads, temperatura zero, penalidade de repetição 1, contexto de 1.024 tokens e saída de até 96. O contêiner separado recebeu só os GGUF de teste e entradas sintéticas pela interface local. O Orion no Android continua usando llama.cpp local. O experimento não instala um servidor no app.

| GGUF | Bytes | SHA-256 |
| --- | ---: | --- |
| Qwen2.5-0.5B-Instruct Q4_K_M | 491400032 | `74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db` |
| Qwen3-0.6B Q4_K_M | 396705472 | `ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a` |
| Qwen2.5-1.5B-Instruct Q4_K_S | 940312832 | `cd382e90a417faa648ea012ebae8b97f94b3836be02947b0522886339ad1e1d7` |
| [Qwen3.5-0.8B Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/tree/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0) | 532517120 | `bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517` |

A comparação inicial manteve o texto de sistema da prévia e o enquadramento ChatML. Para o [Qwen3](https://huggingface.co/Qwen/Qwen3-0.6B) e o [Qwen3.5](https://huggingface.co/Qwen/Qwen3.5-0.8B/blob/main/chat_template.jinja), a abertura da resposta contém o bloco vazio de raciocínio. Também foram ensaiadas instruções mais curtas, em português e inglês, e a separação entre trecho e pergunta. Os arquivos têm quantizações distintas. O resultado compara essas combinações específicas, sem isolar o efeito do número de parâmetros.

O modelo maior resolveu a multiplicação e corrigiu a hora da consulta, mas errou a duração de um trajeto, acrescentou um horário final inexistente ao compromisso e confundiu uma expressão idiomática. A troca não demonstrou ganho suficiente para justificar um novo perfil de memória no S21. Permanecem o modelo, a identidade criptográfica, o orçamento conservador por byte e a política de descarregamento da prévia.

## Resultados e limites

Os [registros de avaliação](CompreensaoPTBR-20261212.jsonl) contêm o índice da pergunta a partir de zero, o texto da resposta e o julgamento semântico manual. No primeiro experimento, todos os modelos receberam a versão anterior do contexto de desenvolvimento.

| Modelo | Código no registro | Acertos em 24 |
| --- | --- | ---: |
| Qwen2.5-0.5B | base, campo `before` | 17 |
| Qwen3-0.6B | next | 11 |
| Qwen2.5-1.5B | large | 18 |
| Qwen3.5-0.8B | modern | 8 |

No segundo experimento, o modelo foi mantido fixo. A coluna local conta as respostas do Core que dispensaram inferência. O restante passou pelo modelo. Quando a entrada completa permaneceu idêntica, foi reutilizada a resposta do mesmo GGUF com os mesmos parâmetros. A avaliação termina no texto produzido, antes dos filtros de apresentação, da síntese de voz e da interface.

| Conjunto | Perguntas | Acertos antes | Acertos depois | Via local depois |
| --- | ---: | ---: | ---: | ---: |
| Desenvolvimento | 24 | 17 | 23 | 5 |
| Diagnóstico | 24 | 8 | 17 | 7 |
| Transferência | 15 | 4 | 12 | 5 |
| [Papéis na frase](../../scripts/benchmark/dialogue/roles.tsv) | 16 | 12 | 12 | 0 |

O maior ganho ocorreu nas perguntas com histórico. Nos três primeiros conjuntos, os acertos desse grupo passaram de 12 para 23 em 23. Dezoito dessas perguntas participaram do desenvolvimento ou do diagnóstico. Nas cinco de transferência, os acertos passaram de um para cinco. A sala correta voltou a ser a declarada pela pessoa, mesmo após uma resposta errada do assistente. A entrevista mudou para quinta sem absorver a data do almoço.

Ainda em transferência, o modelo inverteu o remetente do áudio e errou quem era mais velho. A resposta sobre a caixa começa corretamente, mas afirma que ela não mudou de lugar, contrariando a pessoa. Foi rejeitada nas duas versões.

A bateria de papéis usa pares com troca de nomes, voz ativa e passiva e perguntas sobre quem realizou ou recebeu uma ação. O resultado revela uma limitação da compreensão de frases isoladas. A troca de contexto por si só não ajuda quando não há histórico. Também persistem erros em problemas com várias operações, ordem temporal, expressão idiomática e negação. Estes números não estimam a taxa de acertos em uso cotidiano.

## Comportamento do Core

- A busca na conversa considera as palavras em comum com falas da pessoa e dá mais peso aos termos raros naquela sessão. Ao encontrar uma declaração relevante, o Core prioriza essa evidência sobre palpites do assistente. Correções explícitas podem substituir uma declaração anterior durante a seleção. O histórico original continua intacto.
- Uma pergunta paralela como “E da Itália?” pode herdar a relação de “Qual é a capital do Japão?”. A pergunta reconstruída alimenta apenas a geração de texto. Arquivos, propostas e respostas que dependeram de memória selecionada ficam fora dessa reconstrução.
- Contas de dois operandos, continuações verificáveis e intervalos explícitos de relógio têm resposta local. A continuação reconstrói o cálculo anterior e exige que o resultado venha do sistema. Texto gerado pelo modelo não é um acumulador confiável.
- O mecanismo não promove inferências a memórias, não muda o banco ou a autorização de ações e não recalcula horários de entrega. Os intervalos sem data são aritmética de relógio civil, sem inferência sobre horário de verão.

## Reprodução

A partir da raiz do projeto, com Docker e o modelo já disponível em uma instância de avaliação local do Ollama, execute os comandos abaixo. Substitua as duas variáveis pela porta publicada em loopback e pelo nome do modelo de teste. Para os dois modelos Qwen3, acrescente `--no-thinking` ao comando Python.

```bash
env UID="$(id -u)" GID="$(id -g)" docker compose run --rm android-build \
  :core:orchestrator:testDebugUnitTest :app:testDebugUnitTest --max-workers=2
env UID="$(id -u)" GID="$(id -g)" docker compose run --rm --entrypoint bash android-build \
  scripts/benchmark/dialogue/prompts.sh
for group in development validation transfer roles; do
  python3 scripts/benchmark/dialogue/measure.py "$group" --port "$PORT" --model "$MODEL" \
    > "build/dialogue/$group.jsonl"
done
```

O gerador verifica a rota cognitiva dos pedidos finais de texto e de voz em `OrionIntentRouter`. Chama as classes Kotlin compiladas, com o limite da prévia e a quebra de linha do transporte. A reprodução acima executa a versão atual. A comparação inicial usou o construtor de contexto de `4157b1b` sem as novas respostas locais.

Cada linha TSV contém grupo, histórico alternado com separador `|`, pedido e expressão de apoio à revisão. Os grupos H, R e L indicam histórico, raciocínio e linguagem. O campo `contains_reference` apenas localiza respostas para inspeção. Um modelo pode mencionar o valor esperado e contradizê-lo. A avaliação semântica exige ler a resposta inteira, rejeitar invenções e ambiguidades, e aceitar uma abstenção justificada quando o dado não foi fornecido.
