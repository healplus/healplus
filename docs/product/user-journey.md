# Jornada de atendimento no Heal+

1. Entre na conta profissional e localize ou cadastre o paciente.
2. Abra **Nova avaliação**. O formulário mostra o paciente, o progresso e o contexto clínico da ferida. Use **Voltar** para rever uma etapa e retomar o preenchimento durante a sessão. Use **Cancelar avaliação** para voltar ao preenchimento ou descartar antes de salvar.
3. Anexe a imagem clínica e, quando aplicável, marque a região de interesse (ROI). Registre dimensões somente quando houver medida em centímetros. Sem imagem, o registro clínico pode ser salvo e complementado depois.
4. Confira os dados e os anexos na revisão do formulário e confirme o salvamento. Se o envio de um anexo falhar, a interface mantém o formulário aberto para nova tentativa.
5. No prontuário, use **Continuar para análise** no registro recém-salvo. O analisador carrega a imagem e a ROI da avaliação. Confirme o uso do contexto clínico e revise o resultado antes de selecionar **Salvar resultado revisado**. Fechar o analisador deixa o prontuário sem a revisão confirmada.
6. Volte ao prontuário e registre o **Plano de cuidado** definido pelo profissional. Em **Editar Registro**, informe o motivo de cada correção. O banco associa a alteração e a revisão da análise à sessão autenticada.

## Histórico e comparação

- A linha do tempo exibe valores documentados por atendimento. O comparativo exibe fotos e a cobertura de cada ROI em porcentagem da respectiva foto.
- Registros da mesma região são candidatos à comparação. Uma região pode conter mais de uma ferida, portanto o profissional precisa confirmar a correspondência.
- **Histórico e autoria** exibe correções, com data, autor, motivo e valores anteriores dos campos alterados. A troca da imagem ou edicão da ROI fica registrada. O arquivo substituído continua sujeito à remoção do Storage.
- Resultados automáticos revisados mostram a versão de modelo e contrato quando retornadas pela API. Os registros anteriores à migração podem ter proveniência incompleta.
- Os resultados assistivos não substituem a revisão profissional. A confirmação documenta uma ação da conta autenticada e não comprova eficácia clínica.

## Evidência sintética

- Vitest cobre a revisão obrigatória no formulário, motivo da correção, reenvio de anexos e limites da comparação.
- O pgTAP cobre autoria e imutabilidade das correções, acesso por propriedade, salvamento revisado e vínculo da imagem.
- Para a sessão de usabilidade com profissionais, consulte o [protocolo moderado](usability/golden-path-moderated-test-protocol.md).
