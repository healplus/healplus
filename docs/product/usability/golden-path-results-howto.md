# Registro dos resultados

Depois das sessões (mínimo 5, máximo 8) e da verificação com leitor de tela:

1. Copie `evidence/golden-path-pilot-rehearsal-2026-07-29.json` para
   `evidence/golden-path-moderated-<aaaa-mm-dd>.json` e ajuste:
   - `study_id`: `golden-path-moderated-<aaaa-mm-dd>`;
   - `status`: `moderated-sessions-complete`;
   - `executed_at`: data e hora da última sessão, com fuso (ex.: `2027-01-20T17:00:00-03:00`);
   - `participant_target.live_sessions_completed`: número de sessões realizadas;
   - `accessibility_review.evidence`: o relatório final (passo 3);
   - `findings`: um item por achado, com categoria `usability` ou `safety`, severidade e, para P0/P1,
     `action` com a URL da issue, o responsável por função e o status;
   - `limitations`: inclua que não houve validação de eficácia clínica.
2. Abra uma issue para cada achado P0 ou P1 antes de registrar.
3. Escreva `golden-path-moderated-<aaaa-mm-dd>.md` com as métricas **agregadas** por tarefa (taxa de
   conclusão, mediana de tempo, erros críticos, confiança média), os achados separados em usabilidade e
   segurança, o resultado da verificação com leitor de tela e as limitações.
4. Valide:

   ```powershell
   node scripts/gates/validate-usability-evidence.mjs docs/product/usability/evidence/golden-path-moderated-<aaaa-mm-dd>.json
   ```

O validador recusa identidade de participante, dado real, gravação e status concluído com menos sessões
que o mínimo. Fichas individuais e anotações brutas não entram no repositório.
