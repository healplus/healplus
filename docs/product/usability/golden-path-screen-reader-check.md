# Verificação com leitor de tela

Complementa o teste automatizado (axe, Playwright). Deve ser feita por quem usa leitor de tela no dia a
dia ou por avaliador de acessibilidade, com a conta e o caso sintéticos.

Combinações mínimas: **NVDA + Firefox ou Chrome no Windows** e **VoiceOver + Safari no macOS ou iOS**.
Registre a versão de cada um.

| # | Verificação | Resultado (ok / problema) | Severidade se problema |
|---|---|---|---|
| 1 | A tela de login anuncia campos, erros e o botão de entrar | | |
| 2 | A lista de pacientes é navegável por cabeçalhos e o caso sintético é encontrado | | |
| 3 | O stepper anuncia "Etapa N de 4" e o nome da etapa ao avançar | | |
| 4 | Ao enviar com campo inválido, o foco vai ao primeiro erro e a mensagem é lida | | |
| 5 | O campo de dor anuncia o intervalo 0–10 e recusa valor vazio com mensagem | | |
| 6 | Enviar imagem: o progresso e o resultado são anunciados (região viva) | | |
| 7 | A seleção manual de região tem alternativa operável sem mouse | | |
| 8 | O diálogo de consentimento antes da análise prende o foco e pode ser cancelado | | |
| 9 | O resultado da análise é lido como apoio à decisão, com o aviso de revisão | | |
| 10 | Revisar e salvar: o estado de salvamento e o sucesso/erro são anunciados | | |
| 11 | O histórico da avaliação e a autoria das correções são lidos em ordem | | |
| 12 | Com "reduzir movimento" ligado, nenhuma animação essencial se perde | | |

Problema que impede concluir uma tarefa essencial é P1 e precisa de issue antes do encerramento.
