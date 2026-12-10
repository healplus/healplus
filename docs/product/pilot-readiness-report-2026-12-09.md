# Prontidão do piloto técnico em 9 de dezembro de 2026

O ambiente isolado pode ser usado para validação interna com dados sintéticos. Piloto externo, uso de dados reais e uso assistencial permanecem bloqueados até aprovação institucional, exercício de usabilidade e verificação operacional do projeto hospedado.

| Área | Evidência | Limites |
|---|---|---|
| Jornada M1 | Testes web de navegação, revisão humana, correção, cancelamento e retomada. Um ensaio autenticado no contêiner e Supabase local gravou paciente, imagem, avaliação, plano e revisão. A gravação sem confirmação foi recusada. | O ensaio não mede eficácia clínica. |
| Análise de imagem | O OpenCV carregou na imagem clinical-api. O envio autenticado de PNG sintético de 1.076.153 bytes retornou HTTP 201. A consulta devolveu o mesmo JSON. | O resultado identifica o modo fallback-clinical-v1. O teste usou Supabase local e não mede a latência do projeto hospedado. |
| IA BYOK | Vitest e Playwright cobrem isolamento de sessão e credencial, desautorização do envio, falha do provedor, minimização e retorno seguro. | Provedores simulados. |
| FHIR R4 | CI Java, testes de contrato e testes de publicação FHIR cobrem mapeamentos, validação, destino, consentimento e fechamento seguro. | Sem publicação real nem homologação institucional. |
| Auditoria e privacidade | pgTAP cobre autoria, imutabilidade e isolamento do histórico. Os testes de auditoria e o [exercício de direitos de dados](../security/privacy-operations-exercise-2026-07-27.md) cobrem exportação, revogação, troca de usuário e exclusão definitiva negada por política. | Aprovação institucional de retenção e descarte pendente. |
| Acessibilidade e usabilidade | Axe, navegação por teclado, captura de foco e movimento reduzido cobertos em testes. | O [ensaio de mesa](usability/golden-path-pilot-rehearsal-2026-07-29.md) não teve profissionais participantes. A sessão moderada permanece pendente. |

O projeto Heal+ no Supabase hospedado estava inativo na consulta de disponibilidade. A medição hospedada e a aposentadoria definitiva do backend Python e SQLite seguem pendentes. O endpoint obsoleto documentado continua disponível para compatibilidade durante a transição.
